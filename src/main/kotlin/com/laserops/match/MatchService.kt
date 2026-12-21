package com.laserops.match

import com.laserops.common.ConnectionTracker
import com.laserops.common.UserConnectedEvent
import com.laserops.common.UserDisconnectedEvent
import com.laserops.config.GameConfigService
import com.laserops.room.RoomChangedEvent
import com.laserops.room.RoomMatchLifecycle
import com.laserops.room.RoomQueryService
import com.laserops.room.RoomStartedEvent
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 진행 중인 1:1 경기들. **경기 상태는 서버 메모리에 있다** (서버 한 대 전제, 다시 켜지면 진행 중 경기는 사라진다).
 * match 모듈을 따로 떼어낼 때 Redis(`match:{id}:state`)로 옮긴다.
 */
@Service
class MatchService(
    private val rooms: RoomQueryService,
    private val roomLifecycle: RoomMatchLifecycle,
    private val gameConfigs: GameConfigService,
    private val repository: MatchRepository,
    private val messaging: SimpMessagingTemplate,
    private val properties: MatchProperties,
    private val connections: ConnectionTracker,
    private val matchQueries: MatchQueryService,
    private val shareLinks: MatchShareLinks,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val matches = ConcurrentHashMap<UUID, DuelMatch>()
    private val configVersions = ConcurrentHashMap<UUID, Int>()
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "match-timer").apply { isDaemon = true } }

    /** 경기 결과 저장·방 정리. 경기 잠금과 타이머 스레드를 막지 않게 따로 돈다 */
    private val afterMatch = Executors.newSingleThreadExecutor { Thread(it, "match-after").apply { isDaemon = true } }

    @PreDestroy
    fun shutdown() {
        timer.shutdownNow()
        afterMatch.shutdown()
    }

    /**
     * 방에서 모두 준비해 시작되면 경기를 연다.
     * 열 수 없으면(그 사이 누가 나감, 설정이 바뀌어 고른 무기가 없음 등) 방을 대기로 되돌린다. 이 오류가 준비 요청으로 번지지 않게 한다
     */
    @EventListener
    fun onRoomStarted(event: RoomStartedEvent) {
        try {
            val match = buildMatch(event)
            if (match == null) {
                roomLifecycle.abortStart(event.code, event.matchId)
                return
            }
            matches[event.matchId] = match
            match.start()
            // 시작하는 사이에 이미 연결이 끊겨 있던 사람 (연결 상태를 읽고 알리는 사이에 바뀌지 않게 한 번에)
            match.players.forEach { p -> connections.ifDisconnected(p.userId) { match.onDisconnect(p.userId) } }
        } catch (e: Exception) {
            log.error("경기를 열지 못했습니다: room={}", event.code, e)
            matches.remove(event.matchId)
            configVersions.remove(event.matchId)
            runCatching { roomLifecycle.abortStart(event.code, event.matchId) }
        }
    }

    private fun buildMatch(event: RoomStartedEvent): DuelMatch? {
        val room = rooms.findRoom(event.code) ?: return null
        if (room.matchId != event.matchId || room.players.size != 2) return null
        val config = gameConfigs.currentConfig() ?: return null.also { log.error("배포된 게임 설정이 없어 경기를 열 수 없습니다") }
        val byCode = config.weapons.associateBy { it.code }
        // 스탯 통일: 모두 설정의 첫 무기(기본 무기) 스탯으로 판정한다
        val even = config.weapons.firstOrNull() ?: return null
        val players = room.players.map { p ->
            // 준비한 뒤 설정이 바뀌어 고른 무기가 사라졌으면 경기를 열지 않고 다시 고르게 한다
            val chosen = byCode[p.weaponCode] ?: return null
            MatchPlayer(p.userId, p.nickname, chosen.code, if (room.settings.evenFooting) even else chosen)
        }
        val rules = MatchRules(
            bestOf = room.settings.bestOf,
            roundSeconds = room.settings.roundSeconds,
            wager = room.settings.wager,
            evenFooting = room.settings.evenFooting,
            playerHp = properties.playerHp,
            hitAngleDeg = properties.hitAngleDeg,
            maxDistanceM = properties.maxDistanceM,
            countdownMs = properties.countdown.toMillis(),
            roundBreakMs = properties.roundBreak.toMillis(),
            clockSkewMs = properties.clockSkew.toMillis(),
            maxShotDelayMs = properties.maxShotDelay.toMillis(),
            fireBurst = properties.fireBurst,
            reconnectGraceMs = properties.reconnectGrace.toMillis(),
            maxRounds = room.settings.bestOf * properties.maxRoundsFactor,
        )
        configVersions[event.matchId] = config.version
        return DuelMatch(event.matchId, event.code, players, rules, clock::millis, ::schedule, output)
    }

    /** 경기 중에 방을 나가면 진다 (방장이 나가 방이 닫힌 경우 포함) */
    @EventListener
    fun onRoomChanged(event: RoomChangedEvent) {
        val active = matches.values.filter { it.roomCode == event.code && !it.finished }
        if (active.isEmpty()) return
        val members = rooms.findRoom(event.code)?.players?.map { it.userId }?.toSet().orEmpty()
        active.forEach { match ->
            match.players.firstOrNull { it.userId !in members }?.let { match.forfeit(it.userId) }
        }
    }

    @EventListener
    fun onUserDisconnected(event: UserDisconnectedEvent) =
        matches.values.filter { m -> m.players.any { it.userId == event.userId } }.forEach { it.onDisconnect(event.userId) }

    @EventListener
    fun onUserConnected(event: UserConnectedEvent) =
        matches.values.filter { m -> m.players.any { it.userId == event.userId } }.forEach { it.onReconnect(event.userId) }

    /** 지금 경기 상태. 진행 중인 경기가 아니거나 경기에 나온 사람이 아니면 null */
    fun snapshot(matchId: UUID, userId: UUID): MatchStateMessage? = matches[matchId]?.snapshot(userId)

    /** 진행 중인 경기면 나온 사람만 true, 진행 중이 아니면 true (답으로 MATCH_NOT_FOUND를 받게) */
    fun mayWatch(matchId: UUID, userId: UUID): Boolean = matches[matchId]?.players?.any { it.userId == userId } ?: true

    fun fire(matchId: UUID, userId: UUID, shot: Shot): Boolean {
        val match = matches[matchId] ?: return false
        match.fire(userId, shot)
        return true
    }

    private fun schedule(delayMs: Long, task: () -> Unit) {
        timer.schedule({
            try {
                task()
            } catch (e: Exception) {
                log.error("경기 타이머 작업 실패", e)
            }
        }, delayMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
    }

    private val output = object : MatchOutput {
        override fun send(userId: UUID, message: Any) {
            messaging.convertAndSendToUser(userId.toString(), MATCH_QUEUE, message)
        }

        override fun finished(result: MatchResult) {
            matches.remove(result.matchId)
            val version = configVersions.remove(result.matchId) ?: 0
            afterMatch.execute { saveAndClose(result, version) }
        }
    }

    /** 결과를 저장하고 방을 끝남으로 바꾼다 (방 사람들에게 ROOM_STATE FINISHED가 간다) */
    private fun saveAndClose(result: MatchResult, version: Int) {
        val saved = try {
            repository.save(result, version)
            true
        } catch (e: Exception) {
            log.error("경기 결과 저장 실패: match={}", result.matchId, e)
            false
        }
        // 방부터 끝냄으로 바꿔 복수전을 바로 누를 수 있게 한다
        try {
            roomLifecycle.finishMatch(result.roomCode, result.matchId)
        } catch (e: Exception) {
            log.error("방 종료 처리 실패: room={}", result.roomCode, e)
        }
        if (saved) sendSaved(result)
    }

    /** 저장이 끝나면 두 사람에게 누적 전적과 공유 링크를 보낸다 (MATCH_END 다음에 온다) */
    private fun sendSaved(result: MatchResult) {
        val link = runCatching { shareLinks.linkFor(result.matchId) }
            .onFailure { log.error("공유 링크를 만들지 못했습니다: match={}", result.matchId, it) }
            .getOrNull()
        val (a, b) = result.players
        // 한 사람이 실패해도 다른 사람에게는 보낸다. 못 받은 앱은 GET /matches/{id}로 다시 읽는다
        listOf(a to b, b to a).forEach { (me, opponent) ->
            try {
                val record = matchQueries.headToHead(me.userId, opponent.userId)
                output.send(
                    me.userId,
                    MatchSavedMessage(matchId = result.matchId, headToHead = HeadToHeadView(record.wins, record.losses, record.draws), shareUrl = link),
                )
            } catch (e: Exception) {
                log.error("결과 저장 알림 실패: match={}, user={}", result.matchId, me.userId, e)
            }
        }
    }

    companion object {
        const val MATCH_QUEUE = "/queue/match"
    }
}
