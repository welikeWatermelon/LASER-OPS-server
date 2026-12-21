package com.laserops.config

import tools.jackson.databind.JsonNode
import java.time.Instant

/** 앱에 내려주는 게임 설정. 모양은 docs/contracts/game-config.md */
data class GameConfig(
    val version: Int,
    val publishedAt: Instant,
    val weapons: List<WeaponStat>,
    val enemies: List<EnemyStat>,
    /** 스토리 스테이지 정의 (JSON 그대로 내려준다). 읽을 때는 [storyStages] */
    val stages: JsonNode,
) {
    /** 순서대로 정렬한 스토리 스테이지. 검사를 통과한 설정에서만 부른다 */
    fun storyStages(): List<StageDef> =
        StoryStages.parse(stages, enemies.map { it.code }.toSet()) ?: error("스테이지 정의가 값 규칙을 어김: v$version")
}

data class WeaponStat(
    val code: String,
    val name: String,
    val damage: Int,
    val rpm: Int,
    val magazineSize: Int,
    val reloadMs: Int,
)

data class EnemyStat(
    val code: String,
    val name: String,
    val hp: Int,
    /** 명중 판정 반지름(m) */
    val radiusM: Double,
    /** 랭킹 타임어택에서 처치 한 번의 기본 점수. 없으면 [DEFAULT_POINTS] (v1·v2 설정에는 없음) */
    val points: Int = DEFAULT_POINTS,
    /**
     * 적 행동 (SGL-01). 앱이 이 값으로 움직이고 서버는 값 범위만 검사한다.
     * 없으면 v1·v2 때 앱에 박혀 있던 값과 같다 (연습용 드론)
     */
    val role: String = "DRONE",
    /** 다가오는 속도 (m/s) */
    val speedMps: Double = 0.22,
    /** 이 거리까지 다가와 멈추고 공격한다 (m) */
    val stopDistanceM: Double = 2.0,
    val attackEveryMs: Int = 3_000,
    /** 한 번 공격의 피해 (스토리 HP 100 기준). 랭킹에서는 피해 대신 1초 경직 */
    val attackDamage: Int = 10,
    /** 공격 직전 경고 표시 시간 (ms). attackEveryMs 이하 */
    val attackWarnMs: Int = 700,
    /** 랭킹 타임어택에 나오는 비율 (0이면 안 나옴) */
    val rankingWeight: Int = 1,
) {
    companion object {
        const val DEFAULT_POINTS = 100
        const val MAX_POINTS = 100_000
        val ROLES = setOf("DRONE", "RANGED", "CHARGER", "TANK", "BOSS")
    }
}
