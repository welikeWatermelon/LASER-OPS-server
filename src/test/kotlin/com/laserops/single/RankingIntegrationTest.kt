package com.laserops.single

import com.laserops.support.PostgresIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/** 게스트 토큰으로 기록 제출 → 검사 → 저장, 재전송까지 실제 PostgreSQL로 확인한다 (docs/contracts/ranking.md) */
@SpringBootTest
@AutoConfigureMockMvc
class RankingIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val jdbc: JdbcClient,
) : PostgresIntegrationTest() {

    private fun guestToken(): String {
        val body = mockMvc.post("/auth/guest").andReturn().response.contentAsString
        return jsonMapper.readTree(body)["tokens"]["accessToken"].asString()
    }

    private fun run(runId: UUID = UUID.randomUUID(), overrides: Map<String, Any?> = emptyMap()): Map<String, Any?> =
        mapOf(
            "runId" to runId.toString(),
            "configVersion" to 3,
            "weaponCode" to "BASIC",
            // 5초 간격으로 드론 10마리 (콤보 없음, 100점씩)
            "score" to 1000,
            "shots" to 40,
            "hits" to 12,
            "kills" to (1..10).map { mapOf("atMs" to it * 5_000, "enemyCode" to "DUMMY") },
        ) + overrides

    private fun submit(token: String?, body: Map<String, Any?>): ResultActionsDsl = mockMvc.post("/ranking/runs") {
        if (token != null) header("Authorization", "Bearer $token")
        contentType = MediaType.APPLICATION_JSON
        content = jsonMapper.writeValueAsString(body)
    }

    private fun storedStatus(runId: UUID): String =
        jdbc.sql("select status from ranking_runs where client_run_id = :id")
            .param("id", runId)
            .query(String::class.java)
            .single()

    @Test
    fun `정상 기록은 VALID로 저장되고, 응답에는 판정 결과가 없다`() {
        val runId = UUID.randomUUID()
        submit(guestToken(), run(runId)).andExpect {
            status { isCreated() }
            jsonPath("$.runId") { value(runId.toString()) }
            jsonPath("$.status") { doesNotExist() }
            jsonPath("$.score") { value(1000) }
            jsonPath("$.kills") { value(10) }
        }
        assertThat(storedStatus(runId)).isEqualTo("VALID")
    }

    @Test
    fun `시즌 전 설정(앱 기본값 0 = v1, v2)으로 한 기록은 201이지만 SUSPECT`() {
        for (version in listOf(0, 2)) {
            val runId = UUID.randomUUID()
            submit(guestToken(), run(runId, mapOf("configVersion" to version))).andExpect { status { isCreated() } }
            assertThat(storedStatus(runId)).isEqualTo("SUSPECT")
        }
    }

    @Test
    fun `배포된 적 없는 설정 버전은 201이지만 SUSPECT`() {
        val runId = UUID.randomUUID()
        submit(guestToken(), run(runId, mapOf("configVersion" to 999))).andExpect { status { isCreated() } }
        assertThat(storedStatus(runId)).isEqualTo("SUSPECT")
    }

    @Test
    fun `말이 안 되는 기록은 SUSPECT로 저장되고, 사유는 응답에 없고 DB에만 있다`() {
        val runId = UUID.randomUUID()
        val response = submit(guestToken(), run(runId, mapOf("shots" to 5_000))).andExpect {
            status { isCreated() }
            jsonPath("$.status") { doesNotExist() }
            jsonPath("$.suspectReasons") { doesNotExist() }
        }.andReturn().response.contentAsString
        assertThat(response).doesNotContain("FIRE_RATE")

        val reasons = jdbc.sql("select suspect_reasons::text from ranking_runs where client_run_id = :id")
            .param("id", runId)
            .query(String::class.java)
            .single()
        assertThat(reasons).contains("FIRE_RATE_EXCEEDED")
    }

    @Test
    fun `같은 runId를 다시 내면 200과 처음 결과, 저장은 한 번만`() {
        val token = guestToken()
        val runId = UUID.randomUUID()
        submit(token, run(runId)).andExpect { status { isCreated() } }

        // 오프라인 재전송. 내용이 달라도 처음 결과를 그대로 준다
        submit(token, run(runId, mapOf("score" to 0, "kills" to emptyList<Any>()))).andExpect {
            status { isOk() }
            jsonPath("$.status") { doesNotExist() }
            jsonPath("$.score") { value(1000) }
        }

        val count = jdbc.sql("select count(*) from ranking_runs where client_run_id = :id")
            .param("id", runId)
            .query(Long::class.java)
            .single()
        assertThat(count).isEqualTo(1)
    }

    @Test
    fun `다른 사용자가 같은 runId를 써도 각자 저장된다`() {
        val runId = UUID.randomUUID()
        submit(guestToken(), run(runId)).andExpect { status { isCreated() } }
        submit(guestToken(), run(runId)).andExpect { status { isCreated() } }
    }

    @Test
    fun `모양이 틀린 기록은 400`() {
        val token = guestToken()
        // 처치는 시각 순서여야 한다
        submit(token, run(overrides = mapOf("kills" to listOf(mapOf("atMs" to 2_000, "enemyCode" to "DUMMY"), mapOf("atMs" to 1_000, "enemyCode" to "DUMMY"))))).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("BAD_REQUEST") }
        }
        submit(token, run(overrides = mapOf("shots" to -1))).andExpect { status { isBadRequest() } }
        submit(token, run(overrides = mapOf("runId" to null))).andExpect { status { isBadRequest() } }
        submit(token, run(overrides = mapOf("runId" to "not-a-uuid"))).andExpect { status { isBadRequest() } }
        submit(token, run(overrides = mapOf("hits" to null))).andExpect { status { isBadRequest() } }
        // 처치 시각은 0 ~ 60초, 적 코드는 정해진 모양
        submit(token, run(overrides = mapOf("kills" to listOf(mapOf("atMs" to 60_001, "enemyCode" to "DUMMY"))))).andExpect { status { isBadRequest() } }
        submit(token, run(overrides = mapOf("kills" to listOf(mapOf("atMs" to -1, "enemyCode" to "DUMMY"))))).andExpect { status { isBadRequest() } }
        submit(token, run(overrides = mapOf("kills" to listOf(mapOf("atMs" to 1_000, "enemyCode" to "dummy"))))).andExpect { status { isBadRequest() } }
        submit(token, run(overrides = mapOf("kills" to listOf(mapOf("atMs" to 1_000))))).andExpect { status { isBadRequest() } }
        // 코드에 허용하지 않는 글자 (NUL은 DB 저장에서 500이 났었다)
        submit(token, run(overrides = mapOf("weaponCode" to "BA\u0000SIC"))).andExpect { status { isBadRequest() } }
        submit(token, run(overrides = mapOf("weaponCode" to "basic"))).andExpect { status { isBadRequest() } }
        // 정수 자리에 소수
        submit(token, run(overrides = mapOf("score" to 3.7))).andExpect { status { isBadRequest() } }
    }

    @Test
    fun `로그인 없이 내면 401`() {
        submit(null, run()).andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("UNAUTHORIZED") }
        }
    }
}
