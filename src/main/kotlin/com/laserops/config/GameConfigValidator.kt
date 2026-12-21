package com.laserops.config

/**
 * 배포할 수 있는 설정인지 검사한다. 규칙은 docs/contracts/game-config.md "값 규칙"이고,
 * 앱(src/game/gameConfig.ts)도 같은 규칙으로 검사해야 한다. 한쪽만 바꾸면 앱과 서버가 서로 다른 버전을 쓰게 된다.
 *
 * @return 문제 목록. 비어 있으면 통과
 */
object GameConfigValidator {

    fun problems(config: GameConfig): List<String> = buildList {
        if (config.version < 1) add("version은 1 이상")
        if (config.weapons.isEmpty()) add("weapons가 비었음")
        if (config.enemies.isEmpty()) add("enemies가 비었음")

        config.weapons.forEachIndexed { i, w ->
            if (w.code.isBlank() || w.name.isBlank()) add("weapons[$i]: code·name이 비었음")
            // 결과 제출(랭킹·스토리)과 FIRE가 이 모양만 받는다
            if (!WEAPON_CODE.matches(w.code)) add("weapons[$i]: code는 영문 대문자·숫자·_ 1~32자")
            if (w.damage <= 0 || w.rpm <= 0 || w.magazineSize <= 0 || w.reloadMs <= 0) {
                add("weapons[$i] ${w.code}: damage·rpm·magazineSize·reloadMs는 1 이상")
            }
        }
        config.enemies.forEachIndexed { i, e ->
            if (e.code.isBlank() || e.name.isBlank()) add("enemies[$i]: code·name이 비었음")
            if (e.hp <= 0) add("enemies[$i] ${e.code}: hp는 1 이상")
            if (!(e.radiusM > 0 && e.radiusM.isFinite())) add("enemies[$i] ${e.code}: radiusM은 0보다 큼")
            // 랭킹 기록의 처치 목록이 이 모양만 받는다
            if (!WEAPON_CODE.matches(e.code)) add("enemies[$i]: code는 영문 대문자·숫자·_ 1~32자")
            if (e.points !in 1..EnemyStat.MAX_POINTS) add("enemies[$i] ${e.code}: points는 1 ~ ${EnemyStat.MAX_POINTS}")
        }
        duplicates(config.weapons.map { it.code }).forEach { add("weapons code 중복: $it") }
        duplicates(config.enemies.map { it.code }).forEach { add("enemies code 중복: $it") }
        StoryStages.parse(config.stages, config.enemies.map { it.code }.toSet(), this)
    }

    private val WEAPON_CODE = Regex("^[A-Z0-9_]{1,32}$")

    private fun duplicates(codes: List<String>) = codes.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
}
