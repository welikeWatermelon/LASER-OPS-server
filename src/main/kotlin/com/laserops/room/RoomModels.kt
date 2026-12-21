package com.laserops.room

import java.time.Instant
import java.util.UUID

/** 방 종류. 지금은 1:1 대결만 만든다 (개인전·팀전은 멀티 단계에서 추가) */
enum class RoomMode(val maxPlayers: Int) {
    DUEL(2),
}

/** 대기 → 경기 중 → 끝남. 끝난 방은 결과를 보여줄 동안(5분) 남았다가 사라진다 */
enum class RoomState { WAITING, PLAYING, FINISHED }

data class RoomPlayer(
    val userId: UUID,
    val nickname: String,
    val joinedAtMs: Long,
    /** 준비 완료. 방장이 규칙을 바꾸면 모두 풀린다 */
    val ready: Boolean = false,
    /** 준비할 때 고른 무기 (`game_configs.weapons`의 코드) */
    val weaponCode: String? = null,
)

/** 1:1 대결 규칙 (DUEL-02). 방장만 바꿀 수 있고, 시작 전까지만 바꿀 수 있다 */
data class DuelSettings(
    /** 내기 내용 (예: 설거지 일주일). 비어 있으면 내기 없음 */
    val wager: String = "",
    /** 몇 판 중 과반을 먼저 이기면 승리. 3이면 3판 2선승 */
    val bestOf: Int = 3,
    /** 한 판 제한 시간(초) */
    val roundSeconds: Int = 90,
    /** 켜면 해금한 무기와 상관없이 둘 다 같은 스탯으로 싸운다 */
    val evenFooting: Boolean = false,
) {
    companion object {
        const val MAX_WAGER_LENGTH = 40
        val BEST_OF_OPTIONS = setOf(1, 3, 5)
        val ROUND_SECONDS_OPTIONS = setOf(60, 90, 120)
    }
}

data class Room(
    val code: String,
    val mode: RoomMode,
    val state: RoomState,
    val hostId: UUID,
    val maxPlayers: Int,
    /** 방이 바뀔 때마다 1씩 커진다. 앱은 이보다 작은 상태가 늦게 오면 버린다 */
    val version: Long,
    /** 들어온 순서. 방장이 맨 앞 */
    val players: List<RoomPlayer>,
    val settings: DuelSettings,
    val expiresAt: Instant,
    /** 경기 중이거나 끝난 방의 경기 id */
    val matchId: UUID? = null,
)

/** 설정 바꾸기 결과 */
/** UNCHANGED: 이미 원하는 상태라 아무것도 안 바뀜 (복수전을 둘이 같이 눌렀을 때) */
enum class UpdateOutcome { UPDATED, UNCHANGED, NOT_FOUND, NOT_HOST, NOT_WAITING }

/** 준비 결과 */
enum class ReadyOutcome { UPDATED, NOT_FOUND, NOT_IN_ROOM, NOT_WAITING }

/** 입장 결과 */
enum class JoinOutcome { JOINED, ALREADY_IN, NOT_FOUND, FULL, NOT_WAITING, IN_OTHER_ROOM }
