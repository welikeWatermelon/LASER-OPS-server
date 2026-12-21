package com.laserops.room

import com.laserops.config.GameConfigService
import org.springframework.context.ApplicationEventPublisher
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
    data object NotHost : RoomResult()
    data object NotInRoom : RoomResult()
    data object UnknownWeapon : RoomResult()
}

/** 모두 준비돼 경기가 시작됐다. match 모듈이 받아 경기를 연다 */
data class RoomStartedEvent(val code: String, val matchId: UUID)

/** match 모듈이 경기가 끝났음을 알릴 때 쓰는 입구 */
interface RoomMatchLifecycle {
    fun finishMatch(code: String, matchId: UUID)

    /** 경기를 열지 못했을 때 (그 사이 누가 나감, 설정 없음 등). 방을 대기로 되돌린다 */
    fun abortStart(code: String, matchId: UUID)
}

/**
 * 방 상태가 바뀌었다. [RoomBroadcaster]가 받아 방 사람들에게 알린다.
 * [formerMembers]: 이번 변경으로 방에서 빠진 사람들 (나간 사람, 닫힌 방에 있던 사람). 이들에게도 마지막으로 한 번 알린다
 */
data class RoomChangedEvent(val code: String, val formerMembers: Set<UUID> = emptySet())

/** 설정 일부만 바꾸는 요청. null인 항목은 그대로 둔다 */
data class DuelSettingsChange(
    val wager: String? = null,
    val bestOf: Int? = null,
    val roundSeconds: Int? = null,
    val evenFooting: Boolean? = null,
) {
    /** 저장할 필드 이름 → 값. 보낸 항목만 들어간다 */
    fun fields(): Map<String, String> = buildMap {
        wager?.let { put("wager", normalizeWager(it)) }
        bestOf?.let { put("bestOf", it.toString()) }
        roundSeconds?.let { put("roundSeconds", it.toString()) }
        evenFooting?.let { put("evenFooting", it.toString()) }
    }

    /** 값이 허용 범위 밖이면 이유, 괜찮으면 null */
    fun problem(): String? {
        if (wager != null) {
            if (hasLoneSurrogate(wager)) return "내기 내용에 쓸 수 없는 문자가 있습니다"
            val normalized = normalizeWager(wager)
            if (normalized.codePointCount(0, normalized.length) > MAX_WAGER_CODE_POINTS ||
                graphemeCount(normalized) > DuelSettings.MAX_WAGER_LENGTH
            ) {
                return "내기 내용은 ${DuelSettings.MAX_WAGER_LENGTH}자까지입니다"
            }
        }
        if (bestOf != null && bestOf !in DuelSettings.BEST_OF_OPTIONS) {
            return "bestOf는 ${DuelSettings.BEST_OF_OPTIONS} 중 하나입니다"
        }
        if (roundSeconds != null && roundSeconds !in DuelSettings.ROUND_SECONDS_OPTIONS) {
            return "roundSeconds는 ${DuelSettings.ROUND_SECONDS_OPTIONS} 중 하나입니다"
        }
        return null
    }

    companion object {
        /** 글자 수와 별개로, 이모지 묶음을 아주 길게 이어 붙이는 경우를 막는 상한 */
        private const val MAX_WAGER_CODE_POINTS = 200

        /** 제어 문자와 줄·문단 구분자 (Unicode 포함) → 공백 */
        private val LINE_BREAKS = Regex("[\\p{Cc}\\p{Zl}\\p{Zp}]")

        /** 보이지 않는 서식 문자(폭 없는 공백, 글자 방향 바꾸기 등) → 지움. 이모지를 잇는 ZWJ(U+200D)는 남긴다 */
        private val FORMAT_CHARS = Regex("[\\p{Cf}&&[^\\u200D]]")

        /** 전각 공백, NBSP 등 모든 공백 → 하나로 */
        private val SPACES = Regex("[\\p{Z}\\s]+")

        fun normalizeWager(raw: String): String =
            raw.replace(LINE_BREAKS, " ").replace(FORMAT_CHARS, "").replace(SPACES, " ").trim()

        /** 화면에 보이는 글자 수 (이모지 묶음, 국기도 1자) */
        fun graphemeCount(text: String): Int {
            val it = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
            it.setText(text)
            var count = 0
            while (it.next() != java.text.BreakIterator.DONE) count++
            return count
        }

        private fun hasLoneSurrogate(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 >= text.length || !Character.isLowSurrogate(text[i + 1])) return true
                    i += 2
                    continue
                }
                if (Character.isLowSurrogate(c)) return true
                i++
            }
            return false
        }
    }
}

class RoomCodeExhaustedException : RuntimeException("빈 방 코드를 찾지 못했습니다")

/** 다른 모듈(나중의 match)이 방을 볼 때 쓰는 입구 */
interface RoomQueryService {
    fun findRoom(code: String): Room?

    fun isMember(code: String, userId: UUID): Boolean
}

@Service
class RoomService(
    private val rooms: RoomRepository,
    private val properties: RoomProperties,
    private val gameConfigs: GameConfigService,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) : RoomQueryService, RoomMatchLifecycle {

    private val random = SecureRandom()
    private val ttlSeconds get() = properties.waitingTtl.seconds

    /**
     * 새 방. 사람은 방 하나에만 있을 수 있다: 다른 방에 있었으면 거기서 나오고(방장이었으면 그 방은 닫힌다) 새로 만든다.
     * 코드는 4자리 숫자를 무작위로 골라, 쓰고 있지 않은 것이 나올 때까지 몇 번 다시 뽑는다.
     */
    fun create(mode: RoomMode, hostId: UUID, hostNickname: String): Room {
        // 다른 방에 있었다면 그 방 사람들에게도 알린다 (만들기 스크립트가 그 방에서 나온다)
        val previous = rooms.currentRoomCode(hostId)
        val previousMembers = previous?.let { findRoom(it) }?.players?.map { it.userId }?.toSet().orEmpty()
        val host = RoomPlayer(hostId, hostNickname, clock.millis())
        repeat(MAX_CODE_ATTEMPTS) {
            val code = "%04d".format(random.nextInt(10_000))
            if (rooms.createIfAbsent(code, mode, host, ttlSeconds)) {
                previous?.takeIf { it != code }?.let { events.publishEvent(RoomChangedEvent(it, previousMembers)) }
                // 같은 사람이 동시에 또 만들었으면 방금 만든 방은 이미 닫혔을 수 있다 (나중 요청이 이긴다).
                // 그때는 남아 있는 방을 주고, 그 사이에 그것마저 바뀌었으면 만든 그대로를 돌려준다. 어느 쪽이든 오류는 아니다
                return rooms.find(code, clock.instant())
                    ?: rooms.currentRoomCode(hostId)?.let { rooms.find(it, clock.instant()) }
                    ?: Room(code, mode, RoomState.WAITING, hostId, mode.maxPlayers, 1, listOf(host), DuelSettings(), clock.instant().plusSeconds(ttlSeconds))
            }
        }
        throw RoomCodeExhaustedException()
    }

    override fun findRoom(code: String): Room? = if (isValidCode(code)) rooms.find(code, clock.instant()) else null

    /** 자리 잡기. 이미 들어와 있으면 그대로 성공 (재시도 안전) */
    fun join(code: String, userId: UUID, nickname: String): RoomResult {
        if (!isValidCode(code)) return RoomResult.NotFound
        return when (rooms.join(code, RoomPlayer(userId, nickname, clock.millis()), ttlSeconds)) {
            JoinOutcome.JOINED -> {
                events.publishEvent(RoomChangedEvent(code))
                rooms.find(code, clock.instant())?.let { RoomResult.Ok(it) } ?: RoomResult.NotFound
            }
            JoinOutcome.ALREADY_IN -> rooms.find(code, clock.instant())?.let { RoomResult.Ok(it) } ?: RoomResult.NotFound
            JoinOutcome.NOT_FOUND -> RoomResult.NotFound
            JoinOutcome.FULL -> RoomResult.Full
            JoinOutcome.NOT_WAITING -> RoomResult.NotWaiting
            JoinOutcome.IN_OTHER_ROOM -> RoomResult.InOtherRoom
        }
    }

    /**
     * 대결 규칙 바꾸기. 방장만, 대기 중에만 된다.
     * 보낸 항목만 Redis에 쓴다. 방장이 토글을 빠르게 연달아 눌러 요청이 겹쳐도 서로의 변경을 지우지 않는다.
     */
    fun updateSettings(code: String, userId: UUID, change: DuelSettingsChange): RoomResult {
        if (!isValidCode(code)) return RoomResult.NotFound
        return when (rooms.updateSettings(code, userId, change.fields())) {
            UpdateOutcome.UPDATED -> {
                events.publishEvent(RoomChangedEvent(code))
                findRoom(code)?.let { RoomResult.Ok(it) } ?: RoomResult.NotFound
            }
            UpdateOutcome.UNCHANGED, UpdateOutcome.NOT_FOUND -> RoomResult.NotFound
            UpdateOutcome.NOT_HOST -> RoomResult.NotHost
            UpdateOutcome.NOT_WAITING -> RoomResult.NotWaiting
        }
    }

    /**
     * 준비 / 준비 풀기 (WebSocket READY). 준비할 때는 쓸 무기를 고른다.
     * 무기는 지금 배포 중인 설정에 있는 것만 받는다.
     */
    fun setReady(code: String, userId: UUID, ready: Boolean, weaponCode: String?): RoomResult {
        if (!isValidCode(code)) return RoomResult.NotFound
        val room = findRoom(code) ?: return RoomResult.NotFound
        if (room.players.none { it.userId == userId }) return RoomResult.NotInRoom
        if (ready) {
            val weapons = gameConfigs.currentConfig()?.weapons.orEmpty().map { it.code }.toSet()
            if (weaponCode == null || weaponCode !in weapons) return RoomResult.UnknownWeapon
        }
        return when (rooms.setReady(code, userId, ready, if (ready) weaponCode else null)) {
            ReadyOutcome.UPDATED -> {
                // 둘 다 준비되면 바로 시작한다 (화면 17). 방 상태(PLAYING)를 먼저 알리고 경기를 연다
                val matchId = UUID.randomUUID()
                val started = ready && rooms.tryStart(code, matchId, playingTtlSeconds(room.settings))
                events.publishEvent(RoomChangedEvent(code))
                if (started) events.publishEvent(RoomStartedEvent(code, matchId))
                findRoom(code)?.let { RoomResult.Ok(it) } ?: RoomResult.NotFound
            }
            ReadyOutcome.NOT_FOUND -> RoomResult.NotFound
            ReadyOutcome.NOT_IN_ROOM -> RoomResult.NotInRoom
            ReadyOutcome.NOT_WAITING -> RoomResult.NotWaiting
        }
    }

    /** 나가기. 방장이 나가면 방이 닫힌다. 없는 방·없던 사람이어도 조용히 끝난다 */
    fun leave(code: String, userId: UUID) {
        if (!isValidCode(code)) return
        val members = findRoom(code)?.players?.map { it.userId }?.toSet().orEmpty()
        if (rooms.leave(code, userId)) {
            // 방장이 나가 방이 닫혔으면 남아 있던 사람 모두, 아니면 나간 사람에게도 마지막 상태를 보낸다
            events.publishEvent(RoomChangedEvent(code, members))
        }
    }

    /**
     * 복수전 (화면 18): 끝난 방을 같은 사람·같은 규칙으로 대기로 되돌린다. 방에 남아 있는 사람 누구나 누를 수 있다.
     * 상대가 이미 나갔으면 대기실에서 새 상대를 기다린다
     */
    fun rematch(code: String, userId: UUID): RoomResult {
        if (!isValidCode(code)) return RoomResult.NotFound
        return when (rooms.rematch(code, userId, ttlSeconds)) {
            UpdateOutcome.UPDATED -> {
                events.publishEvent(RoomChangedEvent(code))
                findRoom(code)?.let { RoomResult.Ok(it) } ?: RoomResult.NotFound
            }
            UpdateOutcome.UNCHANGED -> findRoom(code)?.let { RoomResult.Ok(it) } ?: RoomResult.NotFound
            UpdateOutcome.NOT_FOUND -> RoomResult.NotFound
            UpdateOutcome.NOT_HOST -> RoomResult.NotInRoom
            UpdateOutcome.NOT_WAITING -> RoomResult.NotWaiting
        }
    }

    override fun abortStart(code: String, matchId: UUID) {
        if (rooms.abortStart(code, matchId)) events.publishEvent(RoomChangedEvent(code))
    }

    /** 경기 중 방이 사라지지 않게: 가장 길게 가는 경우(비긴 판만 bestOf×2판)보다 넉넉히 */
    private fun playingTtlSeconds(settings: DuelSettings): Long {
        val worstCase = settings.bestOf * 2L * (settings.roundSeconds + ROUND_OVERHEAD_SECONDS) + PLAYING_TTL_MARGIN_SECONDS
        return maxOf(ttlSeconds, worstCase)
    }

    override fun finishMatch(code: String, matchId: UUID) {
        if (rooms.finish(code, matchId, properties.finishedTtl.seconds)) events.publishEvent(RoomChangedEvent(code))
    }

    /** 이 사람이 이 방에 들어가 있는지 (실시간 구독 권한 확인용) */
    override fun isMember(code: String, userId: UUID): Boolean =
        findRoom(code)?.players?.any { it.userId == userId } == true

    companion object {
        private const val MAX_CODE_ATTEMPTS = 20
        /** 판마다 카운트다운·쉬는 시간 몫 */
        private const val ROUND_OVERHEAD_SECONDS = 30L
        private const val PLAYING_TTL_MARGIN_SECONDS = 600L
        private val CODE_PATTERN = Regex("^[0-9]{4}$")

        fun isValidCode(code: String) = CODE_PATTERN.matches(code)
    }
}
