package com.laserops.config

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
class GameConfigRepository(
    private val jdbc: JdbcClient,
    private val jsonMapper: JsonMapper,
) {

    /** published_at이 있고 [now] 이전인 설정 중 버전이 가장 큰 것 */
    fun findLatestPublished(now: Instant): GameConfig? =
        jdbc.sql(
            """
            select version, weapons::text as weapons, enemies::text as enemies,
                   stages::text as stages, published_at
            from game_configs
            where published_at is not null and published_at <= :now
            order by version desc
            limit 1
            """.trimIndent(),
        )
            .param("now", now.atOffset(ZoneOffset.UTC))
            .query { rs, _ -> toGameConfig(rs) }
            .optional()
            .orElse(null)

    private fun toGameConfig(rs: ResultSet) = GameConfig(
        version = rs.getInt("version"),
        publishedAt = rs.getObject("published_at", OffsetDateTime::class.java).toInstant(),
        weapons = jsonMapper.readValue(rs.getString("weapons")),
        enemies = jsonMapper.readValue(rs.getString("enemies")),
        stages = jsonMapper.readTree(rs.getString("stages")),
    )
}
