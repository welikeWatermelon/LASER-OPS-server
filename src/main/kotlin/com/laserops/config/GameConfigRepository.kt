package com.laserops.config

import org.slf4j.LoggerFactory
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

    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * published_at이 있고 [now] 이전인 설정 중 버전이 가장 큰 **올바른** 것.
     * 값 규칙을 어긴 버전은 경고를 남기고 건너뛴다. 앱도 그 버전을 거절하므로,
     * 서버가 그 버전을 쓰면 앱과 서버의 스탯이 어긋난다.
     */
    fun findLatestPublished(now: Instant): GameConfig? =
        jdbc.sql(
            """
            select version, weapons::text as weapons, enemies::text as enemies,
                   stages::text as stages, published_at
            from game_configs
            where published_at is not null and published_at <= :now
            order by version desc
            """.trimIndent(),
        )
            .param("now", now.atOffset(ZoneOffset.UTC))
            .query { rs, _ -> toValidGameConfig(rs) }
            .stream()
            .use { rows -> rows.filter { it != null }.findFirst().orElse(null) }

    /** 배포된(published_at <= now) 특정 버전. 값 규칙을 어겼으면 null */
    fun findPublishedVersion(version: Int, now: Instant): GameConfig? =
        jdbc.sql(
            """
            select version, weapons::text as weapons, enemies::text as enemies,
                   stages::text as stages, published_at
            from game_configs
            where version = :version and published_at is not null and published_at <= :now
            """.trimIndent(),
        )
            .param("version", version)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .query { rs, _ -> toValidGameConfig(rs) }
            .list()
            .firstOrNull()

    private fun toValidGameConfig(rs: ResultSet): GameConfig? {
        val version = rs.getInt("version")
        val config = runCatching {
            GameConfig(
                version = version,
                publishedAt = rs.getObject("published_at", OffsetDateTime::class.java).toInstant(),
                weapons = jsonMapper.readValue(rs.getString("weapons")),
                enemies = jsonMapper.readValue(rs.getString("enemies")),
                stages = jsonMapper.readTree(rs.getString("stages")),
            )
        }.getOrElse { error ->
            log.warn("게임 설정 v{}을 읽지 못해 건너뜁니다: {}", version, error.message)
            return null
        }
        val problems = GameConfigValidator.problems(config)
        if (problems.isNotEmpty()) {
            log.warn("게임 설정 v{}이 값 규칙을 어겨 건너뜁니다: {}", version, problems)
            return null
        }
        return config
    }
}
