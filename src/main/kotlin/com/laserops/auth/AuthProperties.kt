package com.laserops.auth

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("laserops.auth")
data class AuthProperties(
    /** HS256 서명 키. 32바이트 이상 (짧으면 서버가 시작되지 않는다) */
    val jwtSecret: String = "",
    val accessTokenTtl: Duration = Duration.ofHours(1),
    val refreshTokenTtl: Duration = Duration.ofDays(60),
) {
    init {
        require(jwtSecret.toByteArray().size >= MIN_SECRET_BYTES) {
            "laserops.auth.jwt-secret(환경변수 JWT_SECRET)은 ${MIN_SECRET_BYTES}바이트 이상이어야 합니다"
        }
    }

    companion object {
        const val MIN_SECRET_BYTES = 32
    }
}
