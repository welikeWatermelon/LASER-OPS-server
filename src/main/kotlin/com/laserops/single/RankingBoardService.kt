package com.laserops.single

import com.laserops.auth.UserQueryService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class RankingEntry(
    val rank: Int,
    val nickname: String,
    val weaponCode: String,
    val bestWave: Int,
    val isMe: Boolean,
)

data class RankingBoard(
    val period: RankingPeriod,
    val periodStart: Instant?,
    val periodEnd: Instant?,
    val entries: List<RankingEntry>,
)

data class MyRanking(
    val period: RankingPeriod,
    val periodStart: Instant?,
    val periodEnd: Instant?,
    val totalPlayers: Int,
    /** 이 기간에 VALID 기록이 없으면 null */
    val rank: Int?,
    val bestWave: Int?,
    val weaponCode: String?,
)

@Service
class RankingBoardService(
    private val board: RankingBoardRepository,
    private val users: UserQueryService,
    private val clock: Clock,
) {

    @Transactional(readOnly = true)
    fun top(period: RankingPeriod, viewerId: UUID): RankingBoard {
        val (from, to) = period.range(clock)
        val rows = board.top(from, to, TOP_SIZE)
        val nicknames = users.findActiveNicknames(rows.map { it.userId })
        // 닉네임이 없는 건 탈퇴한 계정. 탈퇴 기능을 만들 때 그 계정 기록을 랭킹에서 빼는 처리를 같이 넣는다
        val entries = rows.mapNotNull { row ->
            val nickname = nicknames[row.userId] ?: return@mapNotNull null
            RankingEntry(row.rank, nickname, row.weaponCode, row.bestWave, isMe = row.userId == viewerId)
        }
        return RankingBoard(period, from.takeIf { period != RankingPeriod.ALL }, to.takeIf { period != RankingPeriod.ALL }, entries)
    }

    @Transactional(readOnly = true)
    fun mine(period: RankingPeriod, userId: UUID): MyRanking {
        val (from, to) = period.range(clock)
        val row = board.myRank(userId, from, to)
        return MyRanking(
            period = period,
            periodStart = from.takeIf { period != RankingPeriod.ALL },
            periodEnd = to.takeIf { period != RankingPeriod.ALL },
            totalPlayers = row.totalPlayers,
            rank = row.best?.rank,
            bestWave = row.best?.bestWave,
            weaponCode = row.best?.weaponCode,
        )
    }

    companion object {
        const val TOP_SIZE = 50
    }
}
