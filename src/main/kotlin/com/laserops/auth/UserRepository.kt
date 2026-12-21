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
            on conflict do nothing
            """.trimIndent(),
        )
            .param("id", id)
            .param("nickname", nickname)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update()
        return if (inserted == 1) UserAccount(id, nickname, isGuest = true, createdAt = now) else null
    }

    /** 소셜로 처음 로그인한 정식 계정. 닉네임이 겹치면 null */
    fun insertMemberIfNicknameFree(id: UUID, nickname: String, now: Instant): UserAccount? {
        val inserted = jdbc.sql(
            """
            insert into users (id, nickname, is_guest, created_at) values (:id, :nickname, false, :now)
            on conflict do nothing
            """.trimIndent(),
        )
            .param("id", id)
            .param("nickname", nickname)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update()
        return if (inserted == 1) UserAccount(id, nickname, isGuest = false, createdAt = now) else null
    }

    /** 게스트가 소셜 계정을 연결하면 정식 계정이 된다 */
    fun markMember(id: UUID) {
        jdbc.sql("update users set is_guest = false where id = :id and deleted_at is null").param("id", id).update()
    }

    /**
     * 닉네임 바꾸기. 바꿨으면 true, 다른 사람이 쓰고 있으면 false.
     * 대소문자만 다른 닉네임도 겹치는 걸로 본다 (users_nickname_lower_idx)
     */
    fun changeNickname(id: UUID, nickname: String): Boolean =
        try {
            jdbc.sql("update users set nickname = :nickname where id = :id and deleted_at is null")
                .param("id", id)
                .param("nickname", nickname)
                .update() == 1
        } catch (_: org.springframework.dao.DuplicateKeyException) {
            false
        }

    /**
     * 탈퇴: 표시만 남기고 닉네임은 알아볼 수 없는 값으로 바꿔 놓아준다 (spec.md "개인정보 파기").
     * 이미 탈퇴했으면 false
     */
    fun softDelete(id: UUID, now: Instant): Boolean =
        jdbc.sql(
            """
            update users set deleted_at = :now, nickname = :anonymous
            where id = :id and deleted_at is null
            """.trimIndent(),
        )
            .param("id", id)
            .param("now", now.atOffset(ZoneOffset.UTC))
            // varchar(20) 안에서 최대한 길게 (17자리 hex = 68비트)
            .param("anonymous", "탈퇴-" + id.toString().replace("-", "").take(17))
            .update() == 1

    /** 탈퇴하지 않은 계정을 이 트랜잭션 끝까지 잠근다 (연결과 탈퇴가 겹치지 않게) */
    fun lockActive(id: UUID): UserAccount? =
        jdbc.sql("select id, nickname, is_guest, created_at from users where id = :id and deleted_at is null for update")
            .param("id", id)
            .query { rs, _ -> toUser(rs) }
            .optional()
            .orElse(null)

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
