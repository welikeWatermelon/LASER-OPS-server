package com.laserops.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper

class StoryStagesTest {
    private val json = JsonMapper.builder().build()
    private val enemies = setOf("DUMMY", "TANK")

    private fun problems(stages: String): List<String> =
        mutableListOf<String>().also { StoryStages.parse(json.readTree(stages), enemies, it) }

    @Test
    fun `챕터·순서대로 정렬하고 적 수를 센다, 별 기준이 없으면 기본값`() {
        val stages = StoryStages.parse(
            json.readTree(
                """[
                  {"code":"1-2","chapter":1,"order":2,"name":"b","waves":[{"enemies":[{"code":"DUMMY","count":3},{"code":"TANK","count":1}]}]},
                  {"code":"2-1","chapter":2,"order":1,"name":"c","waves":[{"enemies":[{"code":"DUMMY","count":1}]}],"stars":{"minHpRatio":0.3,"minAccuracy":0.9}},
                  {"code":"1-1","chapter":1,"order":1,"name":"a","waves":[{"enemies":[{"code":"DUMMY","count":2}]}]}
                ]""",
            ),
            enemies,
        )!!
        assertThat(stages.map { it.code }).containsExactly("1-1", "1-2", "2-1")
        assertThat(stages[1].enemyCount).isEqualTo(4)
        assertThat(stages[0].stars).isEqualTo(StoryStages.DEFAULT_STARS)
        assertThat(stages[2].stars).isEqualTo(StageStarRule(0.3, 0.9))
    }

    @Test
    fun `소수점이 붙은 정수와 null 별 기준은 받는다`() {
        assertThat(problems("""[{"code":"1-1","chapter":1.0,"order":1,"name":"a","stars":null,"waves":[{"enemies":[{"code":"DUMMY","count":2.0}]}]}]""")).isEmpty()
    }

    @Test
    fun `브리핑은 선택, 300자 이하 문자열`() {
        fun stage(briefing: String) =
            """[{"code":"1-1","chapter":1,"order":1,"name":"a",$briefing"waves":[{"enemies":[{"code":"DUMMY","count":1}]}]}]"""
        assertThat(problems(stage(""))).isEmpty()
        assertThat(problems(stage(""""briefing":null,"""))).isEmpty()
        assertThat(StoryStages.parse(json.readTree(stage(""""briefing":"출격하라",""")), enemies)!![0].briefing).isEqualTo("출격하라")
        assertThat(problems(stage(""""briefing":3,"""))).isNotEmpty()
        assertThat(problems(stage(""""briefing":"${"가".repeat(301)}","""))).isNotEmpty()
    }

    @Test
    fun `빈 배열은 통과`() {
        assertThat(problems("[]")).isEmpty()
    }

    @Test
    fun `모양이 틀리면 문제를 알려준다`() {
        val ok = """{"code":"1-1","chapter":1,"order":1,"name":"a","waves":[{"enemies":[{"code":"DUMMY","count":2}]}]}"""
        listOf(
            "{}",
            """[{"chapter":1,"order":1,"name":"a","waves":[{"enemies":[{"code":"DUMMY","count":1}]}]}]""",
            """[{"code":"1-1","chapter":0,"order":1,"name":"a","waves":[{"enemies":[{"code":"DUMMY","count":1}]}]}]""",
            """[{"code":"1-1","chapter":1,"order":1.5,"name":"a","waves":[{"enemies":[{"code":"DUMMY","count":1}]}]}]""",
            """[{"code":"1-1","chapter":1,"order":1,"name":" ","waves":[{"enemies":[{"code":"DUMMY","count":1}]}]}]""",
            """[{"code":"1-1","chapter":1,"order":1,"name":"a","waves":[]}]""",
            """[{"code":"1-1","chapter":1,"order":1,"name":"a","waves":[{"enemies":[]}]}]""",
            """[{"code":"1-1","chapter":1,"order":1,"name":"a","waves":[{"enemies":[{"code":"GHOST","count":1}]}]}]""",
            """[{"code":"1-1","chapter":1,"order":1,"name":"a","waves":[{"enemies":[{"code":"DUMMY","count":0}]}]}]""",
            """[{"code":"1 1","chapter":1,"order":1,"name":"a","waves":[{"enemies":[{"code":"DUMMY","count":1}]}]}]""",
            """[{"code":"1-1","chapter":1,"order":1,"name":"a","waves":[{"enemies":[{"code":"DUMMY","count":1}]}],"stars":{"minHpRatio":1.5,"minAccuracy":0.5}}]""",
            "[$ok,$ok]",
            """[$ok,{"code":"1-9","chapter":1,"order":1,"name":"a","waves":[{"enemies":[{"code":"DUMMY","count":1}]}]}]""",
        ).forEach { assertThat(problems(it)).describedAs(it).isNotEmpty() }
    }
}
