package com.laserops.single

import com.laserops.config.GameConfig
import kotlin.math.ceil

/** 앱이 낸 랭킹 기록 (계약: docs/contracts/ranking.md) */
data class RankingRunSubmission(
    val configVersion: Int,
    val weaponCode: String,
    val bestWave: Int,
    val score: Int,
    val playMs: Long,
    val shots: Int,
    val kills: Int,
    val waveDurationsMs: List<Long>,
)

/**
 * 기록이 말이 되는지 검사한다 (SGL-04). 앱이 판정한 기록이라 그대로 믿지 않는다.
 * 순수 함수라 DB 없이 테스트한다. 규칙은 계약 문서 "서버 검사 규칙"과 같다.
 *
 * @param config 플레이에 쓴 설정. 서버가 모르는 버전이면 null
 * @return 의심 사유 목록. 비어 있으면 VALID
 */
object RankingRunValidator {

    /** 웨이브 하나를 이보다 빨리 깰 수는 없다고 본다 */
    const val MIN_WAVE_MS = 3_000L

    fun suspectReasons(run: RankingRunSubmission, config: GameConfig?): List<String> = buildList {
        if (run.waveDurationsMs.any { it < MIN_WAVE_MS }) add("WAVE_TOO_FAST")
        if (run.waveDurationsMs.sum() > run.playMs) add("WAVE_TIME_EXCEEDS_PLAY_TIME")

        if (config == null) {
            add("UNKNOWN_CONFIG_VERSION")
            return@buildList
        }
        val weapon = config.weapons.find { it.code == run.weaponCode }
        if (weapon == null) {
            add("UNKNOWN_WEAPON")
            return@buildList
        }

        // 첫 발은 0초에 쏠 수 있으므로 +1
        val maxShots = run.playMs * weapon.rpm / 60_000 + 1
        if (run.shots > maxShots) add("FIRE_RATE_EXCEEDED")

        val weakestHp = config.enemies.minOf { it.hp }
        val shotsPerKill = ceil(weakestHp.toDouble() / weapon.damage).toLong().coerceAtLeast(1)
        if (run.kills.toLong() * shotsPerKill > run.shots) add("KILLS_EXCEED_SHOTS")
    }
}
