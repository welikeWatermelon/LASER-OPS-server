package com.laserops.match

import com.laserops.config.GameConfigService
import com.laserops.room.RoomChangedEvent
import com.laserops.room.RoomMatchLifecycle
import com.laserops.room.RoomQueryService
import com.laserops.room.RoomStartedEvent
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.EnableConfigurationProperties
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
@EnableConfigurationProperties(MatchProperties::class)
class MatchService(
    private val rooms: RoomQueryService,
    private val roomLifecycle: RoomMatchLifecycle,
    private val gameConfigs: GameConfigService,
    private val repository: MatchRepository,
    private val messaging: SimpMessagingTemplate,
    private val properties: MatchProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val matches = ConcurrentHashMap<UUID, DuelMatch>()
    private val configVersions = ConcurrentHashMap<UUID, Int>()
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "match-timer").apply { isDaemon = true } }

    @PreDestroy
    fun shutdown() = timer.shutdownNow()

    /** 방에서 모두 준비해 시작되면 경기를 연다 */
    @EventListener
    fun onRoomStarted(event: RoomStartedEvent) {
        val room = rooms.findRoom(event.code) ?: return
        val config = gameConfigs.currentConfig() ?: return log.error("배포된 게임 설정이 없어 경기를 열 수 없습니다: room={}", event.code)
        val byCode = config.weapons.associateBy { it.code }
        // 스탯 통일: 모두 설정의 첫 무기(기본 무기) 스탯으로 판정한다
        val even = config.weapons.first()
        val players = room.players.map { p ->
            val chosen = byCode[p.weaponCode] ?: even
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
            maxRounds = room.settings.bestOf * properties.maxRoundsFactor,
        )
        val match = DuelMatch(event.matchId, event.code, players, rules, clock::millis, ::schedule, output)
        matches[event.matchId] = match
        configVersions[event.matchId] = config.version
        match.start()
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
            try {
                repository.save(result, version)
            } catch (e: Exception) {
                log.error("경기 결과 저장 실패: match={}", result.matchId, e)
            }
            try {
                roomLifecycle.finishMatch(result.roomCode, result.matchId)
            } catch (e: Exception) {
                log.error("방 종료 처리 실패: room={}", result.roomCode, e)
            }
        }
    }

    companion object {
        const val MATCH_QUEUE = "/queue/match"
    }
}
