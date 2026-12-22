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
    private val verifier = OidcIdTokenVerifier(properties, clock) { NimbusJwtDecoder.withPublicKey(key.public as RSAPublicKey).build() }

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
            .isEqualTo(IdTokenCheck.Valid(VerifiedIdentity(SocialProvider.APPLE, "apple-user-1"), now.plusSeconds(600)))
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
    fun `client-ids만 넣으면 발급자·공개키 주소는 제공자 기본값`() {
        val only = SocialProperties(apple = ProviderSettings(clientIds = listOf("com.laserops.app")))
        assertThat(only.of(SocialProvider.APPLE).issuers).containsExactly("https://appleid.apple.com")
        assertThat(only.of(SocialProvider.APPLE).jwkSetUri).isEqualTo("https://appleid.apple.com/auth/keys")
    }

    @Test
    fun `공개키를 못 받으면 Invalid가 아니라 Unavailable`() {
        val down = OidcIdTokenVerifier(properties, clock) {
            org.springframework.security.oauth2.jwt.JwtDecoder { throw org.springframework.security.oauth2.jwt.JwtException("JWKS 연결 실패") }
        }
        assertThat(down.verify(SocialProvider.APPLE, token(), null)).isEqualTo(IdTokenCheck.Unavailable)
    }

    @Test
    fun `운영 디코더는 응답 없는 공개키 주소에서 오래 멈추지 않는다`() {
        val socket = java.net.ServerSocket(0) // 연결은 받지만 아무것도 보내지 않는다
        try {
            val remote = OidcIdTokenVerifier(
                SocialProperties(apple = ProviderSettings(clientIds = listOf("com.laserops.app"), jwkSetUri = "http://127.0.0.1:${socket.localPort}/keys")),
                clock,
            )
            val started = System.nanoTime()
            assertThat(remote.verify(SocialProvider.APPLE, token(), null)).isEqualTo(IdTokenCheck.Unavailable)
            assertThat(java.time.Duration.ofNanos(System.nanoTime() - started)).isLessThan(java.time.Duration.ofSeconds(8))
        } finally {
            socket.close()
        }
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
        // 예약어는 따로 (모양은 맞음). 모양이 틀리면 예약어여도 모양 오류가 먼저
        listOf("게스트12345678", "요원00000001", "탈퇴abc", "ADMIN1", "admin_x", "운영자").forEach {
            assertThat(AccountController.checkNickname(it)).describedAs(it).isEqualTo(NicknameCheck.Reserved)
        }
        listOf("a", "탈퇴-abc", "공 백").forEach {
            assertThat(AccountController.checkNickname(it)).describedAs(it).isEqualTo(NicknameCheck.BadFormat)
        }
        // 예약어가 가운데 있으면 괜찮다 (앞에서 시작할 때만)
        assertThat(AccountController.checkNickname("나는게스트")).isEqualTo(NicknameCheck.Ok("나는게스트"))
        assertThat(AccountController.checkNickname("요원7호")).isEqualTo(NicknameCheck.Ok("요원7호"))
    }
}
