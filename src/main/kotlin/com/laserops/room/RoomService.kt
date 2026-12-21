package com.laserops.room

import org.springframework.stereotype.Service
import java.security.SecureRandom
import java.time.Clock
import java.util.UUID

sealed class RoomResult {
    data class Ok(val room: Room) : RoomResult()
    data object NotFound : RoomResult()
    data object Full : RoomResult()
    data object NotWaiting : RoomResult()
    data object InOtherRoom : RoomResult()
}

class RoomCodeExhaustedException : RuntimeException("빈 방 코드를 찾지 못했습니다")

/** 다른 모듈(나중의 match)이 방을 볼 때 쓰는 입구 */
interface RoomQueryService {
    fun findRoom(code: String): Room?
}

@Service
class RoomService(
    private val rooms: RoomRepository,
    private val properties: RoomProperties,
    private val clock: Clock,
) : RoomQueryService {

    private val random = SecureRandom()
    private val ttlSeconds get() = properties.waitingTtl.seconds

    /**
     * 새 방. 사람은 방 하나에만 있을 수 있다: 다른 방에 있었으면 거기서 나오고(방장이었으면 그 방은 닫힌다) 새로 만든다.
     * 코드는 4자리 숫자를 무작위로 골라, 쓰고 있지 않은 것이 나올 때까지 몇 번 다시 뽑는다.
     */
    fun create(mode: RoomMode, hostId: UUID, hostNickname: String): Room {
        val host = RoomPlayer(hostId, hostNickname, clock.millis())
        repeat(MAX_CODE_ATTEMPTS) {
            val code = "%04d".format(random.nextInt(10_000))
            if (rooms.createIfAbsent(code, mode, host, ttlSeconds)) {
                // 같은 사람이 동시에 또 만들었으면 방금 만든 방은 이미 닫혔을 수 있다 (나중 요청이 이긴다).
                // 그때는 남아 있는 방을 주고, 그 사이에 그것마저 바뀌었으면 만든 그대로를 돌려준다. 어느 쪽이든 오류는 아니다
                return rooms.find(code, clock.instant())
                    ?: rooms.currentRoomCode(hostId)?.let { rooms.find(it, clock.instant()) }
                    ?: Room(code, mode, RoomState.WAITING, hostId, mode.maxPlayers, listOf(host), clock.instant().plusSeconds(ttlSeconds))
            }
        }
        throw RoomCodeExhaustedException()
    }

    override fun findRoom(code: String): Room? = if (isValidCode(code)) rooms.find(code, clock.instant()) else null

    /** 자리 잡기. 이미 들어와 있으면 그대로 성공 (재시도 안전) */
    fun join(code: String, userId: UUID, nickname: String): RoomResult {
        if (!isValidCode(code)) return RoomResult.NotFound
        return when (rooms.join(code, RoomPlayer(userId, nickname, clock.millis()), ttlSeconds)) {
            JoinOutcome.JOINED, JoinOutcome.ALREADY_IN ->
                rooms.find(code, clock.instant())?.let { RoomResult.Ok(it) } ?: RoomResult.NotFound
            JoinOutcome.NOT_FOUND -> RoomResult.NotFound
            JoinOutcome.FULL -> RoomResult.Full
            JoinOutcome.NOT_WAITING -> RoomResult.NotWaiting
            JoinOutcome.IN_OTHER_ROOM -> RoomResult.InOtherRoom
        }
    }

    /** 나가기. 방장이 나가면 방이 닫힌다. 없는 방·없던 사람이어도 조용히 끝난다 */
    fun leave(code: String, userId: UUID) {
        if (isValidCode(code)) rooms.leave(code, userId)
    }

    companion object {
        private const val MAX_CODE_ATTEMPTS = 20
        private val CODE_PATTERN = Regex("^[0-9]{4}$")

        fun isValidCode(code: String) = CODE_PATTERN.matches(code)
    }
}
