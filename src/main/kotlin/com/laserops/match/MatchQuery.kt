package com.laserops.match

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID

data class MatchPlayerSummary(
    val userId: UUID,
    val seat: Int,
    val weaponCode: String,
    val roundsWon: Int,
    val shots: Int,
    val hits: Int,
)

/** 저장된 1:1 경기 결과 */
data class MatchSummary(
    val matchId: UUID,
    val roomCode: String,
    val bestOf: Int,
    val wager: String,
    val winnerId: UUID?,
    val endReason: EndReason,
    val endedAt: Instant,
    /** 자리 순서 (방장이 1) */
    val players: List<MatchPlayerSummary>,
)

/** 두 사람의 누적 전적 (a 기준) */
data class HeadToHead(val wins: Int, val losses: Int, val draws: Int)

/**
 * 경기 결과 공유 링크를 만드는 입구. 구현은 share 모듈이 한다
 * (match가 share를 모르게 해서, 나중에 match만 다른 서버로 뗄 수 있게)
 */
interface MatchShareLinks {
    /** 경기마다 하나. 이미 있으면 그 링크 */
    fun linkFor(matchId: UUID): String
}

/** 다른 모듈(share)이 경기 결과를 읽을 때 쓰는 입구 */
interface MatchQueryService {
    fun findSummary(matchId: UUID): MatchSummary?

    /** a와 b가 둘이 붙은 1:1 경기 전적 (a 기준) */
    fun headToHead(a: UUID, b: UUID): HeadToHead
}

@Service
class JdbcMatchQueryService(private val jdbc: JdbcClient) : MatchQueryService {

    override fun findSummary(matchId: UUID): MatchSummary? {
        val players = jdbc.sql(
            "select user_id, team_no, weapon_code, score, shots, hits from match_players where match_id = :id order by team_no",
        )
            .param("id", matchId)
            .query { rs, _ ->
                MatchPlayerSummary(
                    userId = rs.getObject("user_id", UUID::class.java),
                    seat = rs.getInt("team_no"),
                    weaponCode = rs.getString("weapon_code"),
                    roundsWon = rs.getInt("score"),
                    shots = rs.getInt("shots"),
                    hits = rs.getInt("hits"),
                )
            }
            .list()
        if (players.isEmpty()) return null
        return jdbc.sql("select room_code, best_of, wager_text, winner_user_id, end_reason, ended_at from matches where id = :id")
            .param("id", matchId)
            .query { rs, _ ->
                MatchSummary(
                    matchId = matchId,
                    roomCode = rs.getString("room_code"),
                    bestOf = rs.getInt("best_of"),
                    wager = rs.getString("wager_text"),
                    winnerId = rs.getObject("winner_user_id", UUID::class.java),
                    endReason = EndReason.valueOf(rs.getString("end_reason")),
                    endedAt = rs.getObject("ended_at", java.time.OffsetDateTime::class.java).toInstant(),
                    players = players,
                )
            }
            .list()
            .firstOrNull()
    }

    override fun headToHead(a: UUID, b: UUID): HeadToHead =
        jdbc.sql(
            """
            select
                count(*) filter (where m.winner_user_id = :a) as wins,
                count(*) filter (where m.winner_user_id = :b) as losses,
                count(*) filter (where m.winner_user_id is null) as draws
            from match_players pa
            join match_players pb on pb.match_id = pa.match_id and pb.user_id = :b
            join matches m on m.id = pa.match_id
            where pa.user_id = :a
              and m.mode = 'DUEL'
            """.trimIndent(),
        )
            .param("a", a)
            .param("b", b)
            .query { rs, _ -> HeadToHead(rs.getInt("wins"), rs.getInt("losses"), rs.getInt("draws")) }
            .single()
}
