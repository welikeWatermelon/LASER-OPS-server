package com.laserops.single

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

enum class RankingRunStatus { VALID, SUSPECT }

data class StoredRankingRun(
    val clientRunId: UUID,
    val status: RankingRunStatus,
    val bestWave: Int,
    val score: Int,
)

@Repository
class RankingRunRepository(
    private val jdbc: JdbcClient,
    private val jsonMapper: JsonMapper,
) {

    /** 같은 사용자의 같은 runId가 이미 있으면 저장하지 않고 false (오프라인 재전송) */
    fun insertIfAbsent(
        userId: UUID,
        clientRunId: UUID,
        run: RankingRunSubmission,
        status: RankingRunStatus,
        suspectReasons: List<String>,
        now: Instant,
    ): Boolean =
        jdbc.sql(
            """
            insert into ranking_runs (
                id, user_id, client_run_id, config_version, weapon_code, best_wave, score,
                play_ms, shots, kills, wave_durations_ms, status, suspect_reasons, created_at
            ) values (
                :id, :userId, :clientRunId, :configVersion, :weaponCode, :bestWave, :score,
                :playMs, :shots, :kills, :waveDurations::jsonb, :status, :reasons::jsonb, :now
            )
            on conflict (user_id, client_run_id) do nothing
            """.trimIndent(),
        )
            .param("id", UUID.randomUUID())
            .param("userId", userId)
            .param("clientRunId", clientRunId)
            .param("configVersion", run.configVersion)
            .param("weaponCode", run.weaponCode)
            .param("bestWave", run.bestWave)
            .param("score", run.score)
            .param("playMs", run.playMs)
            .param("shots", run.shots)
            .param("kills", run.kills)
            .param("waveDurations", jsonMapper.writeValueAsString(run.waveDurationsMs))
            .param("status", status.name)
            .param("reasons", jsonMapper.writeValueAsString(suspectReasons))
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update() == 1

    fun find(userId: UUID, clientRunId: UUID): StoredRankingRun? =
        jdbc.sql(
            """
            select client_run_id, status, best_wave, score
            from ranking_runs where user_id = :userId and client_run_id = :clientRunId
            """.trimIndent(),
        )
            .param("userId", userId)
            .param("clientRunId", clientRunId)
            .query { rs, _ ->
                StoredRankingRun(
                    clientRunId = rs.getObject("client_run_id", UUID::class.java),
                    status = RankingRunStatus.valueOf(rs.getString("status")),
                    bestWave = rs.getInt("best_wave"),
                    score = rs.getInt("score"),
                )
            }
            .list()
            .firstOrNull()
}
