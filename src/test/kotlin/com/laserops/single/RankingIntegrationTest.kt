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
            "configVersion" to 1,
            "weaponCode" to "BASIC",
            "bestWave" to 3,
            "score" to 1200,
            "playMs" to 90_000,
            "shots" to 120,
            "kills" to 60,
            "waveDurationsMs" to listOf(20_000, 25_000, 30_000),
        ) + overrides

    private fun submit(token: String?, body: Map<String, Any?>): ResultActionsDsl = mockMvc.post("/ranking/runs") {
        if (token != null) header("Authorization", "Bearer $token")
        contentType = MediaType.APPLICATION_JSON
        content = jsonMapper.writeValueAsString(body)
    }

    @Test
    fun `정상 기록은 VALID로 저장된다`() {
        val runId = UUID.randomUUID()
        submit(guestToken(), run(runId)).andExpect {
            status { isCreated() }
            jsonPath("$.runId") { value(runId.toString()) }
            jsonPath("$.status") { value("VALID") }
            jsonPath("$.bestWave") { value(3) }
        }
    }

    @Test
    fun `앱 기본값(버전 0)으로 한 기록도 v1 기준으로 검사해 VALID`() {
        submit(guestToken(), run(overrides = mapOf("configVersion" to 0))).andExpect {
            status { isCreated() }
            jsonPath("$.status") { value("VALID") }
        }
    }

    @Test
    fun `말이 안 되는 기록은 SUSPECT로 저장되고, 사유는 응답에 없고 DB에만 있다`() {
        val runId = UUID.randomUUID()
        val response = submit(guestToken(), run(runId, mapOf("shots" to 5_000))).andExpect {
            status { isCreated() }
            jsonPath("$.status") { value("SUSPECT") }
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
        submit(token, run(runId, mapOf("bestWave" to 0, "waveDurationsMs" to emptyList<Int>()))).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("VALID") }
            jsonPath("$.bestWave") { value(3) }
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
        submit(token, run(overrides = mapOf("waveDurationsMs" to listOf(20_000)))).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("BAD_REQUEST") }
        }
        submit(token, run(overrides = mapOf("shots" to -1))).andExpect { status { isBadRequest() } }
        submit(token, run(overrides = mapOf("runId" to null))).andExpect { status { isBadRequest() } }
        submit(token, run(overrides = mapOf("runId" to "not-a-uuid"))).andExpect { status { isBadRequest() } }
        submit(token, run(overrides = mapOf("playMs" to 0))).andExpect { status { isBadRequest() } }
    }

    @Test
    fun `로그인 없이 내면 401`() {
        submit(null, run()).andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("UNAUTHORIZED") }
        }
    }
}
