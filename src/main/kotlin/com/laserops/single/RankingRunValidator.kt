package com.laserops.single

import com.laserops.config.EnemyStat
import com.laserops.config.GameConfig

/** 처치 한 번: 시작 후 몇 ms에 어떤 적을 쓰러뜨렸나 */
data class KillEvent(val atMs: Int, val enemyCode: String)

/** 앱이 낸 랭킹(60초 타임어택) 기록 (계약: docs/contracts/ranking.md) */
data class RankingRunSubmission(
    val configVersion: Int,
    val weaponCode: String,
    val score: Int,
    val shots: Int,
    val hits: Int,
    /** 시각 순서 (같은 시각 가능) */
    val kills: List<KillEvent>,
)

/**
 * 랭킹 모드 규칙 (SGL-03, 2026-12-22 영준님 결정): 60초 타임어택, 점수 = 적 종류별 점수 + 연속 처치 콤보.
 * 앱(src/game/timeAttack.ts)도 같은 계산을 한다. 한쪽만 바꾸면 모든 기록이 SCORE_MISMATCH가 된다.
 */
object TimeAttack {
    const val TIME_LIMIT_MS = 60_000
    /** 직전 처치 뒤 이 시간 안에 또 잡으면 콤보가 이어진다 */
    const val COMBO_WINDOW_MS = 3_000
    /** 콤보 하나마다 +10% */
    const val COMBO_STEP_PERCENT = 10
    /** 콤보 보너스는 +100%까지 (11연속부터 2배) */
    const val COMBO_MAX_STEPS = 10
    /**
     * 이 설정 버전부터 랭킹을 인정한다 (랭킹 시즌). 점수 기준(points·hp·무기)이 바뀌는 설정을 배포할 때 올린다.
     * v3(적 4종)부터 시즌 1, v4(P17 권총 17발)부터 시즌 2. 옛 버전과 앱 내장 기본값으로 한 기록은 의심으로 저장돼 순위에 안 나온다
     */
    const val SEASON_MIN_CONFIG_VERSION = 4

    /**
     * 처치 목록으로 점수를 다시 계산한다. 첫 처치는 콤보 1(보너스 없음), 이어질 때마다 +1.
     * 처치 한 번의 점수 = floor(points × (100 + 10 × min(콤보-1, 10)) / 100)
     * @return 모르는 적이 있으면 null
     */
    fun score(kills: List<KillEvent>, enemies: List<EnemyStat>): Long? {
        val points = enemies.associate { it.code to it.points }
        var total = 0L
        var combo = 0
        var lastAt: Int? = null
        for (kill in kills) {
            val p = points[kill.enemyCode] ?: return null
            combo = if (lastAt != null && kill.atMs - lastAt <= COMBO_WINDOW_MS) combo + 1 else 1
            lastAt = kill.atMs
            total += p.toLong() * (100 + COMBO_STEP_PERCENT * minOf(combo - 1, COMBO_MAX_STEPS)) / 100
        }
        return total
    }
}

/**
 * 기록이 말이 되는지 검사한다 (SGL-04). 앱이 판정한 기록이라 그대로 믿지 않는다.
 * 순수 함수라 DB 없이 테스트한다. 규칙은 계약 문서 "서버 검사 규칙"과 같다.
 *
 * @param config 플레이에 쓴 설정. 서버가 모르는 버전이면 null
 * @return 의심 사유 목록. 비어 있으면 VALID
 */
object RankingRunValidator {

    fun suspectReasons(run: RankingRunSubmission, config: GameConfig?): List<String> = buildList {
        if (run.hits > run.shots) add("HITS_EXCEED_SHOTS")

        if (config == null) {
            add("UNKNOWN_CONFIG_VERSION")
            return@buildList
        }
        if (config.version < TimeAttack.SEASON_MIN_CONFIG_VERSION) add("OLD_SEASON_CONFIG")
        val weapon = config.weapons.find { it.code == run.weaponCode }
        if (weapon == null) {
            add("UNKNOWN_WEAPON")
            return@buildList
        }
        val enemies = config.enemies.associateBy { it.code }
        if (run.kills.any { it.enemyCode !in enemies }) {
            add("UNKNOWN_ENEMY")
            return@buildList
        }
        // 랭킹에 나오지 않는 적(rankingWeight 0, 예: 보스)을 잡았다는 기록
        if (run.kills.any { enemies.getValue(it.enemyCode).rankingWeight == 0 }) add("ENEMY_NOT_IN_RANKING")

        // 첫 발은 0초에 쏠 수 있으므로 +1
        fun maxShotsUntil(ms: Int): Long = ms.toLong() * weapon.rpm / 60_000 + 1
        if (run.shots > maxShotsUntil(TimeAttack.TIME_LIMIT_MS)) add("FIRE_RATE_EXCEEDED")

        // 적마다 쓰러뜨리는 데 필요한 명중 수. 처치까지 누적한 값이 그 시각까지 쏠 수 있는 수를 넘으면 안 된다
        var neededHits = 0L
        var paceExceeded = false
        for (kill in run.kills) {
            val hp = enemies.getValue(kill.enemyCode).hp
            neededHits += Math.ceilDiv(hp.toLong(), weapon.damage.toLong())
            if (neededHits > maxShotsUntil(kill.atMs)) paceExceeded = true
        }
        if (neededHits > run.hits) add("KILLS_EXCEED_HITS")
        if (paceExceeded) add("KILL_PACE_EXCEEDED")

        // 처치는 마지막 한 발로 일어나고 한 발로 둘을 쓰러뜨릴 수 없으므로, 처치 사이는 발사 간격 이상이다 (앱이 ms로 반올림해서 1ms 여유)
        val minGapMs = 60_000L / weapon.rpm - 1
        if (run.kills.zipWithNext().any { (a, b) -> b.atMs - a.atMs < minGapMs }) add("KILL_INTERVAL_TOO_SHORT")

        if (TimeAttack.score(run.kills, config.enemies) != run.score.toLong()) add("SCORE_MISMATCH")
    }
}
