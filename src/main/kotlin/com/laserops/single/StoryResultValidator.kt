package com.laserops.single

import com.laserops.config.GameConfig
import com.laserops.config.StageDef
import kotlin.math.ceil

/** 앱이 낸 스테이지 결과 (계약: docs/contracts/story.md) */
data class StoryResultSubmission(
    val configVersion: Int,
    val stageCode: String,
    val weaponCode: String,
    val cleared: Boolean,
    val playMs: Long,
    val shots: Int,
    val hits: Int,
    val kills: Int,
    val hpLeft: Int,
    val maxHp: Int,
    val waveDurationsMs: List<Long>,
)

/**
 * 스테이지 결과가 말이 되는지 보고 별을 매긴다 (SGL-02). 앱이 판정한 결과라 그대로 믿지 않는다.
 * 별은 앱이 보낸 값이 아니라 서버가 계산한다. 순수 함수라 DB 없이 테스트한다.
 */
object StoryResultValidator {

    /** 웨이브 하나를 이보다 빨리 깰 수는 없다고 본다 (랭킹과 같은 기준) */
    const val MIN_WAVE_MS = RankingRunValidator.MIN_WAVE_MS

    /** @param stage 그 설정에서 찾은 스테이지. 없으면 null */
    fun suspectReasons(result: StoryResultSubmission, config: GameConfig?, stage: StageDef?): List<String> = buildList {
        if (result.waveDurationsMs.any { it < MIN_WAVE_MS }) add("WAVE_TOO_FAST")
        if (result.waveDurationsMs.fold(0L) { acc, v -> runCatching { Math.addExact(acc, v) }.getOrDefault(Long.MAX_VALUE) } > result.playMs) {
            add("WAVE_TIME_EXCEEDS_PLAY_TIME")
        }
        if (result.hits > result.shots) add("HITS_EXCEED_SHOTS")
        if (result.hpLeft > result.maxHp) add("HP_EXCEEDS_MAX")
        if (result.cleared && result.hpLeft == 0) add("CLEARED_WITHOUT_HP")

        if (config == null) {
            add("UNKNOWN_CONFIG_VERSION")
            return@buildList
        }
        if (stage == null) {
            add("UNKNOWN_STAGE")
            return@buildList
        }
        val weapon = config.weapons.find { it.code == result.weaponCode }
        if (weapon == null) {
            add("UNKNOWN_WEAPON")
            return@buildList
        }

        // 깬 웨이브 수: 클리어면 전부, 아니면 그보다 적게
        if (result.cleared && result.waveDurationsMs.size != stage.waves.size) add("WAVE_COUNT_MISMATCH")
        if (!result.cleared && result.waveDurationsMs.size >= stage.waves.size) add("WAVE_COUNT_MISMATCH")
        if (result.kills > stage.enemyCount) add("KILLS_EXCEED_ENEMIES")
        if (result.cleared && result.kills != stage.enemyCount) add("CLEARED_WITHOUT_ALL_KILLS")

        val maxShots = result.playMs * weapon.rpm / 60_000 + 1
        if (result.shots > maxShots) add("FIRE_RATE_EXCEEDED")

        // 처치마다 그 적 hp를 깎을 만큼은 맞혀야 한다. 어떤 적을 잡았는지 모르면 가장 약한 적으로 본다
        val hpByCode = config.enemies.associate { it.code to it.hp }
        val hitsFor = { hp: Int -> ceil(hp.toDouble() / weapon.damage).toLong().coerceAtLeast(1) }
        val neededHits = if (result.cleared) {
            stage.waves.sumOf { wave -> wave.enemies.sumOf { it.count * hitsFor(hpByCode.getValue(it.code)) } }
        } else {
            val weakest = stage.waves.flatMap { it.enemies }.minOf { hpByCode.getValue(it.code) }
            result.kills * hitsFor(weakest)
        }
        if (neededHits > result.hits) add("KILLS_EXCEED_HITS")
    }

    /** 별: 클리어 1개 + 남은 HP 비율 1개 + 명중률 1개. 클리어 못 했으면 0 */
    fun stars(result: StoryResultSubmission, stage: StageDef): Int {
        if (!result.cleared) return 0
        var stars = 1
        if (result.hpLeft.toDouble() / result.maxHp >= stage.stars.minHpRatio) stars++
        if (result.shots > 0 && result.hits.toDouble() / result.shots >= stage.stars.minAccuracy) stars++
        return stars
    }
}
