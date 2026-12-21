package com.laserops.single

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

data class StageProgress(val stageCode: String, val stars: Int, val bestTimeMs: Long)

data class StoredStoryResult(
    val clientResultId: UUID,
    val stageCode: String,
    val cleared: Boolean,
    val accepted: Boolean,
    val stars: Int,
    val unlocked: List<String>,
)

@Repository
class StoryRepository(
    private val jdbc: JdbcClient,
    private val jsonMapper: JsonMapper,
) {

    /** 이 트랜잭션이 끝날 때까지 같은 사용자의 다른 제출을 기다리게 한다 (열림 계산이 겹치지 않게) */
    fun lockUser(userId: UUID) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
            .param("key", "story:$userId")
            .query { _, _ -> Unit }
            .list()
    }

    fun progress(userId: UUID): Map<String, StageProgress> =
        jdbc.sql("select stage_code, stars, best_time_ms from story_progress where user_id = :userId")
            .param("userId", userId)
            .query { rs, _ -> StageProgress(rs.getString("stage_code"), rs.getInt("stars"), rs.getLong("best_time_ms")) }
            .list()
            .associateBy { it.stageCode }

    /** 클리어 기록을 반영한다. 별은 많은 쪽, 시간은 짧은 쪽, 처음 깬 시각은 그대로 */
    fun recordClear(userId: UUID, stageCode: String, stars: Int, timeMs: Long, now: Instant) {
        jdbc.sql(
            """
            insert into story_progress (user_id, stage_code, stars, best_time_ms, cleared_at, updated_at)
            values (:userId, :stage, :stars, :timeMs, :now, :now)
            on conflict (user_id, stage_code) do update set
                stars = greatest(story_progress.stars, excluded.stars),
                best_time_ms = least(story_progress.best_time_ms, excluded.best_time_ms),
                updated_at = excluded.updated_at
            """.trimIndent(),
        )
            .param("userId", userId)
            .param("stage", stageCode)
            .param("stars", stars)
            .param("timeMs", timeMs)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update()
    }

    /** 같은 사용자의 같은 resultId가 이미 있으면 저장하지 않고 false (오프라인 재전송) */
    fun insertIfAbsent(
        userId: UUID,
        clientResultId: UUID,
        result: StoryResultSubmission,
        stars: Int,
        status: RankingRunStatus,
        suspectReasons: List<String>,
        unlocked: List<String>,
        now: Instant,
    ): Boolean =
        jdbc.sql(
            """
            insert into story_results (
                id, user_id, client_result_id, config_version, stage_code, weapon_code, cleared, stars,
                play_ms, shots, hits, kills, hp_left, max_hp, wave_durations_ms, status, suspect_reasons, unlocked, created_at
            ) values (
                :id, :userId, :clientResultId, :configVersion, :stage, :weapon, :cleared, :stars,
                :playMs, :shots, :hits, :kills, :hpLeft, :maxHp, :waves::jsonb, :status, :reasons::jsonb, :unlocked::jsonb, :now
            )
            on conflict (user_id, client_result_id) do nothing
            """.trimIndent(),
        )
            .param("id", UUID.randomUUID())
            .param("userId", userId)
            .param("clientResultId", clientResultId)
            .param("configVersion", result.configVersion)
            .param("stage", result.stageCode)
            .param("weapon", result.weaponCode)
            .param("cleared", result.cleared)
            .param("stars", stars)
            .param("playMs", result.playMs)
            .param("shots", result.shots)
            .param("hits", result.hits)
            .param("kills", result.kills)
            .param("hpLeft", result.hpLeft)
            .param("maxHp", result.maxHp)
            .param("waves", jsonMapper.writeValueAsString(result.waveDurationsMs))
            .param("status", status.name)
            .param("reasons", jsonMapper.writeValueAsString(suspectReasons))
            .param("unlocked", jsonMapper.writeValueAsString(unlocked))
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update() == 1

    fun find(userId: UUID, clientResultId: UUID): StoredStoryResult? =
        jdbc.sql(
            """
            select client_result_id, stage_code, cleared, status, stars, unlocked::text as unlocked
            from story_results where user_id = :userId and client_result_id = :id
            """.trimIndent(),
        )
            .param("userId", userId)
            .param("id", clientResultId)
            .query { rs, _ ->
                StoredStoryResult(
                    clientResultId = rs.getObject("client_result_id", UUID::class.java),
                    stageCode = rs.getString("stage_code"),
                    cleared = rs.getBoolean("cleared"),
                    accepted = rs.getString("status") == RankingRunStatus.VALID.name,
                    stars = rs.getInt("stars"),
                    unlocked = jsonMapper.readValue(rs.getString("unlocked")),
                )
            }
            .list()
            .firstOrNull()
}
