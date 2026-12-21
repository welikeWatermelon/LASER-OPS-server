package com.laserops.match

import com.laserops.config.WeaponStat
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

/** 1:1 판정·진행 규칙 (시계와 타이머를 테스트가 직접 돌린다) */
class DuelMatchTest {

    private val basic = WeaponStat("BASIC", "기본", damage = 40, rpm = 300, magazineSize = 3, reloadMs = 1500)
    private val a = MatchPlayer(UUID.randomUUID(), "에이", "BASIC", basic)
    private val b = MatchPlayer(UUID.randomUUID(), "비", "BASIC", basic)

    private var now = 1_000_000L
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val sent = mutableListOf<Pair<UUID, Any>>()
    private var result: MatchResult? = null

    private fun rules(bestOf: Int = 3) = MatchRules(
        bestOf = bestOf, roundSeconds = 60, wager = "설거지", evenFooting = false, playerHp = 100,
        hitAngleDeg = 8.0, maxDistanceM = 30.0, countdownMs = 3000, roundBreakMs = 3000, clockSkewMs = 300,
        maxShotDelayMs = 500, fireBurst = 3, reconnectGraceMs = 10_000, maxRounds = bestOf * 2,
    )

    private fun match(bestOf: Int = 3) = DuelMatch(
        UUID.randomUUID(), "1234", listOf(a, b), rules(bestOf), { now },
        { delay, task -> timers += (now + delay) to task },
        object : MatchOutput {
            override fun send(userId: UUID, message: Any) {
                sent += userId to message
            }

            override fun finished(result: MatchResult) {
                this@DuelMatchTest.result = result
            }
        },
    )

    /** 시간을 [ms]만큼 돌리고, 그 사이에 걸린 타이머를 순서대로 실행한다 */
    private fun advance(ms: Long) {
        val until = now + ms
        while (true) {
            val next = timers.filter { it.first <= until }.minByOrNull { it.first } ?: break
            timers.remove(next)
            now = next.first
            next.second()
        }
        now = until
    }

    private fun shot(at: Long = now, angle: Double = 2.0, distance: Double = 5.0, person: Boolean = true, weapon: String = "BASIC") =
        Shot(UUID.randomUUID(), at, weapon, angle, distance, person)

    private inline fun <reified T> sentTo(user: MatchPlayer) = sent.filter { it.first == user.userId }.map { it.second }.filterIsInstance<T>()

    @Test
    fun `시작하면 두 사람에게 MATCH_START와 카운트다운 있는 ROUND_START`() {
        match().start()
        val start = sentTo<MatchStartMessage>(a).single()
        assertThat(start.opponent.nickname).isEqualTo("비")
        assertThat(start.weapon.damage).isEqualTo(40)
        val round = sentTo<RoundStartMessage>(b).single()
        assertThat(round.round).isEqualTo(1)
        assertThat(round.startsAt - round.serverTime).isEqualTo(3000)
        assertThat(round.endsAt - round.startsAt).isEqualTo(60_000)
    }

    @Test
    fun `카운트다운 중 발사는 거절, 시작 후 각도 안이면 명중`() {
        val m = match()
        m.start()
        m.fire(a.userId, shot())
        assertThat(sentTo<ShotRejectedMessage>(a).single().reason).isEqualTo(ShotRejection.ROUND_NOT_ACTIVE)

        advance(3000)
        m.fire(a.userId, shot())
        val hitForB = sentTo<HitMessage>(b).single()
        assertThat(hitForB.target).isEqualTo(Side.ME)
        assertThat(hitForB.remainingHp).isEqualTo(60)
        assertThat(sentTo<HitMessage>(a).single().target).isEqualTo(Side.OPPONENT)
    }

    @Test
    fun `각도·거리·사람 인식 중 하나라도 벗어나면 빗나감 (거절은 아님)`() {
        val m = match()
        m.start()
        advance(3000)
        m.fire(a.userId, shot(angle = 8.5))
        advance(300)
        m.fire(a.userId, shot(distance = 31.0))
        advance(300)
        m.fire(a.userId, shot(person = false))
        advance(1500) // 탄창 3발을 다 써서 재장전
        m.fire(a.userId, shot(angle = Double.NaN))
        assertThat(sentTo<HitMessage>(b)).isEmpty()
        assertThat(sentTo<ShotRejectedMessage>(a)).isEmpty()
    }

    @Test
    fun `연사 속도·탄창·중복·무기·시각 검사`() {
        val m = match()
        m.start()
        advance(3000)
        val first = shot(angle = 20.0)
        m.fire(a.userId, first)
        m.fire(a.userId, first) // 같은 shotId
        m.fire(a.userId, shot(at = now + 100, angle = 20.0)) // 300rpm = 200ms 간격
        advance(200)
        m.fire(a.userId, shot(angle = 20.0))
        advance(200)
        m.fire(a.userId, shot(angle = 20.0)) // 탄창 3발째
        advance(200)
        m.fire(a.userId, shot(angle = 20.0)) // 4발째: 재장전 필요
        advance(1500)
        m.fire(a.userId, shot(angle = 20.0)) // 재장전 시간만큼 쉬었으면 다시 쏠 수 있다
        m.fire(a.userId, shot(at = now + 5000, angle = 20.0)) // 서버 지금보다 한참 앞선 시각
        m.fire(a.userId, shot(weapon = "RAILGUN"))
        assertThat(sentTo<ShotRejectedMessage>(a).map { it.reason }).containsExactly(
            ShotRejection.DUPLICATE,
            ShotRejection.TOO_FAST,
            ShotRejection.RELOADING,
            ShotRejection.BAD_TIME,
            ShotRejection.WRONG_WEAPON,
        )
    }

    @Test
    fun `HP 0이면 판이 끝나고, 3판 2선승이면 두 판 이긴 쪽이 우승`() {
        val m = match()
        m.start()
        repeat(2) { roundIndex ->
            advance(3000)
            repeat(3) {
                m.fire(a.userId, shot())
                advance(200)
            }
            val end = sentTo<RoundEndMessage>(b).last()
            assertThat(end.round).isEqualTo(roundIndex + 1)
            assertThat(end.winner).isEqualTo(Side.OPPONENT)
            assertThat(end.reason).isEqualTo(EndReason.KO)
            if (roundIndex == 0) advance(3000) // 쉬는 시간 뒤 2판
        }
        val end = sentTo<MatchEndMessage>(a).single()
        assertThat(end.winner).isEqualTo(Side.ME)
        assertThat(end.score).isEqualTo(Pair2(2, 0))
        assertThat(end.wager).isEqualTo("설거지")
        assertThat(end.stats.me).isEqualTo(StatLine(shots = 6, hits = 6))
        assertThat(result!!.winnerId).isEqualTo(a.userId)
        assertThat(result!!.stats.getValue(b.userId).deaths).isEqualTo(2)
        // 끝난 뒤 발사는 거절
        m.fire(b.userId, shot())
        assertThat(sentTo<ShotRejectedMessage>(b).last().reason).isEqualTo(ShotRejection.ROUND_NOT_ACTIVE)
    }

    @Test
    fun `시간이 다 되면 HP가 많은 쪽이 판을 이기고, 같으면 비김`() {
        val m = match(bestOf = 1)
        m.start()
        advance(3000)
        m.fire(b.userId, shot())
        advance(60_000)
        val end = sentTo<RoundEndMessage>(a).single()
        assertThat(end.winner).isEqualTo(Side.OPPONENT)
        assertThat(end.reason).isEqualTo(EndReason.TIME)
        assertThat(sentTo<MatchEndMessage>(a).single().winner).isEqualTo(Side.OPPONENT)
    }

    @Test
    fun `비긴 판만 계속되면 판 수 상한에서 비김으로 끝난다`() {
        val m = match(bestOf = 1) // 상한 2판
        m.start()
        advance(3000 + 60_000)
        advance(3000 + 3000 + 60_000)
        assertThat(sentTo<RoundEndMessage>(a).map { it.winner }).containsExactly(Side.DRAW, Side.DRAW)
        assertThat(sentTo<MatchEndMessage>(a).single().winner).isEqualTo(Side.DRAW)
        assertThat(result!!.winnerId).isNull()
    }

    @Test
    fun `경기 중에 나가면 진다`() {
        val m = match()
        m.start()
        advance(3000)
        m.forfeit(b.userId)
        val end = sentTo<MatchEndMessage>(a).single()
        assertThat(end.winner).isEqualTo(Side.ME)
        assertThat(end.reason).isEqualTo(EndReason.FORFEIT)
        // 끝난 경기의 타이머가 와도 아무 일 없다
        advance(120_000)
        assertThat(sentTo<RoundEndMessage>(a)).isEmpty()
    }

    @Test
    fun `쏘지 않고 모아 둔 발사를 한꺼번에 보내도 받지 않는다`() {
        val m = match()
        m.start()
        advance(3000 + 10_000) // 10초 동안 안 쏨
        // 지난 10초에 쏜 것처럼 꾸민 발사 60개를 한 번에
        val start = now - 10_000
        repeat(60) { i -> m.fire(a.userId, shot(at = start + i * 180L, angle = 20.0)) }
        m.forfeit(b.userId)
        // 500ms보다 오래된 발사는 BAD_TIME. 남은 것도 받은 시각 기준 3발까지만
        assertThat(result!!.stats.getValue(a.userId).shots).isLessThanOrEqualTo(3)
        // 거절 알림은 초당 10개까지만 보낸다
        assertThat(sentTo<ShotRejectedMessage>(a).size).isEqualTo(10)
    }

    @Test
    fun `판이 시작되자마자 몰아 보낸 발사도 받은 시각 기준으로 묶인다`() {
        val m = match()
        m.start()
        advance(3000)
        // 판 시작 전 시각으로는 못 쏜다
        m.fire(a.userId, shot(at = now - 100, angle = 20.0))
        assertThat(sentTo<ShotRejectedMessage>(a).last().reason).isEqualTo(ShotRejection.BAD_TIME)
        // 앞으로 300ms 안의 시각으로 간격을 맞춰 10발을 한 번에
        repeat(10) { i -> m.fire(a.userId, shot(at = now + i * 30L, angle = 20.0)) }
        val rejected = sentTo<ShotRejectedMessage>(a).size
        assertThat(11 - rejected).isLessThanOrEqualTo(3)
        // 시간이 지나면 연사 속도만큼 다시 쏠 수 있다
        advance(1000)
        m.fire(a.userId, shot(angle = 20.0))
        assertThat(sentTo<ShotRejectedMessage>(a).size).isEqualTo(rejected)
    }

    @Test
    fun `연결이 끊기면 상대에게 알리고, 10초 안에 돌아오면 그대로 이어서 한다`() {
        val m = match()
        m.start()
        advance(3000)
        m.onDisconnect(b.userId)
        assertThat(sentTo<OpponentConnectionMessage>(a).single().type).isEqualTo("OPPONENT_DISCONNECTED")
        advance(9_000)
        m.onReconnect(b.userId)
        assertThat(sentTo<OpponentConnectionMessage>(a).last().type).isEqualTo("OPPONENT_RECONNECTED")
        advance(5_000) // 처음 끊긴 때부터 10초가 지나도 판은 계속된다
        assertThat(sentTo<RoundEndMessage>(a)).isEmpty()

        val lossAt = sentTo<OpponentConnectionMessage>(a).first().lossAt
        assertThat(lossAt).isEqualTo(1_000_000L + 3000 + 10_000)
        val state = m.snapshot(b.userId)!!
        assertThat(state.me.nickname).isEqualTo("비")
        assertThat(state.weapon.damage).isEqualTo(40)
        assertThat(state.phase).isEqualTo(MatchPhase.LIVE)
        assertThat(state.round).isEqualTo(1)
        assertThat(state.opponentConnected).isTrue()
    }

    @Test
    fun `10초 안에 안 돌아오면 그 판은 지고, 계속 안 오면 다음 판도 진다`() {
        val m = match()
        m.start()
        advance(3000)
        m.onDisconnect(b.userId)
        advance(10_000)
        val first = sentTo<RoundEndMessage>(a).single()
        assertThat(first.winner).isEqualTo(Side.ME)
        assertThat(first.reason).isEqualTo(EndReason.DISCONNECT)
        assertThat(m.snapshot(a.userId)!!.opponentConnected).isFalse()

        advance(3000 + 3000 + 10_000) // 쉬는 시간, 카운트다운, 다시 10초
        val end = sentTo<MatchEndMessage>(a).single()
        assertThat(end.winner).isEqualTo(Side.ME)
        assertThat(end.reason).isEqualTo(EndReason.DISCONNECT)
    }

    @Test
    fun `둘 다 끊기면 경기는 비김으로 끝나고, 끊겼다 붙었다 다시 끊기면 새로 10초를 기다린다`() {
        val m = match()
        m.start()
        advance(3000)
        m.onDisconnect(a.userId)
        advance(8_000)
        m.onReconnect(a.userId)
        m.onDisconnect(a.userId) // 다시 끊김: 옛 타이머는 무시
        advance(3_000)
        assertThat(sentTo<RoundEndMessage>(b)).isEmpty()
        m.onDisconnect(b.userId)
        advance(7_000)
        // 둘 다 안 돌아오면 경기를 비김으로 바로 끝낸다
        assertThat(sentTo<RoundEndMessage>(b)).isEmpty()
        val end = sentTo<MatchEndMessage>(b).single()
        assertThat(end.winner).isEqualTo(Side.DRAW)
        assertThat(end.reason).isEqualTo(EndReason.DISCONNECT)
    }

    @Test
    fun `쉬는 시간에 끊기면 다음 판이 시작될 때 기다리기 시작하고 다시 알린다`() {
        val m = match()
        m.start()
        advance(3000)
        repeat(3) {
            m.fire(a.userId, shot())
            advance(200)
        }
        // 1판 끝, 쉬는 시간
        assertThat(m.snapshot(b.userId)!!.phase).isEqualTo(MatchPhase.BREAK)
        assertThat(m.snapshot(b.userId)!!.nextRoundAt).isNotNull()
        m.onDisconnect(b.userId)
        assertThat(sentTo<OpponentConnectionMessage>(a).last().lossAt).isNull()
        advance(3000) // 2판 시작
        val round2 = sentTo<RoundStartMessage>(a).last()
        assertThat(round2.round).isEqualTo(2)
        assertThat(sentTo<OpponentConnectionMessage>(a).last().lossAt).isEqualTo(round2.serverTime + 10_000)
        assertThat(m.snapshot(a.userId)!!.opponentLossAt).isEqualTo(round2.serverTime + 10_000)
    }
}
