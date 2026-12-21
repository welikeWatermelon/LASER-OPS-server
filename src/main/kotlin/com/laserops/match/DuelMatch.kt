package com.laserops.match

import com.laserops.config.WeaponStat
import java.util.UUID

/** 경기에 나온 사람. [weapon]은 실제 판정에 쓰는 스탯 (스탯 통일이면 통일된 무기) */
data class MatchPlayer(val userId: UUID, val nickname: String, val chosenWeaponCode: String, val weapon: WeaponStat)

data class MatchRules(
    val bestOf: Int,
    val roundSeconds: Int,
    val wager: String,
    val evenFooting: Boolean,
    val playerHp: Int,
    val hitAngleDeg: Double,
    val maxDistanceM: Double,
    val countdownMs: Long,
    val roundBreakMs: Long,
    val clockSkewMs: Long,
    val maxShotDelayMs: Long,
    val fireBurst: Int,
    /** 연결이 끊겨도 이 시간 안에 다시 붙으면 그대로 이어서 한다 */
    val reconnectGraceMs: Long,
    val maxRounds: Int,
) {
    val winsNeeded: Int get() = bestOf / 2 + 1
}

/** 앱이 보낸 발사 (game-events.md ShotInput) */
data class Shot(
    val shotId: UUID,
    val firedAt: Long,
    val weaponCode: String,
    val angleDeg: Double,
    val distanceM: Double,
    val personDetected: Boolean,
)

/** 발사를 받지 않은 이유. 빗나간 건 거절이 아니다 */
enum class ShotRejection { ROUND_NOT_ACTIVE, NOT_A_PLAYER, DUPLICATE, WRONG_WEAPON, TOO_FAST, RELOADING, BAD_TIME }

enum class EndReason { KO, TIME, FORFEIT, DISCONNECT }

data class PlayerStats(var shots: Int = 0, var hits: Int = 0, var kills: Int = 0, var deaths: Int = 0, var roundsWon: Int = 0)

data class MatchResult(
    val matchId: UUID,
    val roomCode: String,
    val players: List<MatchPlayer>,
    val rules: MatchRules,
    /** 비기면 null */
    val winnerId: UUID?,
    val endReason: EndReason,
    val stats: Map<UUID, PlayerStats>,
    val startedAt: Long,
    val endedAt: Long,
)

/** 경기에서 나가는 메시지와 끝 처리. 보낼 곳은 사람 한 명씩이다 */
interface MatchOutput {
    fun send(userId: UUID, message: Any)

    fun finished(result: MatchResult)
}

/** 나중에 할 일을 맡기는 곳 (테스트에서는 직접 시간을 돌린다) */
fun interface MatchScheduler {
    fun schedule(delayMs: Long, task: () -> Unit)
}

/**
 * 1:1 경기 한 판의 진행과 판정. **명중·HP·점수는 여기서만 확정한다** (CLAUDE.md 원칙 1).
 * 모든 공개 메서드는 경기 하나에 대해 한 번에 하나씩만 돈다 (synchronized).
 * 메시지 모양은 docs/contracts/realtime.md "경기 진행".
 */
class DuelMatch(
    val id: UUID,
    val roomCode: String,
    val players: List<MatchPlayer>,
    val rules: MatchRules,
    private val now: () -> Long,
    private val scheduler: MatchScheduler,
    private val output: MatchOutput,
) {
    init {
        require(players.size == 2) { "1:1 경기는 두 명입니다" }
    }

    private class Gun(var lastFiredAt: Long? = null, var shotsInMagazine: Int = 0)

    /** 서버가 받은 시각 기준 토큰 통. [ratePerMs]로 다시 차고 [capacity]까지 쌓인다 */
    private class Bucket(val capacity: Double, val ratePerMs: Double, var tokens: Double, var updatedAt: Long) {
        fun take(t: Long): Boolean {
            tokens = minOf(capacity, tokens + (t - updatedAt).coerceAtLeast(0) * ratePerMs)
            updatedAt = t
            if (tokens < 1.0) return false
            tokens -= 1.0
            return true
        }
    }

    private val startedAt = now()
    private val stats = players.associate { it.userId to PlayerStats() }
    private val hp = players.associate { it.userId to rules.playerHp }.toMutableMap()
    private val guns = players.associate { it.userId to Gun() }
    /** 받은 발사만 기억한다 (거절한 발사까지 기억하면 마구 보낼 때 메모리가 는다) */
    private val seenShots = HashSet<UUID>()
    private val fireBuckets = players.associate {
        it.userId to Bucket(rules.fireBurst.toDouble(), it.weapon.rpm / 60_000.0, rules.fireBurst.toDouble(), startedAt)
    }

    /** 거절 알림도 마구 보내지 않는다 (사람마다 초당 10개까지. 경기 밖 사람 포함) */
    private val rejectionBuckets = HashMap<UUID, Bucket>()

    /** 지금 연결이 끊긴 사람. 끊길 때마다 세대 번호를 올려, 다시 붙었다 또 끊긴 경우 옛 타이머를 무시한다 */
    private val disconnected = HashSet<UUID>()
    private val disconnectGeneration = players.associate { it.userId to 0 }.toMutableMap()

    var round = 0
        private set
    private var roundStartsAt = 0L
    private var roundEndsAt = 0L
    private var roundActive = false
    /** 쉬는 시간이면 다음 판이 시작되는 시각 (카운트다운 시작) */
    private var nextRoundAt: Long? = null
    /** 끊긴 사람이 이 시각까지 안 돌아오면 이번 판을 진다 */
    private val lossAt = HashMap<UUID, Long>()
    var finished = false
        private set

    @Synchronized
    fun start() {
        players.forEach { me ->
            val opponent = opponentOf(me.userId)
            output.send(
                me.userId,
                MatchStartMessage(
                    matchId = id,
                    code = roomCode,
                    bestOf = rules.bestOf,
                    roundSeconds = rules.roundSeconds,
                    playerHp = rules.playerHp,
                    wager = rules.wager,
                    evenFooting = rules.evenFooting,
                    me = SideInfo(me.nickname, me.chosenWeaponCode),
                    opponent = SideInfo(opponent.nickname, opponent.chosenWeaponCode),
                    weapon = WeaponInfo(me.weapon),
                ),
            )
        }
        startRound()
    }

    private fun startRound() {
        round += 1
        nextRoundAt = null
        players.forEach { hp[it.userId] = rules.playerHp }
        guns.values.forEach { it.lastFiredAt = null; it.shotsInMagazine = 0 }
        fireBuckets.values.forEach { it.tokens = it.capacity }
        val t = now()
        roundStartsAt = t + rules.countdownMs
        roundEndsAt = roundStartsAt + rules.roundSeconds * 1000L
        roundActive = true
        val thisRound = round
        players.forEach { me ->
            output.send(
                me.userId,
                RoundStartMessage(
                    matchId = id,
                    round = thisRound,
                    serverTime = t,
                    startsAt = roundStartsAt,
                    endsAt = roundEndsAt,
                    hp = Pair2(rules.playerHp, rules.playerHp),
                    score = scoreFor(me.userId),
                ),
            )
        }
        scheduler.schedule(roundEndsAt - t) { onRoundTimeout(thisRound) }
        // 끊긴 채로 새 판이 시작되면, 그 판도 기다린 뒤 패배 처리한다
        disconnected.forEach { scheduleDisconnectLoss(it) }
    }

    /** 연결이 모두 끊겼다. 상대에게 알리고, 정해진 시간 안에 안 돌아오면 이번 판을 진다 */
    @Synchronized
    fun onDisconnect(userId: UUID) {
        if (finished || players.none { it.userId == userId } || !disconnected.add(userId)) return
        disconnectGeneration[userId] = disconnectGeneration.getValue(userId) + 1
        if (roundActive) {
            scheduleDisconnectLoss(userId)
        } else {
            // 쉬는 시간: 다음 판이 시작되면 그때부터 기다린다 (그때 다시 알린다)
            notifyDisconnected(userId)
        }
    }

    private fun notifyDisconnected(userId: UUID) {
        output.send(
            opponentOf(userId).userId,
            OpponentConnectionMessage(type = "OPPONENT_DISCONNECTED", matchId = id, graceMs = rules.reconnectGraceMs, lossAt = lossAt[userId]),
        )
    }

    /** 다시 연결됐다 (지금 상태는 [snapshot]으로 받는다) */
    @Synchronized
    fun onReconnect(userId: UUID) {
        if (finished || !disconnected.remove(userId)) return
        disconnectGeneration[userId] = disconnectGeneration.getValue(userId) + 1
        lossAt.remove(userId)
        output.send(opponentOf(userId).userId, OpponentConnectionMessage(type = "OPPONENT_RECONNECTED", matchId = id, graceMs = null, lossAt = null))
    }

    private fun scheduleDisconnectLoss(userId: UUID) {
        val generation = disconnectGeneration.getValue(userId)
        val atRound = round
        lossAt[userId] = now() + rules.reconnectGraceMs
        notifyDisconnected(userId)
        scheduler.schedule(rules.reconnectGraceMs) { onDisconnectTimeout(userId, generation, atRound) }
    }

    @Synchronized
    fun onDisconnectTimeout(userId: UUID, generation: Int, atRound: Int) {
        if (finished || !roundActive || round != atRound || userId !in disconnected) return
        if (disconnectGeneration.getValue(userId) != generation) return
        val opponent = opponentOf(userId).userId
        if (opponent in disconnected) {
            // 둘 다 돌아오지 않았다: 남은 판을 비김으로 돌리지 않고 경기를 비김으로 끝낸다
            roundActive = false
            finish(winnerId = null, reason = EndReason.DISCONNECT)
            return
        }
        lossAt.remove(userId)
        endRound(winnerId = opponent, reason = EndReason.DISCONNECT)
    }

    /** [userId]가 보는 지금 경기 상태 (다시 연결한 앱이 화면을 맞출 때) */
    @Synchronized
    fun snapshot(userId: UUID): MatchStateMessage? {
        if (players.none { it.userId == userId }) return null
        val t = now()
        val phase = when {
            finished -> MatchPhase.FINISHED
            roundActive && t < roundStartsAt -> MatchPhase.COUNTDOWN
            roundActive -> MatchPhase.LIVE
            else -> MatchPhase.BREAK
        }
        val me = players.first { it.userId == userId }
        val opponent = opponentOf(userId)
        return MatchStateMessage(
            matchId = id,
            code = roomCode,
            phase = phase,
            bestOf = rules.bestOf,
            roundSeconds = rules.roundSeconds,
            playerHp = rules.playerHp,
            wager = rules.wager,
            evenFooting = rules.evenFooting,
            me = SideInfo(me.nickname, me.chosenWeaponCode),
            opponent = SideInfo(opponent.nickname, opponent.chosenWeaponCode),
            weapon = WeaponInfo(me.weapon),
            round = round,
            serverTime = t,
            startsAt = roundStartsAt,
            endsAt = roundEndsAt,
            nextRoundAt = nextRoundAt,
            hp = Pair2(hp.getValue(userId), hp.getValue(opponent.userId)),
            score = scoreFor(userId),
            opponentConnected = opponent.userId !in disconnected,
            opponentLossAt = lossAt[opponent.userId],
        )
    }

    /** 발사 판정. 받지 않으면 쏜 사람에게만 SHOT_REJECTED, 명중이면 둘 모두에게 HIT */
    @Synchronized
    fun fire(shooterId: UUID, shot: Shot) {
        val shooter = players.firstOrNull { it.userId == shooterId } ?: return reject(shooterId, shot, ShotRejection.NOT_A_PLAYER)
        val t = now()
        if (finished || !roundActive || t < roundStartsAt || t > roundEndsAt) return reject(shooterId, shot, ShotRejection.ROUND_NOT_ACTIVE)
        if (shot.shotId in seenShots) return reject(shooterId, shot, ShotRejection.DUPLICATE)
        if (shot.weaponCode != shooter.chosenWeaponCode) return reject(shooterId, shot, ShotRejection.WRONG_WEAPON)
        // 발사 시각(앱이 서버 시계로 바꾼 값): 이번 판이 시작된 뒤이고, 방금 쏜 것이어야 한다
        if (shot.firedAt < roundStartsAt || shot.firedAt < t - rules.maxShotDelayMs || shot.firedAt > t + rules.clockSkewMs) {
            return reject(shooterId, shot, ShotRejection.BAD_TIME)
        }

        val gun = guns.getValue(shooterId)
        val weapon = shooter.weapon
        val last = gun.lastFiredAt
        if (last != null) {
            val gap = shot.firedAt - last
            if (gap < 0) return reject(shooterId, shot, ShotRejection.BAD_TIME)
            // 재장전 시간만큼 쉬었으면 탄창이 다시 찬 것으로 본다 (앱이 다 쓰기 전에 재장전해도 맞는다)
            if (gap >= weapon.reloadMs * TOLERANCE) gun.shotsInMagazine = 0
            if (gun.shotsInMagazine >= weapon.magazineSize) return reject(shooterId, shot, ShotRejection.RELOADING)
            if (gap < (60_000.0 / weapon.rpm) * TOLERANCE) return reject(shooterId, shot, ShotRejection.TOO_FAST)
        }
        // 발사 시각만 보면 간격을 꾸며 한꺼번에 보낼 수 있으므로, 서버가 받은 시각으로도 연사 속도를 묶는다
        if (!fireBuckets.getValue(shooterId).take(t)) return reject(shooterId, shot, ShotRejection.TOO_FAST)
        seenShots += shot.shotId
        gun.lastFiredAt = shot.firedAt
        gun.shotsInMagazine += 1
        stats.getValue(shooterId).shots += 1

        if (!isHit(shot)) return

        val target = opponentOf(shooterId)
        val remaining = (hp.getValue(target.userId) - weapon.damage).coerceAtLeast(0)
        hp[target.userId] = remaining
        stats.getValue(shooterId).hits += 1
        players.forEach { me ->
            output.send(
                me.userId,
                HitMessage(
                    matchId = id,
                    round = round,
                    shotId = shot.shotId,
                    target = if (me.userId == target.userId) Side.ME else Side.OPPONENT,
                    damage = weapon.damage,
                    remainingHp = remaining,
                ),
            )
        }
        if (remaining == 0) {
            stats.getValue(shooterId).kills += 1
            stats.getValue(target.userId).deaths += 1
            endRound(winnerId = shooterId, reason = EndReason.KO)
        }
    }

    /** 경기 중에 방을 나가면 그 사람이 진다 */
    @Synchronized
    fun forfeit(leaverId: UUID) {
        disconnected.remove(leaverId)
        if (finished || players.none { it.userId == leaverId }) return
        val winner = opponentOf(leaverId).userId
        roundActive = false
        finish(winnerId = winner, reason = EndReason.FORFEIT)
    }

    @Synchronized
    fun onRoundTimeout(timedOutRound: Int) {
        if (finished || !roundActive || timedOutRound != round) return
        val (a, b) = players
        val winner = when {
            hp.getValue(a.userId) > hp.getValue(b.userId) -> a.userId
            hp.getValue(b.userId) > hp.getValue(a.userId) -> b.userId
            else -> null
        }
        endRound(winnerId = winner, reason = EndReason.TIME)
    }

    private fun endRound(winnerId: UUID?, reason: EndReason) {
        roundActive = false
        winnerId?.let { stats.getValue(it).roundsWon += 1 }
        val endedRound = round
        players.forEach { me ->
            output.send(
                me.userId,
                RoundEndMessage(
                    matchId = id,
                    round = endedRound,
                    winner = sideOf(me.userId, winnerId),
                    reason = reason,
                    score = scoreFor(me.userId),
                ),
            )
        }
        val champion = players.firstOrNull { stats.getValue(it.userId).roundsWon >= rules.winsNeeded }
        when {
            champion != null -> finish(champion.userId, reason)
            round >= rules.maxRounds -> finish(leaderOrNull(), reason)
            else -> {
                nextRoundAt = now() + rules.roundBreakMs
                scheduler.schedule(rules.roundBreakMs) { nextRound(endedRound) }
            }
        }
    }

    @Synchronized
    fun nextRound(after: Int) {
        if (finished || round != after) return
        startRound()
    }

    private fun finish(winnerId: UUID?, reason: EndReason) {
        if (finished) return
        finished = true
        players.forEach { me ->
            val opponent = opponentOf(me.userId)
            output.send(
                me.userId,
                MatchEndMessage(
                    matchId = id,
                    winner = sideOf(me.userId, winnerId),
                    reason = reason,
                    score = scoreFor(me.userId),
                    wager = rules.wager,
                    stats = StatsPair(
                        me = stats.getValue(me.userId).let { StatLine(it.shots, it.hits) },
                        opponent = stats.getValue(opponent.userId).let { StatLine(it.shots, it.hits) },
                    ),
                ),
            )
        }
        // 저장·방 정리는 [MatchOutput]이 이 잠금 밖에서 한다
        output.finished(
            MatchResult(id, roomCode, players, rules, winnerId, reason, stats.mapValues { it.value.copy() }, startedAt, now()),
        )
    }

    private fun isHit(shot: Shot) =
        shot.personDetected &&
            shot.angleDeg.isFinite() && shot.angleDeg >= 0 && shot.angleDeg <= rules.hitAngleDeg &&
            shot.distanceM.isFinite() && shot.distanceM > 0 && shot.distanceM <= rules.maxDistanceM

    private fun leaderOrNull(): UUID? {
        val (a, b) = players
        val wa = stats.getValue(a.userId).roundsWon
        val wb = stats.getValue(b.userId).roundsWon
        return when {
            wa > wb -> a.userId
            wb > wa -> b.userId
            else -> null
        }
    }

    private fun opponentOf(userId: UUID) = players.first { it.userId != userId }

    private fun scoreFor(userId: UUID) =
        Pair2(stats.getValue(userId).roundsWon, stats.getValue(opponentOf(userId).userId).roundsWon)

    private fun sideOf(viewer: UUID, winnerId: UUID?) = when (winnerId) {
        null -> Side.DRAW
        viewer -> Side.ME
        else -> Side.OPPONENT
    }

    private fun reject(shooterId: UUID, shot: Shot, reason: ShotRejection) {
        val t = now()
        if (!rejectionBuckets.getOrPut(shooterId) { Bucket(10.0, 10 / 1000.0, 10.0, t) }.take(t)) return
        output.send(shooterId, ShotRejectedMessage(matchId = id, shotId = shot.shotId, reason = reason))
    }

    private companion object {
        /** 앱 시계·네트워크 흔들림을 10% 봐준다 */
        const val TOLERANCE = 0.9
    }
}
