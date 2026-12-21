package com.laserops.auth

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@Repository
class IdentityRepository(private val jdbc: JdbcClient) {

    /** 이 소셜 계정이 연결된 사용자 (탈퇴한 계정은 연결이 지워져 있다) */
    fun findUserId(identity: VerifiedIdentity): UUID? =
        jdbc.sql("select user_id from user_identities where provider = :p and provider_user_id = :sub")
            .param("p", identity.provider.name)
            .param("sub", identity.providerUserId)
            .query(UUID::class.java)
            .optional()
            .orElse(null)

    fun providersOf(userId: UUID): List<SocialProvider> =
        jdbc.sql("select provider from user_identities where user_id = :u order by provider")
            .param("u", userId)
            .query(String::class.java)
            .list()
            .map { SocialProvider.valueOf(it!!) }

    /** 연결했으면 true. 그 소셜 계정이나 이 사용자의 같은 제공자가 이미 있으면 false */
    fun insertIfAbsent(userId: UUID, identity: VerifiedIdentity, now: Instant): Boolean =
        jdbc.sql(
            """
            insert into user_identities (id, user_id, provider, provider_user_id, created_at)
            values (:id, :u, :p, :sub, :now)
            on conflict do nothing
            """.trimIndent(),
        )
            .param("id", UUID.randomUUID())
            .param("u", userId)
            .param("p", identity.provider.name)
            .param("sub", identity.providerUserId)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update() == 1

    fun delete(identity: VerifiedIdentity): Int =
        jdbc.sql("delete from user_identities where provider = :p and provider_user_id = :sub")
            .param("p", identity.provider.name)
            .param("sub", identity.providerUserId)
            .update()

    fun deleteAll(userId: UUID): Int =
        jdbc.sql("delete from user_identities where user_id = :u").param("u", userId).update()

    /** 같은 소셜 계정으로 동시에 처음 로그인해도 계정이 하나만 생기게 (트랜잭션 끝까지) */
    fun lock(identity: VerifiedIdentity) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
            .param("key", "identity:${identity.provider}:${identity.providerUserId}")
            .query { _, _ -> Unit }
            .list()
    }
}
