package com.laserops.auth

import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.HexFormat
import java.util.UUID

data class IssuedAccessToken(val value: String, val expiresAt: Instant)

data class NewRefreshToken(val value: String, val hash: String)

@Component
class TokenIssuer(
    private val jwtEncoder: JwtEncoder,
    private val properties: AuthProperties,
) {
    private val random = SecureRandom()

    fun accessToken(userId: UUID, now: Instant): IssuedAccessToken {
        val expiresAt = now.plus(properties.accessTokenTtl)
        val claims = JwtClaimsSet.builder()
            .issuer(ISSUER)
            .subject(userId.toString())
            .issuedAt(now)
            .expiresAt(expiresAt)
            .build()
        val header = JwsHeader.with(MacAlgorithm.HS256).build()
        return IssuedAccessToken(jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue, expiresAt)
    }

    /** 32바이트 난수. DB에는 [hash]만 저장한다 (난수라 솔트 없는 SHA-256으로 충분) */
    fun newRefreshToken(): NewRefreshToken {
        val bytes = ByteArray(32).also(random::nextBytes)
        val value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        return NewRefreshToken(value, hash(value))
    }

    fun hash(refreshToken: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(refreshToken.toByteArray()))

    companion object {
        const val ISSUER = "laser-ops"
    }
}
