package com.laserops.auth

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

data class UserAccount(
    val id: UUID,
    val nickname: String,
    val isGuest: Boolean,
    val createdAt: Instant,
)

@Repository
class UserRepository(private val jdbc: JdbcClient) {

    /** 닉네임이 겹치면 DuplicateKeyException */
    fun insertGuest(id: UUID, nickname: String, now: Instant): UserAccount {
        jdbc.sql(
            "insert into users (id, nickname, is_guest, created_at) values (:id, :nickname, true, :now)",
        )
            .param("id", id)
            .param("nickname", nickname)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update()
        return UserAccount(id, nickname, isGuest = true, createdAt = now)
    }

    /** 탈퇴하지 않은 계정 */
    fun findActive(id: UUID): UserAccount? =
        jdbc.sql("select id, nickname, is_guest, created_at from users where id = :id and deleted_at is null")
            .param("id", id)
            .query { rs, _ -> toUser(rs) }
            .optional()
            .orElse(null)

    private fun toUser(rs: ResultSet) = UserAccount(
        id = rs.getObject("id", UUID::class.java),
        nickname = rs.getString("nickname"),
        isGuest = rs.getBoolean("is_guest"),
        createdAt = rs.getObject("created_at", OffsetDateTime::class.java).toInstant(),
    )
}
