package com.laserops.single

import com.laserops.config.EnemyStat
import com.laserops.config.GameConfig
import com.laserops.config.WeaponStat
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.node.JsonNodeFactory
import java.time.Instant

class RankingRunValidatorTest {

    /** 기본 무기: 데미지 100, 300 RPM(0.2초에 한 발) / 약한 적 hp 100 → 한 발에 하나 */
    private val config = GameConfig(
        version = 1,
        publishedAt = Instant.parse("2026-12-21T00:00:00Z"),
        weapons = listOf(WeaponStat("BASIC", "기본", damage = 100, rpm = 300, magazineSize = 30, reloadMs = 1500)),
        enemies = listOf(
            EnemyStat("DUMMY", "연습용 적", hp = 100, radiusM = 0.3),
            EnemyStat("TANK", "탱커", hp = 300, radiusM = 0.5),
        ),
        stages = JsonNodeFactory.instance.arrayNode(),
    )

    private val honest = RankingRunSubmission(
        configVersion = 1,
        weaponCode = "BASIC",
        bestWave = 3,
        score = 1200,
        playMs = 90_000,
        shots = 120,
        kills = 60,
        waveDurationsMs = listOf(20_000, 25_000, 30_000),
    )

    private fun reasons(run: RankingRunSubmission, cfg: GameConfig? = config) = RankingRunValidator.suspectReasons(run, cfg)

    @Test
    fun `말이 되는 기록은 의심 사유가 없다`() {
        assertThat(reasons(honest)).isEmpty()
    }

    @Test
    fun `웨이브를 하나도 못 깬 기록도 정상`() {
        assertThat(reasons(honest.copy(bestWave = 0, waveDurationsMs = emptyList(), kills = 3, shots = 10))).isEmpty()
    }

    @Test
    fun `연사 속도로 불가능한 발사 수`() {
        // 90초 동안 300 RPM이면 최대 450 + 1발
        assertThat(reasons(honest.copy(shots = 451))).isEmpty()
        assertThat(reasons(honest.copy(shots = 452))).containsExactly("FIRE_RATE_EXCEEDED")
    }

    @Test
    fun `쏜 것보다 많이 처치`() {
        assertThat(reasons(honest.copy(kills = 121))).containsExactly("KILLS_EXCEED_SHOTS")
    }

    @Test
    fun `처치에 필요한 발 수는 가장 약한 적 기준이다`() {
        val weakGun = config.copy(weapons = listOf(config.weapons[0].copy(damage = 40))) // hp 100 → 3발
        assertThat(reasons(honest.copy(kills = 40), weakGun)).isEmpty() // 40 × 3 = 120발
        assertThat(reasons(honest.copy(kills = 41), weakGun)).containsExactly("KILLS_EXCEED_SHOTS")
    }

    @Test
    fun `3초보다 빨리 깬 웨이브`() {
        assertThat(reasons(honest.copy(waveDurationsMs = listOf(20_000, 2_999, 30_000)))).containsExactly("WAVE_TOO_FAST")
    }

    @Test
    fun `웨이브 시간 합이 전체 플레이 시간보다 김`() {
        assertThat(reasons(honest.copy(playMs = 70_000, shots = 100))).containsExactly("WAVE_TIME_EXCEEDS_PLAY_TIME")
    }

    @Test
    fun `모르는 설정 버전이나 무기`() {
        assertThat(reasons(honest, cfg = null)).containsExactly("UNKNOWN_CONFIG_VERSION")
        assertThat(reasons(honest.copy(weaponCode = "RAILGUN"))).containsExactly("UNKNOWN_WEAPON")
    }

    @Test
    fun `여러 규칙을 어기면 사유가 모두 남는다`() {
        val cheat = honest.copy(shots = 10_000, kills = 20_000, waveDurationsMs = listOf(100, 100, 100))
        assertThat(reasons(cheat)).containsExactlyInAnyOrder("WAVE_TOO_FAST", "FIRE_RATE_EXCEEDED", "KILLS_EXCEED_SHOTS")
    }

    @Test
    fun `웨이브를 깼는데 처치가 웨이브 수보다 적으면 의심`() {
        // 쏘지도 죽이지도 않고 웨이브 7200개를 깼다는 기록
        val forged = honest.copy(
            bestWave = 7200,
            waveDurationsMs = List(7200) { 3_000L },
            playMs = 21_600_000,
            shots = 0,
            kills = 0,
        )
        assertThat(reasons(forged)).contains("KILLS_BELOW_WAVES")
        assertThat(reasons(honest.copy(kills = 3, shots = 10))).doesNotContain("KILLS_BELOW_WAVES")
    }

    @Test
    fun `웨이브 시간 합이 Long을 넘어도 음수로 돌아가지 않는다`() {
        val overflow = honest.copy(waveDurationsMs = listOf(Long.MAX_VALUE, Long.MAX_VALUE, 3_000))
        assertThat(reasons(overflow)).contains("WAVE_TIME_EXCEEDS_PLAY_TIME")
    }
}
