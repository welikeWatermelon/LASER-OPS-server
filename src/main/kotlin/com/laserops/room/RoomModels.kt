package com.laserops.room

import java.time.Instant
import java.util.UUID

/** 방 종류. 지금은 1:1 대결만 만든다 (개인전·팀전은 멀티 단계에서 추가) */
enum class RoomMode(val maxPlayers: Int) {
    DUEL(2),
}

enum class RoomState { WAITING }

data class RoomPlayer(val userId: UUID, val nickname: String, val joinedAtMs: Long)

data class Room(
    val code: String,
    val mode: RoomMode,
    val state: RoomState,
    val hostId: UUID,
    val maxPlayers: Int,
    /** 들어온 순서. 방장이 맨 앞 */
    val players: List<RoomPlayer>,
    val expiresAt: Instant,
)

/** 입장 결과 */
enum class JoinOutcome { JOINED, ALREADY_IN, NOT_FOUND, FULL, NOT_WAITING, IN_OTHER_ROOM }
