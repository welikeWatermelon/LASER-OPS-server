package com.laserops.auth

import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration

/**
 * 같은 id_token은 한 번만 쓴다 (훔친 토큰을 다시 보내는 것 막기). 토큰 해시를 만료 + 1분까지 Redis에 남긴다.
 * Redis가 안 되면 막지 않고 통과시킨다 (로그인이 통째로 멈추는 것보다 낫다. 토큰 자체는 확인을 통과했다)
 */
@Component
class IdTokenReplayGuard(private val redis: StringRedisTemplate, private val clock: Clock) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 처음 쓰는 토큰이면 true */
    fun firstUse(token: VerifiedToken): Boolean {
        val ttl = Duration.between(clock.instant(), token.expiresAt).plusMinutes(1)
        if (ttl.isNegative || ttl.isZero) return false
        val key = "idtoken:" + MessageDigest.getInstance("SHA-256").digest(token.token.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return try {
            redis.opsForValue().setIfAbsent(key, "1", ttl) == true
        } catch (e: Exception) {
            log.warn("id_token 재사용 확인을 건너뜁니다 (Redis 오류): {}", e.message)
            true
        }
    }
}
