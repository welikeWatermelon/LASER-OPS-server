package com.laserops.single

import com.laserops.config.EnemyStat
import com.laserops.config.GameConfig
import com.laserops.config.StageDef
import com.laserops.config.StageEnemy
import com.laserops.config.StageWave
import com.laserops.config.StoryStages
import com.laserops.config.WeaponStat
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.node.JsonNodeFactory
import java.time.Instant

class StoryResultValidatorTest {
    private val config = GameConfig(
        version = 2,
        publishedAt = Instant.parse("2026-12-22T00:00:00Z"),
        weapons = listOf(WeaponStat("BASIC", "기본", damage = 50, rpm = 300, magazineSize = 30, reloadMs = 1500)),
        enemies = listOf(EnemyStat("DUMMY", "적", hp = 100, radiusM = 0.3), EnemyStat("TANK", "탱커", hp = 300, radiusM = 0.5)),
        stages = JsonNodeFactory.instance.arrayNode(),
    )
    // 웨이브 2개: 1웨이브 DUMMY 2 (맞힘 4), 2웨이브 TANK 1 (맞힘 6) → 클리어에 최소 10번 맞혀야 한다
    private val stage = StageDef(
        code = "1-2",
        chapter = 1,
        order = 2,
        name = "b",
        waves = listOf(StageWave(listOf(StageEnemy("DUMMY", 2))), StageWave(listOf(StageEnemy("TANK", 1)))),
        stars = StoryStages.DEFAULT_STARS,
    )


    private val clear = StoryResultSubmission(
        configVersion = 2, stageCode = "1-2", weaponCode = "BASIC", cleared = true, playMs = 40_000,
        shots = 12, hits = 10, kills = 3, hpLeft = 60, maxHp = 100, waveDurationsMs = listOf(15_000, 20_000),
    )

    @Test
    fun `말이 되는 클리어는 통과, 별 3개`() {
        assertThat(StoryResultValidator.suspectReasons(clear, config, stage)).isEmpty()
        assertThat(StoryResultValidator.stars(clear, stage)).isEqualTo(3)
    }

    @Test
    fun `별 - HP가 반 아래면 하나 빠지고, 명중률이 70% 아래면 하나 빠지고, 실패면 0`() {
        assertThat(StoryResultValidator.stars(clear.copy(hpLeft = 49), stage)).isEqualTo(2)
        assertThat(StoryResultValidator.stars(clear.copy(shots = 15), stage)).isEqualTo(2)
        assertThat(StoryResultValidator.stars(clear.copy(hpLeft = 10, shots = 30), stage)).isEqualTo(1)
        assertThat(StoryResultValidator.stars(clear.copy(cleared = false), stage)).isEqualTo(0)
    }

    @Test
    fun `실패 결과는 깬 웨이브가 전체보다 적어야 한다`() {
        val fail = clear.copy(cleared = false, kills = 2, hits = 4, hpLeft = 0, waveDurationsMs = listOf(15_000))
        assertThat(StoryResultValidator.suspectReasons(fail, config, stage)).isEmpty()
        assertThat(StoryResultValidator.suspectReasons(fail.copy(waveDurationsMs = listOf(15_000, 20_000)), config, stage))
            .contains("WAVE_COUNT_MISMATCH")
    }

    @Test
    fun `말이 안 되는 결과는 사유를 남긴다`() {
        fun reasons(edit: StoryResultSubmission) = StoryResultValidator.suspectReasons(edit, config, stage)
        assertThat(reasons(clear.copy(waveDurationsMs = listOf(1_000, 20_000)))).contains("WAVE_TOO_FAST")
        assertThat(reasons(clear.copy(playMs = 30_000))).contains("WAVE_TIME_EXCEEDS_PLAY_TIME")
        assertThat(reasons(clear.copy(waveDurationsMs = listOf(15_000)))).contains("WAVE_COUNT_MISMATCH")
        assertThat(reasons(clear.copy(kills = 2))).contains("CLEARED_WITHOUT_ALL_KILLS")
        assertThat(reasons(clear.copy(cleared = false, kills = 4, waveDurationsMs = listOf(15_000)))).contains("KILLS_EXCEED_ENEMIES")
        assertThat(reasons(clear.copy(hits = 9))).contains("KILLS_EXCEED_HITS")
        assertThat(reasons(clear.copy(hits = 13))).contains("HITS_EXCEED_SHOTS")
        assertThat(reasons(clear.copy(shots = 500, hits = 400))).contains("FIRE_RATE_EXCEEDED")
        assertThat(reasons(clear.copy(hpLeft = 0))).contains("CLEARED_WITHOUT_HP")
        assertThat(reasons(clear.copy(hpLeft = 1, maxHp = 1))).contains("MAX_HP_MISMATCH")
        assertThat(reasons(clear.copy(weaponCode = "RAILGUN"))).contains("UNKNOWN_WEAPON")
        assertThat(StoryResultValidator.suspectReasons(clear, null, null)).contains("UNKNOWN_CONFIG_VERSION")
        assertThat(StoryResultValidator.suspectReasons(clear, config, null)).contains("UNKNOWN_STAGE")
    }
}
