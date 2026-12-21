package com.laserops.auth

import com.laserops.support.PostgresIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/** 소셜 로그인·계정 연결·닉네임·로그아웃·탈퇴 (docs/contracts/auth.md). 제공자 확인은 가짜로 바꿔 끼운다 */
@SpringBootTest
@AutoConfigureMockMvc
class AccountIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val jdbc: JdbcClient,
) : PostgresIntegrationTest() {

    /** "ok:<sub>"면 통과, 카카오는 꺼져 있음, 나머지는 틀린 토큰 */
    @TestConfiguration
    class FakeVerifier {
        @Bean
        @Primary
        fun fakeIdTokenVerifier() = object : IdTokenVerifier {
            override fun verify(provider: SocialProvider, idToken: String, nonce: String?): IdTokenCheck = when {
                provider == SocialProvider.KAKAO -> IdTokenCheck.Disabled
                idToken.startsWith("ok:") -> IdTokenCheck.Valid(VerifiedIdentity(provider, idToken.removePrefix("ok:")))
                else -> IdTokenCheck.Invalid
            }
        }
    }

    private fun json(text: String): JsonNode? = text.takeIf { it.isNotBlank() }?.let { jsonMapper.readTree(it) }

    private fun post(path: String, body: Any?, token: String? = null): Pair<Int, JsonNode?> {
        val r = mockMvc.post(path) {
            if (token != null) header("Authorization", "Bearer $token")
            if (body != null) {
                contentType = MediaType.APPLICATION_JSON
                content = jsonMapper.writeValueAsString(body)
            }
        }.andReturn().response
        return r.status to json(r.contentAsString)
    }

    private fun guest(): JsonNode = post("/auth/guest", null).second!!

    private fun social(provider: String, idToken: String) = post("/auth/social", mapOf("provider" to provider, "idToken" to idToken))

    private fun rename(token: String, nickname: String): Pair<Int, JsonNode?> {
        val r = mockMvc.patch("/me") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("nickname" to nickname))
        }.andReturn().response
        return r.status to json(r.contentAsString)
    }

    private val JsonNode.token get() = this["tokens"]["accessToken"].asString()
    private val JsonNode.userId get() = this["user"]["id"].asString()

    @Test
    fun `소셜로 처음 로그인하면 정식 계정이 생기고, 다시 하면 같은 계정`() {
        val sub = "apple-${UUID.randomUUID()}"
        val (first, created) = social("APPLE", "ok:$sub")
        assertThat(first).isEqualTo(201)
        assertThat(created!!["created"].asBoolean()).isTrue()
        assertThat(created["user"]["isGuest"].asBoolean()).isFalse()
        assertThat(created["user"]["nickname"].asString()).startsWith("요원")
        val (again, same) = social("APPLE", "ok:$sub")
        assertThat(again).isEqualTo(200)
        assertThat(same!!.userId).isEqualTo(created.userId)
        // 같은 sub라도 다른 제공자면 다른 계정
        assertThat(social("GOOGLE", "ok:$sub").second!!.userId).isNotEqualTo(created.userId)
    }

    @Test
    fun `틀린 토큰 401, 꺼진 제공자 503, 모르는 제공자 400`() {
        assertThat(social("APPLE", "forged").first).isEqualTo(401)
        assertThat(social("KAKAO", "ok:x").first).isEqualTo(503)
        assertThat(social("NAVER", "ok:x").first).isEqualTo(400)
        assertThat(post("/auth/social", mapOf("provider" to "APPLE")).first).isEqualTo(400)
    }

    @Test
    fun `게스트에 소셜 계정을 연결하면 같은 계정이 정식이 되고, 그 소셜로 로그인하면 게스트 기록이 그대로`() {
        val g = guest()
        val sub = "g-${UUID.randomUUID()}"
        val (status, linked) = post("/auth/link", mapOf("provider" to "GOOGLE", "idToken" to "ok:$sub"), g.token)
        assertThat(status).isEqualTo(200)
        assertThat(linked!!["user"]["isGuest"].asBoolean()).isFalse()
        assertThat((0 until linked["providers"].size()).map { linked["providers"][it].asString() }).containsExactly("GOOGLE")
        // 같은 걸 다시 연결해도 그대로
        assertThat(post("/auth/link", mapOf("provider" to "GOOGLE", "idToken" to "ok:$sub"), g.token).first).isEqualTo(200)
        // 다른 기기에서 그 구글로 로그인하면 원래 게스트 계정
        assertThat(social("GOOGLE", "ok:$sub").second!!.userId).isEqualTo(g.userId)

        // 같은 제공자의 다른 계정은 하나만
        val other = post("/auth/link", mapOf("provider" to "GOOGLE", "idToken" to "ok:another-$sub"), g.token)
        assertThat(other.first).isEqualTo(409)
        assertThat(other.second!!["code"].asString()).isEqualTo("PROVIDER_ALREADY_LINKED")
        // 이미 다른 계정에 연결된 소셜은 연결 못 함
        val g2 = guest()
        val inUse = post("/auth/link", mapOf("provider" to "GOOGLE", "idToken" to "ok:$sub"), g2.token)
        assertThat(inUse.first).isEqualTo(409)
        assertThat(inUse.second!!["code"].asString()).isEqualTo("IDENTITY_IN_USE")
    }

    @Test
    fun `닉네임 바꾸기, 대소문자만 다른 것도 겹침, 규칙 밖은 400`() {
        val a = guest()
        val b = guest()
        val name = "Ace" + UUID.randomUUID().toString().take(5).filter { it.isLetterOrDigit() }
        val (ok, body) = rename(a.token, name)
        assertThat(ok).isEqualTo(200)
        assertThat(body!!["nickname"].asString()).isEqualTo(name)
        val taken = rename(b.token, name.lowercase())
        assertThat(taken.first).isEqualTo(409)
        assertThat(taken.second!!["code"].asString()).isEqualTo("NICKNAME_TAKEN")
        assertThat(rename(b.token, "게스트99").first).isEqualTo(400)
        assertThat(rename(b.token, "x").first).isEqualTo(400)
        // 내 닉네임으로 다시 바꾸는 건 괜찮다
        assertThat(rename(a.token, name).first).isEqualTo(200)
    }

    @Test
    fun `로그아웃하면 그 refresh token은 못 쓴다`() {
        val g = guest()
        val refresh = g["tokens"]["refreshToken"].asString()
        assertThat(post("/auth/logout", mapOf("refreshToken" to refresh)).first).isEqualTo(204)
        assertThat(post("/auth/refresh", mapOf("refreshToken" to refresh)).first).isEqualTo(401)
        // 모르는 토큰이어도 204
        assertThat(post("/auth/logout", mapOf("refreshToken" to "nope")).first).isEqualTo(204)
    }

    @Test
    fun `탈퇴하면 토큰·소셜 연결·랭킹 기록이 없어지고 닉네임이 풀린다`() {
        val sub = "del-${UUID.randomUUID()}"
        val (_, member) = social("APPLE", "ok:$sub")
        val token = member!!.token
        val name = "Del" + UUID.randomUUID().toString().filter { it.isLetterOrDigit() }.take(6)
        rename(token, name)
        val runId = UUID.randomUUID()
        post(
            "/ranking/runs",
            mapOf(
                "runId" to runId.toString(), "configVersion" to 1, "weaponCode" to "BASIC", "bestWave" to 1, "score" to 10,
                "playMs" to 60_000, "shots" to 10, "kills" to 2, "waveDurationsMs" to listOf(20_000),
            ),
            token,
        )
        assertThat(jdbc.sql("select count(*) from ranking_runs where client_run_id = :id").param("id", runId).query(Int::class.java).single()).isEqualTo(1)

        assertThat(mockMvc.delete("/me") { header("Authorization", "Bearer $token") }.andReturn().response.status).isEqualTo(204)
        assertThat(mockMvc.get("/me") { header("Authorization", "Bearer $token") }.andReturn().response.status).isEqualTo(401)
        assertThat(post("/auth/refresh", mapOf("refreshToken" to member["tokens"]["refreshToken"].asString())).first).isEqualTo(401)
        assertThat(jdbc.sql("select count(*) from ranking_runs where client_run_id = :id").param("id", runId).query(Int::class.java).single()).isEqualTo(0)
        // 같은 애플로 다시 들어오면 새 계정, 닉네임은 다른 사람이 쓸 수 있다
        val (again, fresh) = social("APPLE", "ok:$sub")
        assertThat(again).isEqualTo(201)
        assertThat(fresh!!.userId).isNotEqualTo(member.userId)
        assertThat(rename(fresh.token, name).first).isEqualTo(200)
    }
}
