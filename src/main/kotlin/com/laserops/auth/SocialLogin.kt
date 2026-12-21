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

/** 제공자 문서 값: 발급자(iss)와 공개키(JWKS) 주소 */
enum class SocialProvider(val defaultIssuers: List<String>, val defaultJwkSetUri: String) {
    APPLE(listOf("https://appleid.apple.com"), "https://appleid.apple.com/auth/keys"),
    GOOGLE(listOf("https://accounts.google.com", "accounts.google.com"), "https://www.googleapis.com/oauth2/v3/certs"),
    KAKAO(listOf("https://kauth.kakao.com"), "https://kauth.kakao.com/.well-known/jwks.json"),
}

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
    /** 발급자·공개키 주소를 비워 두면(client-ids만 넣은 경우) 제공자 기본값을 쓴다 */
    fun of(provider: SocialProvider): ProviderSettings {
        val settings = when (provider) {
            SocialProvider.APPLE -> apple
            SocialProvider.GOOGLE -> google
            SocialProvider.KAKAO -> kakao
        }
        return settings.copy(
            issuers = settings.issuers.filter { it.isNotBlank() }.ifEmpty { provider.defaultIssuers },
            jwkSetUri = settings.jwkSetUri.ifBlank { provider.defaultJwkSetUri },
        )
    }
}

/** 제공자가 확인해 준 사용자 */
data class VerifiedIdentity(val provider: SocialProvider, val providerUserId: String)

/** 확인을 통과한 id_token (같은 토큰을 두 번 쓰지 못하게 할 때 쓴다) */
data class VerifiedToken(val identity: VerifiedIdentity, val token: String, val expiresAt: java.time.Instant)

sealed interface IdTokenCheck {
    data class Valid(val identity: VerifiedIdentity, val expiresAt: java.time.Instant = java.time.Instant.EPOCH) : IdTokenCheck
    /** 그 제공자 키가 설정되지 않음 */
    data object Disabled : IdTokenCheck
    /** 서명·발급자·대상·만료·nonce 중 하나라도 틀림 */
    data object Invalid : IdTokenCheck
    /** 제공자 공개키를 받아오지 못함 (제공자 장애, 너무 잦은 새 키 요청) */
    data object Unavailable : IdTokenCheck
}

/** 앱이 제공자 SDK로 받은 id_token(OIDC)을 확인한다 */
interface IdTokenVerifier {
    fun verify(provider: SocialProvider, idToken: String, nonce: String?): IdTokenCheck
}

/**
 * OIDC id_token 확인: 제공자 공개키(JWKS)로 서명(RS256), 발급자(iss), 대상(aud), 만료(exp 필수·시계 오차 1분), sub.
 * 공개키는 받아 둔 걸 쓰고(5분), 처음 보는 키(kid)가 와도 30초에 한 번만 새로 받는다. 받을 때는 2·3초 안에 끝낸다
 * (느린 제공자 때문에 요청이 줄줄이 묶이거나, 가짜 kid로 우리 서버가 제공자에게 요청을 퍼붓지 않게).
 * 앱이 nonce를 보냈으면 토큰의 nonce가 그 값이나 그 SHA-256(hex)과 같아야 한다
 * (애플은 SDK에 해시를 넘기는 방식이 흔하고, 구글은 원문을 넣는다).
 */
@Component
class OidcIdTokenVerifier internal constructor(
    private val properties: SocialProperties,
    private val clock: Clock,
    /** 테스트에서 공개키 주소 대신 정해진 키를 쓴다 */
    private val decoderFactory: (ProviderSettings) -> JwtDecoder,
) : IdTokenVerifier {

    @org.springframework.beans.factory.annotation.Autowired
    constructor(properties: SocialProperties, clock: Clock) : this(properties, clock, ::remoteDecoder)

    private val decoders = ConcurrentHashMap<SocialProvider, JwtDecoder>()
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    override fun verify(provider: SocialProvider, idToken: String, nonce: String?): IdTokenCheck {
        val settings = properties.of(provider)
        if (!settings.enabled) return IdTokenCheck.Disabled
        val jwt = try {
            decoders.computeIfAbsent(provider) { decoder(settings) }.decode(idToken)
        } catch (e: org.springframework.security.oauth2.jwt.BadJwtException) {
            log.debug("id_token 확인 실패: provider={}, {}", provider, e.message)
            return IdTokenCheck.Invalid
        } catch (e: JwtException) {
            // 공개키를 못 받았다 (제공자 장애, 처음 보는 kid가 너무 잦음). 토큰이 틀렸다고 단정하지 않는다
            log.warn("id_token 공개키 확인 불가: provider={}, {}", provider, e.message)
            return IdTokenCheck.Unavailable
        }
        val subject = jwt.subject?.takeIf { it.isNotBlank() && it.length <= 255 } ?: return IdTokenCheck.Invalid
        if (nonce != null && !nonceMatches(jwt.getClaimAsString("nonce"), nonce)) return IdTokenCheck.Invalid
        return IdTokenCheck.Valid(VerifiedIdentity(provider, subject), jwt.expiresAt ?: return IdTokenCheck.Invalid)
    }

    private fun decoder(settings: ProviderSettings): JwtDecoder {
        val decoder = decoderFactory(settings)
        val timestamps = JwtTimestampValidator(CLOCK_SKEW).apply { setClock(clock) }
        val expiryRequired = OAuth2TokenValidator<Jwt> { jwt ->
            if (jwt.expiresAt != null) OAuth2TokenValidatorResult.success()
            else OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "exp 없음", null))
        }
        val validator = DelegatingOAuth2TokenValidator(timestamps, expiryRequired, issuerIn(settings.issuers), audienceIn(settings.clientIds))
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
        private const val CONNECT_TIMEOUT_MS = 2_000
        private const val READ_TIMEOUT_MS = 3_000
        private const val MAX_JWKS_BYTES = 512 * 1024

        /** 운영: 제공자 공개키 주소. 받아 둔 키를 쓰고, 새로 받는 횟수와 시간을 묶는다 */
        fun remoteDecoder(settings: ProviderSettings): JwtDecoder {
            val retriever = com.nimbusds.jose.util.DefaultResourceRetriever(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, MAX_JWKS_BYTES)
            val source = com.nimbusds.jose.jwk.source.JWKSourceBuilder
                .create<com.nimbusds.jose.proc.SecurityContext>(java.net.URI(settings.jwkSetUri).toURL(), retriever)
                .cache(true)
                .rateLimited(true)
                .build()
            return NimbusJwtDecoder.withJwkSource(source).build()
        }
    }
}
