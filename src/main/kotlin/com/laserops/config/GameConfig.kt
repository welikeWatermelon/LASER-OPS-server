package com.laserops.config

import tools.jackson.databind.JsonNode
import java.time.Instant

/** 앱에 내려주는 게임 설정. 모양은 docs/contracts/game-config.md */
data class GameConfig(
    val version: Int,
    val publishedAt: Instant,
    val weapons: List<WeaponStat>,
    val enemies: List<EnemyStat>,
    /** 스토리 스테이지 정의. SGL-02에서 모양을 정한다 */
    val stages: JsonNode,
)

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
)
