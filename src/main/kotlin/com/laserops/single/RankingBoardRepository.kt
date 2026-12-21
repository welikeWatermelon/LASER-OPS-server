package com.laserops.single

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** 사용자 한 명의 기간 내 최고 기록과 순위 */
data class RankedBest(
    val rank: Int,
    val userId: UUID,
    val score: Int,
    val weaponCode: String,
    val reachedAt: Instant,
)

data class MyRankRow(val totalPlayers: Int, val best: RankedBest?)

/**
 * 랭킹 조회. VALID 기록만, 사용자마다 최고 기록 하나로 줄 세운다.
 *
 * 순서: 최고 점수 높은 순 → 그 점수를 먼저 낸 순 → user_id (docs/contracts/ranking.md).
 * 같은 사용자가 같은 점수를 여러 번 냈으면 가장 먼저 낸 기록이 대표다 (시각까지 같으면 id로 고정).
 */
@Repository
class RankingBoardRepository(private val jdbc: JdbcClient) {

    fun top(from: Instant, to: Instant, limit: Int): List<RankedBest> =
        jdbc.sql("$RANKED select * from ranked order by rank limit :limit")
            .param("from", from.atOffset(ZoneOffset.UTC))
            .param("to", to.atOffset(ZoneOffset.UTC))
            .param("limit", limit)
            .query { rs, _ -> toRanked(rs) }
            .list()

    fun myRank(userId: UUID, from: Instant, to: Instant): MyRankRow =
        jdbc.sql(
            """
            $RANKED
            select (select count(*) from best) as total_players, r.*
            from (select 1) as one
            left join ranked r on r.user_id = :userId
            """.trimIndent(),
        )
            .param("from", from.atOffset(ZoneOffset.UTC))
            .param("to", to.atOffset(ZoneOffset.UTC))
            .param("userId", userId)
            .query { rs, _ ->
                MyRankRow(
                    totalPlayers = rs.getInt("total_players"),
                    best = if (rs.getObject("user_id") == null) null else toRanked(rs),
                )
            }
            .single()

    private fun toRanked(rs: java.sql.ResultSet) = RankedBest(
        rank = rs.getInt("rank"),
        userId = rs.getObject("user_id", UUID::class.java),
        score = rs.getInt("score"),
        weaponCode = rs.getString("weapon_code"),
        reachedAt = rs.getObject("created_at", java.time.OffsetDateTime::class.java).toInstant(),
    )

    private companion object {
        const val RANKED = """
            with best as (
                select distinct on (user_id) user_id, score, weapon_code, created_at, id
                from ranking_runs
                where status = 'VALID' and created_at >= :from and created_at < :to
                order by user_id, score desc, created_at asc, id
            ),
            ranked as (
                select best.*, row_number() over (order by score desc, created_at asc, user_id) as rank
                from best
            )
        """
    }
}
