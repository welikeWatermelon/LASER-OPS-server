package com.laserops.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

class OidcIdTokenVerifierTest {
    private val now = Instant.parse("2027-01-01T00:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val key = keyPair()
    private val otherKey = keyPair()

    private val properties = SocialProperties(
        apple = ProviderSettings(clientIds = listOf("com.laserops.app"), issuers = listOf("https://appleid.apple.com"), jwkSetUri = "unused"),
        google = ProviderSettings(clientIds = listOf("", " "), issuers = listOf("https://accounts.google.com"), jwkSetUri = "unused"),
    )
    private val verifier = OidcIdTokenVerifier(properties, clock).apply {
        decoderFactory = { NimbusJwtDecoder.withPublicKey(key.public as RSAPublicKey).build() }
    }

    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun token(
        sub: String? = "apple-user-1",
        aud: String = "com.laserops.app",
        iss: String = "https://appleid.apple.com",
        exp: Instant = now.plusSeconds(600),
        nonce: String? = null,
        signer: KeyPair = key,
    ): String {
        val claims = JWTClaimsSet.Builder().issuer(iss).audience(aud).expirationTime(Date.from(exp)).issueTime(Date.from(exp.minusSeconds(600)))
            .apply { if (sub != null) subject(sub) }
            .apply { if (nonce != null) claim("nonce", nonce) }
            .build()
        return SignedJWT(JWSHeader(JWSAlgorithm.RS256), claims).apply { sign(RSASSASigner(signer.private)) }.serialize()
    }

    @Test
    fun `서명·발급자·대상·만료가 맞으면 sub를 돌려준다`() {
        assertThat(verifier.verify(SocialProvider.APPLE, token(), null))
            .isEqualTo(IdTokenCheck.Valid(VerifiedIdentity(SocialProvider.APPLE, "apple-user-1")))
    }

    @Test
    fun `하나라도 틀리면 Invalid`() {
        listOf(
            token(aud = "com.other.app"),
            token(iss = "https://evil.example.com"),
            token(exp = now.minusSeconds(120)),
            token(signer = otherKey),
            token(sub = null),
            "not-a-jwt",
        ).forEach { assertThat(verifier.verify(SocialProvider.APPLE, it, null)).describedAs(it).isEqualTo(IdTokenCheck.Invalid) }
    }

    @Test
    fun `만료는 1분까지 봐준다`() {
        assertThat(verifier.verify(SocialProvider.APPLE, token(exp = now.minusSeconds(30)), null)).isInstanceOf(IdTokenCheck.Valid::class.java)
    }

    @Test
    fun `nonce를 보냈으면 원문이나 SHA-256 hex가 토큰과 같아야 한다`() {
        val hashed = MessageDigest.getInstance("SHA-256").digest("n-123".toByteArray()).joinToString("") { "%02x".format(it) }
        assertThat(verifier.verify(SocialProvider.APPLE, token(nonce = "n-123"), "n-123")).isInstanceOf(IdTokenCheck.Valid::class.java)
        assertThat(verifier.verify(SocialProvider.APPLE, token(nonce = hashed), "n-123")).isInstanceOf(IdTokenCheck.Valid::class.java)
        assertThat(verifier.verify(SocialProvider.APPLE, token(nonce = "other"), "n-123")).isEqualTo(IdTokenCheck.Invalid)
        assertThat(verifier.verify(SocialProvider.APPLE, token(), "n-123")).isEqualTo(IdTokenCheck.Invalid)
    }

    @Test
    fun `키가 비어 있는 제공자는 꺼져 있다`() {
        assertThat(verifier.verify(SocialProvider.GOOGLE, token(), null)).isEqualTo(IdTokenCheck.Disabled)
        assertThat(verifier.verify(SocialProvider.KAKAO, token(), null)).isEqualTo(IdTokenCheck.Disabled)
    }

    @Test
    fun `닉네임 규칙`() {
        assertThat(AccountController.normalizeNickname("  레이저_King7 ")).isEqualTo("레이저_King7")
        // 조합형 한글(NFD)도 완성형으로 맞춘다
        assertThat(AccountController.normalizeNickname(java.text.Normalizer.normalize("레이저", java.text.Normalizer.Form.NFD))).isEqualTo("레이저")
        listOf("a", "열세글자를넘는아주긴닉네임이다", "게스트12345678", "요원00000001", "탈퇴-abc", "ADMIN1", "운영자", "이모지😀", "공 백", "ㄱㄴ").forEach {
            assertThat(AccountController.normalizeNickname(it)).describedAs(it).isNull()
        }
    }
}
