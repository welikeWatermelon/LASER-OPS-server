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

    /**
     * 닉네임이 겹치면 null. 예외 대신 on conflict를 쓰는 이유: PostgreSQL은 트랜잭션 안에서
     * unique 위반이 나면 트랜잭션 전체가 실패 상태가 돼서, 같은 트랜잭션에서 다시 시도할 수 없다.
     */
    fun insertGuestIfNicknameFree(id: UUID, nickname: String, now: Instant): UserAccount? {
        val inserted = jdbc.sql(
            """
            insert into users (id, nickname, is_guest, created_at) values (:id, :nickname, true, :now)
            on conflict (nickname) do nothing
            """.trimIndent(),
        )
            .param("id", id)
            .param("nickname", nickname)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update()
        return if (inserted == 1) UserAccount(id, nickname, isGuest = true, createdAt = now) else null
    }

    /** 탈퇴하지 않은 계정 */
    fun findActive(id: UUID): UserAccount? =
        jdbc.sql("select id, nickname, is_guest, created_at from users where id = :id and deleted_at is null")
            .param("id", id)
            .query { rs, _ -> toUser(rs) }
            .optional()
            .orElse(null)

    fun findActiveNicknames(ids: Collection<UUID>): Map<UUID, String> {
        if (ids.isEmpty()) return emptyMap()
        return jdbc.sql("select id, nickname from users where id in (:ids) and deleted_at is null")
            .param("ids", ids.distinct())
            .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getString("nickname") }
            .list()
            .toMap()
    }

    private fun toUser(rs: ResultSet) = UserAccount(
        id = rs.getObject("id", UUID::class.java),
        nickname = rs.getString("nickname"),
        isGuest = rs.getBoolean("is_guest"),
        createdAt = rs.getObject("created_at", OffsetDateTime::class.java).toInstant(),
    )
}
