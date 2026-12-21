package com.laserops.auth

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

enum class SocialProvider { APPLE, GOOGLE, KAKAO }

/**
 * 제공자별 설정. `client-ids`가 비어 있으면 그 로그인은 꺼져 있다 (키는 환경변수로 넣는다).
 * 발급자·공개키 주소는 제공자 문서 값이 기본이다.
 */
data class ProviderSettings(
    /** id_token의 aud로 허용할 값 (앱 번들 ID, OAuth 클라이언트 ID, 카카오 앱 키). 쉼표로 여러 개 */
    val clientIds: List<String> = emptyList(),
    val issuers: List<String> = emptyList(),
    val jwkSetUri: String = "",
) {
    val enabled: Boolean get() = clientIds.any { it.isNotBlank() }
}

@ConfigurationProperties("laserops.auth.social")
data class SocialProperties(
    val apple: ProviderSettings = ProviderSettings(
        issuers = listOf("https://appleid.apple.com"),
        jwkSetUri = "https://appleid.apple.com/auth/keys",
    ),
    val google: ProviderSettings = ProviderSettings(
        issuers = listOf("https://accounts.google.com", "accounts.google.com"),
        jwkSetUri = "https://www.googleapis.com/oauth2/v3/certs",
    ),
    val kakao: ProviderSettings = ProviderSettings(
        issuers = listOf("https://kauth.kakao.com"),
        jwkSetUri = "https://kauth.kakao.com/.well-known/jwks.json",
    ),
) {
    fun of(provider: SocialProvider) = when (provider) {
        SocialProvider.APPLE -> apple
        SocialProvider.GOOGLE -> google
        SocialProvider.KAKAO -> kakao
    }
}

/** 제공자가 확인해 준 사용자 */
data class VerifiedIdentity(val provider: SocialProvider, val providerUserId: String)

sealed interface IdTokenCheck {
    data class Valid(val identity: VerifiedIdentity) : IdTokenCheck
    /** 그 제공자 키가 설정되지 않음 */
    data object Disabled : IdTokenCheck
    /** 서명·발급자·대상·만료·nonce 중 하나라도 틀림 */
    data object Invalid : IdTokenCheck
}

/** 앱이 제공자 SDK로 받은 id_token(OIDC)을 확인한다 */
interface IdTokenVerifier {
    fun verify(provider: SocialProvider, idToken: String, nonce: String?): IdTokenCheck
}

/**
 * OIDC id_token 확인: 제공자 공개키(JWKS)로 서명, 발급자(iss), 대상(aud), 만료(exp·시계 오차 1분), sub.
 * 앱이 nonce를 보냈으면 토큰의 nonce가 그 값이나 그 SHA-256(hex)과 같아야 한다
 * (애플은 SDK에 해시를 넘기는 방식이 흔하고, 구글은 원문을 넣는다).
 */
@Component
class OidcIdTokenVerifier(
    private val properties: SocialProperties,
    private val clock: Clock,
) : IdTokenVerifier {

    /** 테스트에서 공개키 주소 대신 정해진 키로 바꿔 끼운다 */
    internal var decoderFactory: (ProviderSettings) -> JwtDecoder = { NimbusJwtDecoder.withJwkSetUri(it.jwkSetUri).build() }
    private val decoders = ConcurrentHashMap<SocialProvider, JwtDecoder>()
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    override fun verify(provider: SocialProvider, idToken: String, nonce: String?): IdTokenCheck {
        val settings = properties.of(provider)
        if (!settings.enabled) return IdTokenCheck.Disabled
        val jwt = try {
            decoders.computeIfAbsent(provider) { decoder(settings) }.decode(idToken)
        } catch (e: JwtException) {
            log.debug("id_token 확인 실패: provider={}, {}", provider, e.message)
            return IdTokenCheck.Invalid
        }
        val subject = jwt.subject?.takeIf { it.isNotBlank() && it.length <= 255 } ?: return IdTokenCheck.Invalid
        if (nonce != null && !nonceMatches(jwt.getClaimAsString("nonce"), nonce)) return IdTokenCheck.Invalid
        return IdTokenCheck.Valid(VerifiedIdentity(provider, subject))
    }

    private fun decoder(settings: ProviderSettings): JwtDecoder {
        val decoder = decoderFactory(settings)
        val timestamps = JwtTimestampValidator(CLOCK_SKEW).apply { setClock(clock) }
        val validator = DelegatingOAuth2TokenValidator(timestamps, issuerIn(settings.issuers), audienceIn(settings.clientIds))
        when (decoder) {
            is NimbusJwtDecoder -> decoder.setJwtValidator(validator)
            else -> return JwtDecoder { token -> decoder.decode(token).also { check(validator, it) } }
        }
        return decoder
    }

    private fun check(validator: OAuth2TokenValidator<Jwt>, jwt: Jwt) {
        if (validator.validate(jwt).hasErrors()) throw org.springframework.security.oauth2.jwt.BadJwtException("검증 실패")
    }

    private fun issuerIn(issuers: List<String>) = OAuth2TokenValidator<Jwt> { jwt ->
        if (jwt.getClaimAsString("iss") in issuers) OAuth2TokenValidatorResult.success()
        else OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "발급자가 다름", null))
    }

    private fun audienceIn(clientIds: List<String>) = OAuth2TokenValidator<Jwt> { jwt ->
        val allowed = clientIds.filter { it.isNotBlank() }.toSet()
        if (jwt.audience.orEmpty().any { it in allowed }) OAuth2TokenValidatorResult.success()
        else OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "대상이 다름", null))
    }

    private fun nonceMatches(claim: String?, nonce: String): Boolean {
        if (claim == null) return false
        val hashed = MessageDigest.getInstance("SHA-256").digest(nonce.toByteArray()).joinToString("") { "%02x".format(it) }
        return MessageDigest.isEqual(claim.toByteArray(), nonce.toByteArray()) || MessageDigest.isEqual(claim.toByteArray(), hashed.toByteArray())
    }

    companion object {
        val CLOCK_SKEW: Duration = Duration.ofMinutes(1)
    }
}
