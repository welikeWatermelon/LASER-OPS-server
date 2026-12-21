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
) {
    companion object {
        const val DEFAULT_POINTS = 100
        const val MAX_POINTS = 100_000
    }
}
