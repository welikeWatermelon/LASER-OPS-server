package com.laserops.single

import com.laserops.config.EnemyStat
import com.laserops.config.GameConfig
import com.laserops.config.WeaponStat
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.node.JsonNodeFactory
import java.time.Instant

class RankingRunValidatorTest {

    /** 기본 무기: 데미지 100, 300 RPM(0.2초에 한 발) / 드론 hp 100(1발, 100점), 탱커 hp 300(3발, 300점) */
    private val config = GameConfig(
        version = 4,
        publishedAt = Instant.parse("2026-12-21T00:00:00Z"),
        weapons = listOf(WeaponStat("P17", "P17 권총", damage = 100, rpm = 300, magazineSize = 17, reloadMs = 1500)),
        enemies = listOf(
            EnemyStat("DUMMY", "연습용 적", hp = 100, radiusM = 0.3),
            EnemyStat("TANK", "탱커", hp = 300, radiusM = 0.5, points = 300),
            EnemyStat("BOSS", "보스", hp = 300, radiusM = 0.8, points = 3000, role = "BOSS", rankingWeight = 0),
        ),
        stages = JsonNodeFactory.instance.arrayNode(),
    )

    /** 5초 간격으로 드론 10마리 (콤보 없음) = 1000점 */
    private val honestKills = (1..10).map { KillEvent(it * 5_000, "DUMMY") }
    private val honest = RankingRunSubmission(
        configVersion = 4,
        weaponCode = "P17",
        score = 1000,
        shots = 40,
        hits = 12,
        kills = honestKills,
    )

    private fun reasons(run: RankingRunSubmission, cfg: GameConfig? = config) = RankingRunValidator.suspectReasons(run, cfg)

    @Test
    fun `말이 되는 기록은 의심 사유가 없다`() {
        assertThat(reasons(honest)).isEmpty()
    }

    @Test
    fun `하나도 못 잡은 기록도 정상`() {
        assertThat(reasons(honest.copy(score = 0, shots = 30, hits = 0, kills = emptyList()))).isEmpty()
    }

    @Test
    fun `콤보 점수 - 3초 안에 이어 잡으면 10퍼센트씩, 최대 2배`() {
        val chain = (0 until 15).map { KillEvent(1_000 + it * 1_000, "DUMMY") }
        // 콤보 1~11: 100,110,...,200 / 12~15: 200씩
        val expected = (0..10).sumOf { 100 + 10 * it } + 4 * 200
        assertThat(TimeAttack.score(chain, config.enemies)).isEqualTo(expected.toLong())
        // 3초 넘게 쉬면 다시 1부터. 정확히 3초는 이어진다
        val broken = listOf(KillEvent(0, "DUMMY"), KillEvent(3_000, "DUMMY"), KillEvent(6_001, "TANK"))
        assertThat(TimeAttack.score(broken, config.enemies)).isEqualTo(100L + 110 + 300)
    }

    @Test
    fun `점수가 처치 목록과 다르면 의심`() {
        assertThat(reasons(honest.copy(score = 99_999))).containsExactly("SCORE_MISMATCH")
    }

    @Test
    fun `60초 동안 연사 속도로 쏠 수 있는 수를 넘음`() {
        // 300 RPM × 60초 = 300발 + 1
        assertThat(reasons(honest.copy(shots = 301))).isEmpty()
        assertThat(reasons(honest.copy(shots = 302))).contains("FIRE_RATE_EXCEEDED")
    }

    @Test
    fun `명중이 발사보다 많음`() {
        assertThat(reasons(honest.copy(hits = 41))).contains("HITS_EXCEED_SHOTS")
    }

    @Test
    fun `처치에 필요한 명중 수보다 명중이 적음`() {
        val tanks = listOf(KillEvent(10_000, "TANK"), KillEvent(20_000, "TANK"))
        val run = honest.copy(kills = tanks, score = 600, hits = 5)
        assertThat(reasons(run)).containsExactly("KILLS_EXCEED_HITS")
        assertThat(reasons(run.copy(hits = 6))).isEmpty()
    }

    @Test
    fun `그 시각까지 쏠 수 없는 속도로 잡음`() {
        // 탱커는 3발. 200ms까지는 최대 2발이라 200ms에 탱커를 쓰러뜨릴 수 없다 (처치 간격은 지켜도)
        val fast = listOf(KillEvent(200, "TANK"), KillEvent(400, "TANK"))
        val run = honest.copy(kills = fast, score = TimeAttack.score(fast, config.enemies)!!.toInt(), hits = 6)
        assertThat(reasons(run)).containsExactly("KILL_PACE_EXCEEDED")
        // 400ms에 3발째, 1000ms에 6발째면 가능
        val ok = listOf(KillEvent(400, "TANK"), KillEvent(1_000, "TANK"))
        assertThat(reasons(run.copy(kills = ok, score = TimeAttack.score(ok, config.enemies)!!.toInt()))).isEmpty()
    }

    @Test
    fun `처치 사이가 발사 간격보다 짧음`() {
        // 300 RPM이면 200ms마다 한 발. 반올림 여유 1ms
        val ok = listOf(KillEvent(10_000, "DUMMY"), KillEvent(10_199, "DUMMY"))
        val tooClose = listOf(KillEvent(10_000, "DUMMY"), KillEvent(10_198, "DUMMY"))
        assertThat(reasons(honest.copy(kills = ok, score = 210, hits = 2))).isEmpty()
        assertThat(reasons(honest.copy(kills = tooClose, score = 210, hits = 2))).containsExactly("KILL_INTERVAL_TOO_SHORT")
    }

    @Test
    fun `모르는 설정·무기·적`() {
        assertThat(reasons(honest, cfg = null)).containsExactly("UNKNOWN_CONFIG_VERSION")
        assertThat(reasons(honest.copy(weaponCode = "LASER"))).containsExactly("UNKNOWN_WEAPON")
        assertThat(reasons(honest.copy(kills = listOf(KillEvent(1_000, "GHOST")), score = 100))).containsExactly("UNKNOWN_ENEMY")
    }

    @Test
    fun `점수가 없는 옛 설정은 적마다 100점`() {
        assertThat(EnemyStat("X", "x", hp = 1, radiusM = 0.1).points).isEqualTo(EnemyStat.DEFAULT_POINTS)
    }

    @Test
    fun `시즌 전 설정 버전으로 한 기록은 의심`() {
        assertThat(reasons(honest.copy(configVersion = 2), config.copy(version = 2))).containsExactly("OLD_SEASON_CONFIG")
        // 시즌 2(v4, P17 17발)부터: 탄창이 30발이던 v3 기록은 이제 시즌 전
        assertThat(reasons(honest.copy(configVersion = 3), config.copy(version = 3))).containsExactly("OLD_SEASON_CONFIG")
    }

    @Test
    fun `랭킹에 나오지 않는 적(보스)을 잡았다는 기록은 의심`() {
        val kills = listOf(KillEvent(10_000, "BOSS"))
        assertThat(reasons(honest.copy(kills = kills, score = 3000, hits = 3))).containsExactly("ENEMY_NOT_IN_RANKING")
    }
}
