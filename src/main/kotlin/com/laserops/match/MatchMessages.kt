package com.laserops.match

import com.laserops.config.WeaponStat
import java.util.UUID

/** 받는 사람 기준 편: 나, 상대, 비김 */
enum class Side { ME, OPPONENT, DRAW }

/** 받는 사람 기준 (나, 상대) 한 쌍 */
data class Pair2(val me: Int, val opponent: Int)

data class SideInfo(val nickname: String, val weaponCode: String)

/** 이번 경기에서 내 판정에 쓰는 무기 스탯 (스탯 통일이면 통일된 값) */
data class WeaponInfo(val damage: Int, val rpm: Int, val magazineSize: Int, val reloadMs: Int) {
    constructor(stat: WeaponStat) : this(stat.damage, stat.rpm, stat.magazineSize, stat.reloadMs)
}

data class StatLine(val shots: Int, val hits: Int)

data class StatsPair(val me: StatLine, val opponent: StatLine)

/** `/user/queue/match`로 나가는 메시지들. 계약: docs/contracts/realtime.md "경기 진행" */
data class MatchStartMessage(
    val type: String = "MATCH_START",
    val matchId: UUID,
    val code: String,
    val bestOf: Int,
    val roundSeconds: Int,
    val playerHp: Int,
    val wager: String,
    val evenFooting: Boolean,
    val me: SideInfo,
    val opponent: SideInfo,
    val weapon: WeaponInfo,
)

data class RoundStartMessage(
    val type: String = "ROUND_START",
    val matchId: UUID,
    val round: Int,
    /** 서버가 이 메시지를 만든 시각 (앱이 시계 차이를 잴 때 쓴다) */
    val serverTime: Long,
    val startsAt: Long,
    val endsAt: Long,
    val hp: Pair2,
    val score: Pair2,
)

data class HitMessage(
    val type: String = "HIT",
    val matchId: UUID,
    val round: Int,
    val shotId: UUID,
    val target: Side,
    val damage: Int,
    val remainingHp: Int,
)

data class ShotRejectedMessage(val type: String = "SHOT_REJECTED", val matchId: UUID, val shotId: UUID, val reason: ShotRejection)

data class RoundEndMessage(
    val type: String = "ROUND_END",
    val matchId: UUID,
    val round: Int,
    val winner: Side,
    val reason: EndReason,
    val score: Pair2,
)

data class MatchEndMessage(
    val type: String = "MATCH_END",
    val matchId: UUID,
    val winner: Side,
    val reason: EndReason,
    val score: Pair2,
    val wager: String,
    val stats: StatsPair,
)

/** 상대 연결이 끊김 / 다시 붙음. 끊겼을 때 [graceMs] 안에 안 돌아오면 그 판은 상대(=나)가 이긴다 */
data class OpponentConnectionMessage(val type: String, val matchId: UUID, val graceMs: Long?)

enum class MatchPhase { COUNTDOWN, LIVE, BREAK, FINISHED }

/** 지금 경기 상태 (`/app/matches/{id}/state` 구독 답) */
data class MatchStateMessage(
    val type: String = "MATCH_STATE",
    val matchId: UUID,
    val phase: MatchPhase,
    val round: Int,
    val serverTime: Long,
    val startsAt: Long,
    val endsAt: Long,
    val hp: Pair2,
    val score: Pair2,
    val opponentConnected: Boolean,
)
