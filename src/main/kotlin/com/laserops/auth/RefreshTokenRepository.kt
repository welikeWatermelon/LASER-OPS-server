package com.laserops.auth

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

data class StoredRefreshToken(
    val id: UUID,
    val userId: UUID,
    val familyId: UUID,
    val expiresAt: Instant,
    val revokedAt: Instant?,
)

@Repository
class RefreshTokenRepository(private val jdbc: JdbcClient) {

    fun insert(id: UUID, userId: UUID, familyId: UUID, tokenHash: String, expiresAt: Instant, now: Instant) {
        jdbc.sql(
            """
            insert into refresh_tokens (id, user_id, family_id, token_hash, expires_at, created_at)
            values (:id, :userId, :familyId, :hash, :expiresAt, :now)
            """.trimIndent(),
        )
            .param("id", id)
            .param("userId", userId)
            .param("familyId", familyId)
            .param("hash", tokenHash)
            .param("expiresAt", expiresAt.atOffset(ZoneOffset.UTC))
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update()
    }

    /**
     * 해시로 찾고 행을 잠근다. 같은 토큰으로 refresh가 동시에 두 번 와도
     * 하나가 끝날 때까지 다른 하나가 기다리므로, 둘 다 새 토큰을 받는 일이 없다.
     * 트랜잭션 안에서만 부른다.
     */
    fun findByHashForUpdate(tokenHash: String): StoredRefreshToken? =
        jdbc.sql(
            """
            select id, user_id, family_id, expires_at, revoked_at
            from refresh_tokens where token_hash = :hash
            for update
            """.trimIndent(),
        )
            .param("hash", tokenHash)
            .query { rs, _ ->
                StoredRefreshToken(
                    id = rs.getObject("id", UUID::class.java),
                    userId = rs.getObject("user_id", UUID::class.java),
                    familyId = rs.getObject("family_id", UUID::class.java),
                    expiresAt = rs.getObject("expires_at", OffsetDateTime::class.java).toInstant(),
                    revokedAt = rs.getObject("revoked_at", OffsetDateTime::class.java)?.toInstant(),
                )
            }
            .optional()
            .orElse(null)

    /** 이번 호출로 무효가 됐으면 true. 이미 무효였으면 false (잠금이 없어도 두 번 발급되지 않게) */
    fun revoke(id: UUID, now: Instant): Boolean =
        jdbc.sql("update refresh_tokens set revoked_at = :now where id = :id and revoked_at is null")
            .param("id", id)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update() == 1

    /** 같은 로그인에서 이어진 토큰을 전부 무효로 */
    /** 이 사용자의 아직 살아 있는 토큰을 모두 무효로 (탈퇴) */
    fun revokeAllForUser(userId: UUID, now: Instant): Int =
        jdbc.sql("update refresh_tokens set revoked_at = :now where user_id = :u and revoked_at is null")
            .param("u", userId)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update()

    fun revokeFamily(familyId: UUID, now: Instant): Int =
        jdbc.sql("update refresh_tokens set revoked_at = :now where family_id = :familyId and revoked_at is null")
            .param("familyId", familyId)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update()
}
