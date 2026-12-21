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

/**
 * 상대 연결이 끊김 / 다시 붙음.
 * 끊김: [lossAt](서버 시계)까지 안 돌아오면 그 판은 내가 이긴다. 쉬는 시간에 끊기면 null이고, 다음 판이 시작될 때 다시 온다
 */
data class OpponentConnectionMessage(val type: String, val matchId: UUID, val graceMs: Long?, val lossAt: Long?)

enum class MatchPhase { COUNTDOWN, LIVE, BREAK, FINISHED }

/** 지금 경기 상태 (`/app/matches/{id}/state` 구독 답) */
data class MatchStateMessage(
    val type: String = "MATCH_STATE",
    val matchId: UUID,
    val code: String,
    val phase: MatchPhase,
    // 앱이 꺼졌다 다시 켜져도 화면을 다시 그릴 수 있게 MATCH_START 내용도 싣는다
    val bestOf: Int,
    val roundSeconds: Int,
    val playerHp: Int,
    val wager: String,
    val evenFooting: Boolean,
    val me: SideInfo,
    val opponent: SideInfo,
    val weapon: WeaponInfo,
    val round: Int,
    val serverTime: Long,
    /** 지금(또는 방금 끝난) 판의 시작·끝 */
    val startsAt: Long,
    val endsAt: Long,
    /** 쉬는 시간이면 다음 판 카운트다운이 시작되는 시각, 아니면 null */
    val nextRoundAt: Long?,
    val hp: Pair2,
    val score: Pair2,
    val opponentConnected: Boolean,
    /** 상대가 끊겨 있으면 이 시각까지 안 돌아올 때 이번 판을 내가 이긴다 */
    val opponentLossAt: Long?,
)

/** 두 사람 누적 전적 (받는 사람 기준) */
data class HeadToHeadView(val wins: Int, val losses: Int, val draws: Int)

/** 결과 저장이 끝남. 둘의 전적(이번 경기 포함)과 공유 링크 */
data class MatchSavedMessage(
    val type: String = "MATCH_SAVED",
    val matchId: UUID,
    val headToHead: HeadToHeadView,
    /** 링크를 못 만들었으면 null */
    val shareUrl: String?,
)
