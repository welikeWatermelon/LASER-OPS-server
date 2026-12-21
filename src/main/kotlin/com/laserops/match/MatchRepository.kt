package com.laserops.match

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.ZoneOffset

@Repository
class MatchRepository(private val jdbc: JdbcClient) {

    @Transactional
    fun save(result: MatchResult, configVersion: Int) {
        jdbc.sql(
            """
            insert into matches (id, mode, room_code, config_version, best_of, round_seconds, even_footing,
                wager_text, winner_user_id, end_reason, started_at, ended_at)
            values (:id, 'DUEL', :code, :configVersion, :bestOf, :roundSeconds, :evenFooting,
                :wager, :winner, :reason, :startedAt, :endedAt)
            """.trimIndent(),
        )
            .param("id", result.matchId)
            .param("code", result.roomCode)
            .param("configVersion", configVersion)
            .param("bestOf", result.rules.bestOf)
            .param("roundSeconds", result.rules.roundSeconds)
            .param("evenFooting", result.rules.evenFooting)
            .param("wager", result.rules.wager)
            .param("winner", result.winnerId)
            .param("reason", result.endReason.name)
            .param("startedAt", Instant.ofEpochMilli(result.startedAt).atOffset(ZoneOffset.UTC))
            .param("endedAt", Instant.ofEpochMilli(result.endedAt).atOffset(ZoneOffset.UTC))
            .update()
        result.players.forEachIndexed { seat, player ->
            val s = result.stats.getValue(player.userId)
            jdbc.sql(
                """
                insert into match_players (match_id, user_id, team_no, weapon_code, score, kills, deaths, hits, shots)
                values (:matchId, :userId, :teamNo, :weapon, :score, :kills, :deaths, :hits, :shots)
                """.trimIndent(),
            )
                .param("matchId", result.matchId)
                .param("userId", player.userId)
                .param("teamNo", seat + 1)
                .param("weapon", player.chosenWeaponCode)
                .param("score", s.roundsWon)
                .param("kills", s.kills)
                .param("deaths", s.deaths)
                .param("hits", s.hits)
                .param("shots", s.shots)
                .update()
        }
    }
}
