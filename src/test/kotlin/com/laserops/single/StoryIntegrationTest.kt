package com.laserops.single

import com.laserops.support.PostgresIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/** 마이그레이션의 임시 스토리 구성(v2)으로 진행도·결과 제출을 실제 PostgreSQL로 확인한다 (docs/contracts/story.md) */
@SpringBootTest
@AutoConfigureMockMvc
class StoryIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
) : PostgresIntegrationTest() {

    private fun guestToken(): String =
        jsonMapper.readTree(mockMvc.post("/auth/guest").andReturn().response.contentAsString)["tokens"]["accessToken"].asString()

    private fun board(token: String): JsonNode =
        jsonMapper.readTree(mockMvc.get("/story/stages") { header("Authorization", "Bearer $token") }.andReturn().response.contentAsString)

    /** 1-1 (설정 v3): 웨이브 2개, 정찰 드론 3·4마리 (hp 100, BASIC damage 100 → 7번 맞히면 클리어) */
    private fun clear11(resultId: UUID = UUID.randomUUID(), overrides: Map<String, Any?> = emptyMap()) = mapOf(
        "resultId" to resultId.toString(), "configVersion" to 3, "stageCode" to "1-1", "weaponCode" to "BASIC",
        "cleared" to true, "playMs" to 20_000, "shots" to 8, "hits" to 7, "kills" to 7, "hpLeft" to 80, "maxHp" to 100,
        "waveDurationsMs" to listOf(8_000, 9_000),
    ) + overrides

    private fun submit(token: String, body: Map<String, Any?>): Pair<Int, JsonNode?> {
        val response = mockMvc.post("/story/results") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(body)
        }.andReturn().response
        return response.status to response.contentAsString.takeIf { it.isNotBlank() }?.let { jsonMapper.readTree(it) }
    }

    private fun JsonNode.texts(): List<String> = (0 until size()).map { get(it).asString() }

    private fun JsonNode.stage(code: String): JsonNode = this["chapters"][0]["stages"].first { it["code"].asString() == code }

    @Test
    fun `처음에는 첫 스테이지만 열려 있다`() {
        val b = board(guestToken())
        assertThat(b["configVersion"].asInt()).isEqualTo(3)
        assertThat(b["total"].asInt()).isEqualTo(5)
        assertThat(b["cleared"].asInt()).isEqualTo(0)
        assertThat(b["current"].asString()).isEqualTo("1-1")
        assertThat(b.stage("1-1")["status"].asString()).isEqualTo("OPEN")
        assertThat(b.stage("1-2")["status"].asString()).isEqualTo("LOCKED")
        assertThat(b.stage("1-5")["enemyCount"].asInt()).isEqualTo(6)
    }

    @Test
    fun `클리어하면 별을 서버가 매기고 다음 스테이지가 열린다, 재전송은 같은 답`() {
        val token = guestToken()
        val id = UUID.randomUUID()
        val (status, body) = submit(token, clear11(id))
        assertThat(status).isEqualTo(201)
        assertThat(body!!["accepted"].asBoolean()).isTrue()
        assertThat(body["stars"].asInt()).isEqualTo(3)
        assertThat(body["bestStars"].asInt()).isEqualTo(3)
        assertThat(body["unlocked"].texts()).containsExactly("1-2")

        val (again, replay) = submit(token, clear11(id))
        assertThat(again).isEqualTo(200)
        assertThat(replay!!["unlocked"].texts()).containsExactly("1-2")

        val b = board(token)
        assertThat(b["cleared"].asInt()).isEqualTo(1)
        assertThat(b["current"].asString()).isEqualTo("1-2")
        assertThat(b.stage("1-1")["stars"].asInt()).isEqualTo(3)
        assertThat(b.stage("1-1")["bestTimeMs"].asLong()).isEqualTo(20_000)

        // 별이 적은 기록을 다시 내도 가장 좋은 별·시간은 그대로, 새로 열리는 것도 없다
        val (_, worse) = submit(token, clear11(overrides = mapOf("hpLeft" to 10, "playMs" to 30_000)))
        assertThat(worse!!["stars"].asInt()).isEqualTo(2)
        assertThat(worse["bestStars"].asInt()).isEqualTo(3)
        assertThat(worse["unlocked"]).isEmpty()
        assertThat(board(token).stage("1-1")["bestTimeMs"].asLong()).isEqualTo(20_000)
    }

    @Test
    fun `잠긴 스테이지 결과는 409이고 저장하지 않는다`() {
        val token = guestToken()
        val (status, body) = submit(token, clear11(overrides = mapOf("stageCode" to "1-3")))
        assertThat(status).isEqualTo(409)
        assertThat(body!!["code"].asString()).isEqualTo("STAGE_LOCKED")
    }

    @Test
    fun `말이 안 되는 클리어는 별 0, 진행도에 반영하지 않는다`() {
        val token = guestToken()
        val (status, body) = submit(token, clear11(overrides = mapOf("waveDurationsMs" to listOf(500))))
        assertThat(status).isEqualTo(201)
        assertThat(body!!["accepted"].asBoolean()).isFalse()
        assertThat(body["stars"].asInt()).isEqualTo(0)
        assertThat(body["unlocked"]).isEmpty()
        assertThat(board(token)["cleared"].asInt()).isEqualTo(0)
    }

    @Test
    fun `모양이 틀리면 400`() {
        val token = guestToken()
        assertThat(submit(token, clear11(overrides = mapOf("hpLeft" to 120))).first).isEqualTo(400)
        assertThat(submit(token, clear11(overrides = mapOf("configVersion" to 0))).first).isEqualTo(400)
        assertThat(submit(token, clear11(overrides = mapOf("stageCode" to "1 1"))).first).isEqualTo(400)
        assertThat(submit(token, clear11(overrides = mapOf("resultId" to null))).first).isEqualTo(400)
        assertThat(mockMvc.get("/story/stages").andReturn().response.status).isEqualTo(401)
    }

    @Test
    fun `최대 HP를 마음대로 보내면 별을 못 받는다`() {
        val token = guestToken()
        val (_, body) = submit(token, clear11(overrides = mapOf("hpLeft" to 1, "maxHp" to 1)))
        assertThat(body!!["accepted"].asBoolean()).isFalse()
        assertThat(board(token)["cleared"].asInt()).isEqualTo(0)
    }

    @Test
    fun `같은 스테이지를 다른 결과로 동시에 깨도 새로 열림은 한 번만`() {
        val token = guestToken()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val answers = (1..4).map { pool.submit<JsonNode?> { submit(token, clear11()).second } }.map { it.get() }
        pool.shutdown()
        assertThat(answers.count { it!!["unlocked"].size() == 1 }).isEqualTo(1)
    }
}
