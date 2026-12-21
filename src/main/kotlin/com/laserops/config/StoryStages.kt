package com.laserops.config

import tools.jackson.databind.JsonNode

/** 웨이브 하나: 적 종류별 마릿수 */
data class StageWave(val enemies: List<StageEnemy>)

data class StageEnemy(val code: String, val count: Int)

/** 별 기준. 클리어 1개 + 남은 HP 비율 이상 1개 + 명중률 이상 1개 (screens.md 화면 4) */
data class StageStarRule(val minHpRatio: Double, val minAccuracy: Double)

/** 스토리 스테이지 하나 (계약: docs/contracts/game-config.md stages) */
data class StageDef(
    val code: String,
    val chapter: Int,
    val order: Int,
    val name: String,
    val waves: List<StageWave>,
    val stars: StageStarRule,
    /** 시작 전 작전 브리핑 (스토리 대사). 없으면 null */
    val briefing: String? = null,
) {
    val enemyCount: Int get() = waves.sumOf { wave -> wave.enemies.sumOf { it.count } }
}

/**
 * game_configs.stages(JSON)를 읽고 검사한다. 앱(src/game/gameConfig.ts)도 같은 규칙으로 검사해야 한다.
 * 정수 자리의 1.0처럼 소수점이 붙은 정수는 정수로 받는다 (jsonb가 그대로 보존하고, 앱 Number.isInteger도 받는다).
 * 스테이지 순서는 (chapter, order) 오름차순이고, 앞 스테이지를 깨야 다음이 열린다.
 */
object StoryStages {
    val DEFAULT_STARS = StageStarRule(minHpRatio = 0.5, minAccuracy = 0.7)
    private val CODE = Regex("^[0-9A-Za-z_-]{1,32}$")
    const val MAX_WAVES = 50
    const val MAX_ENEMIES_PER_WAVE = 200
    const val MAX_BRIEFING_LENGTH = 300

    /** 순서대로 정렬한 스테이지. 모양이 틀렸으면 [problems]에 넣고 null */
    fun parse(stages: JsonNode, enemyCodes: Set<String>, problems: MutableList<String>? = null): List<StageDef>? {
        val found = problems ?: mutableListOf()
        val before = found.size
        if (!stages.isArray) {
            found.add("stages는 배열")
            return null
        }
        val parsed = stages.mapIndexedNotNull { i, node -> parseStage(i, node, enemyCodes, found) }
        parsed.groupingBy { it.code }.eachCount().filterValues { it > 1 }.keys.forEach { found.add("stages code 중복: $it") }
        parsed.groupingBy { it.chapter to it.order }.eachCount().filterValues { it > 1 }.keys
            .forEach { found.add("stages 챕터·순서 중복: ${it.first}-${it.second}") }
        if (found.size > before) return null
        return parsed.sortedWith(compareBy({ it.chapter }, { it.order }))
    }

    private fun parseStage(i: Int, node: JsonNode, enemyCodes: Set<String>, problems: MutableList<String>): StageDef? {
        val where = "stages[$i]"
        if (!node.isObject) return null.also { problems.add("$where: 객체여야 함") }
        val code = node.text("code")
        val name = node.text("name")
        val chapter = node.positiveInt("chapter")
        val order = node.positiveInt("order")
        if (code == null || !CODE.matches(code)) problems.add("$where: code는 영문·숫자·-·_ 1~32자")
        if (name.isNullOrBlank()) problems.add("$where: name이 비었음")
        if (chapter == null || order == null) problems.add("$where: chapter·order는 1 이상 정수")
        val briefingNode = node.get("briefing")
        val briefing = briefingNode?.takeUnless { it.isNull }?.let { if (it.isString) it.asString() else null }
        if (briefingNode != null && !briefingNode.isNull && (briefing == null || briefing.length > MAX_BRIEFING_LENGTH)) {
            problems.add("$where: briefing은 $MAX_BRIEFING_LENGTH 자 이하 문자열")
        }

        val wavesNode = node.get("waves")
        val waves = mutableListOf<StageWave>()
        if (wavesNode == null || !wavesNode.isArray || wavesNode.isEmpty || wavesNode.size() > MAX_WAVES) {
            problems.add("$where: waves는 1~$MAX_WAVES 개")
        } else {
            wavesNode.forEachIndexed { w, wave ->
                val enemiesNode = wave.get("enemies")
                if (enemiesNode == null || !enemiesNode.isArray || enemiesNode.isEmpty) {
                    problems.add("$where.waves[$w]: enemies가 비었음")
                    return@forEachIndexed
                }
                val enemies = enemiesNode.mapNotNull { e ->
                    val enemyCode = e.text("code")
                    val count = e.positiveInt("count")
                    when {
                        enemyCode == null || enemyCode !in enemyCodes -> null.also { problems.add("$where.waves[$w]: 모르는 적 $enemyCode") }
                        count == null || count > MAX_ENEMIES_PER_WAVE -> null.also { problems.add("$where.waves[$w]: count는 1~$MAX_ENEMIES_PER_WAVE") }
                        else -> StageEnemy(enemyCode, count)
                    }
                }
                waves.add(StageWave(enemies))
            }
        }

        val stars = node.get("stars")?.takeUnless { it.isNull }?.let { s ->
            val hp = s.ratio("minHpRatio")
            val accuracy = s.ratio("minAccuracy")
            if (hp == null || accuracy == null) null.also { problems.add("$where: stars의 minHpRatio·minAccuracy는 0~1") }
            else StageStarRule(hp, accuracy)
        } ?: DEFAULT_STARS

        if (code == null || name.isNullOrBlank() || chapter == null || order == null) return null
        return StageDef(code, chapter, order, name, waves, stars, briefing?.takeIf { it.isNotBlank() && it.length <= MAX_BRIEFING_LENGTH })
    }

    private fun JsonNode.text(field: String): String? = get(field)?.takeIf { it.isString }?.asString()

    private fun JsonNode.positiveInt(field: String): Int? =
        get(field)?.takeIf { it.isNumber && it.canConvertToExactIntegral() && it.canConvertToInt() }?.asInt()?.takeIf { it >= 1 }

    private fun JsonNode.ratio(field: String): Double? =
        get(field)?.takeIf { it.isNumber }?.asDouble()?.takeIf { it.isFinite() && it in 0.0..1.0 }
}
