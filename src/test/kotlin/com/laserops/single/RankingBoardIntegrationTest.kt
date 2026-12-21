package com.laserops.single

import com.laserops.support.PostgresIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * 랭킹 조회: 사용자별 최고 기록, VALID만, 주간 경계(한국 시간 월요일 0시), 내 순위.
 * 지금은 2027-03-10(수) 12:00 KST로 고정. 이번 주는 2027-03-08 00:00 KST(= 03-07 15:00Z)부터.
 */
@SpringBootTest
@Import(RankingBoardIntegrationTest.FixedClockConfig::class)
@AutoConfigureMockMvc
class RankingBoardIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val jdbc: JdbcClient,
) : PostgresIntegrationTest() {

    @TestConfiguration
    class FixedClockConfig {
        @Bean
        @Primary
        fun fixedClock(): Clock = Clock.fixed(NOW, ZoneOffset.UTC)
    }

    private data class Guest(val id: UUID, val nickname: String, val token: String)

    @BeforeEach
    fun clearRuns() {
        // 다른 테스트가 낸 기록이 순위에 섞이지 않게 비운다
        jdbc.sql("delete from ranking_runs").update()
    }

    private fun guest(): Guest {
        val body = jsonMapper.readTree(mockMvc.post("/auth/guest").andReturn().response.contentAsString)
        return Guest(
            id = UUID.fromString(body["user"]["id"].asString()),
            nickname = body["user"]["nickname"].asString(),
            token = body["tokens"]["accessToken"].asString(),
        )
    }

    private fun insertRun(user: Guest, bestWave: Int, at: Instant, status: String = "VALID", weapon: String = "BASIC") {
        jdbc.sql(
            """
            insert into ranking_runs (id, user_id, client_run_id, config_version, weapon_code, best_wave, score,
                play_ms, shots, kills, wave_durations_ms, status, created_at)
            values (:id, :userId, :runId, 1, :weapon, :wave, 0, 60000, 100, 50, '[]'::jsonb, :status, :at)
            """.trimIndent(),
        )
            .param("id", UUID.randomUUID())
            .param("userId", user.id)
            .param("runId", UUID.randomUUID())
            .param("weapon", weapon)
            .param("wave", bestWave)
            .param("status", status)
            .param("at", at.atOffset(ZoneOffset.UTC))
            .update()
    }

    private fun getJson(path: String, token: String?, expectStatus: Int = 200): JsonNode {
        val response = mockMvc.get(path) { if (token != null) header("Authorization", "Bearer $token") }
            .andReturn().response
        assertThat(response.status).isEqualTo(expectStatus)
        return jsonMapper.readTree(response.contentAsString)
    }

    private fun JsonNode.items(): List<JsonNode> = (0 until size()).map { get(it) }

    @Test
    fun `전체 랭킹은 사용자마다 최고 기록 하나, 웨이브 높은 순, 같으면 먼저 도달한 순`() {
        val a = guest()
        val b = guest()
        val c = guest()
        insertRun(a, 10, LAST_MONTH)
        insertRun(a, 14, LAST_MONTH.plusSeconds(60), weapon = "RIFLE") // a의 최고
        insertRun(b, 14, LAST_MONTH.plusSeconds(30)) // a보다 먼저 14 도달
        insertRun(c, 20, LAST_MONTH, status = "SUSPECT") // 의심 기록은 안 나온다
        insertRun(c, 5, LAST_MONTH)

        val board = getJson("/ranking", a.token)
        assertThat(board["period"].asString()).isEqualTo("ALL")
        assertThat(board["periodStart"].isNull).isTrue()
        val entries = board["entries"]
        assertThat(entries.size()).isEqualTo(3)
        assertThat(entries.items().map { it["nickname"].asString() }).containsExactly(b.nickname, a.nickname, c.nickname)
        assertThat(entries.items().map { it["rank"].asInt() }).containsExactly(1, 2, 3)
        assertThat(entries[1]["bestWave"].asInt()).isEqualTo(14)
        assertThat(entries[1]["weaponCode"].asString()).isEqualTo("RIFLE")
        assertThat(entries.items().map { it["isMe"].asBoolean() }).containsExactly(false, true, false)
        // 점수·사용자 id는 내려주지 않는다
        assertThat(entries[0].has("score")).isFalse()
        assertThat(entries[0].has("userId")).isFalse()
    }

    @Test
    fun `주간 랭킹은 한국 시간 월요일 0시 이후 기록만 본다`() {
        val a = guest()
        val b = guest()
        insertRun(a, 30, WEEK_START.minusSeconds(1)) // 지난주 일요일 23:59:59 KST
        insertRun(a, 3, WEEK_START) // 이번 주 첫 순간
        insertRun(b, 7, NOW.minusSeconds(60))

        val board = getJson("/ranking?period=weekly", a.token)
        assertThat(board["period"].asString()).isEqualTo("WEEKLY")
        assertThat(board["periodStart"].asString()).isEqualTo("2027-03-07T15:00:00Z")
        assertThat(board["periodEnd"].asString()).isEqualTo("2027-03-14T15:00:00Z")
        val entries = board["entries"]
        assertThat(entries.items().map { it["nickname"].asString() }).containsExactly(b.nickname, a.nickname)
        assertThat(entries[1]["bestWave"].asInt()).isEqualTo(3)

        // 전체 랭킹에서는 지난주 30이 a의 최고
        val all = getJson("/ranking?period=ALL", a.token)["entries"]
        assertThat(all[0]["nickname"].asString()).isEqualTo(a.nickname)
        assertThat(all[0]["bestWave"].asInt()).isEqualTo(30)
    }

    @Test
    fun `상위 50명까지만 내려준다`() {
        repeat(52) { i -> insertRun(guest(), i + 1, LAST_MONTH) }
        val entries = getJson("/ranking", guest().token)["entries"]
        assertThat(entries.size()).isEqualTo(50)
        assertThat(entries[0]["bestWave"].asInt()).isEqualTo(52)
        assertThat(entries[49]["rank"].asInt()).isEqualTo(50)
    }

    @Test
    fun `내 순위와 참가자 수`() {
        val a = guest()
        val b = guest()
        val c = guest()
        insertRun(a, 9, LAST_MONTH)
        insertRun(b, 12, LAST_MONTH)
        insertRun(c, 12, LAST_MONTH, status = "SUSPECT")

        val me = getJson("/ranking/me", a.token)
        assertThat(me["rank"].asInt()).isEqualTo(2)
        assertThat(me["totalPlayers"].asInt()).isEqualTo(2)
        assertThat(me["bestWave"].asInt()).isEqualTo(9)
        assertThat(me["weaponCode"].asString()).isEqualTo("BASIC")

        // 의심 기록만 있는 사람과 기록이 없는 사람은 순위가 없다
        val suspectOnly = getJson("/ranking/me", c.token)
        assertThat(suspectOnly["rank"].isNull).isTrue()
        assertThat(suspectOnly["bestWave"].isNull).isTrue()
        assertThat(suspectOnly["totalPlayers"].asInt()).isEqualTo(2)

        // 이번 주에는 아무도 기록이 없다
        val weekly = getJson("/ranking/me?period=weekly", a.token)
        assertThat(weekly["rank"].isNull).isTrue()
        assertThat(weekly["totalPlayers"].asInt()).isEqualTo(0)
    }

    @Test
    fun `같은 웨이브를 여러 번 냈으면 처음 낸 기록의 무기가 대표`() {
        val a = guest()
        insertRun(a, 8, LAST_MONTH.plusSeconds(10), weapon = "SHOTGUN")
        insertRun(a, 8, LAST_MONTH, weapon = "RIFLE")
        insertRun(a, 6, LAST_MONTH.minusSeconds(10), weapon = "BASIC")
        val entries = getJson("/ranking", a.token)["entries"]
        assertThat(entries.size()).isEqualTo(1)
        assertThat(entries[0]["weaponCode"].asString()).isEqualTo("RIFLE")
    }

    @Test
    fun `50위 밖이어도 내 순위가 나온다`() {
        repeat(55) { i -> insertRun(guest(), 100 + i, LAST_MONTH) }
        val me = guest()
        insertRun(me, 1, LAST_MONTH)
        val mine = getJson("/ranking/me", me.token)
        assertThat(mine["rank"].asInt()).isEqualTo(56)
        assertThat(mine["totalPlayers"].asInt()).isEqualTo(56)
        assertThat(getJson("/ranking", me.token)["entries"].items().none { it["isMe"].asBoolean() }).isTrue()
    }

    @Test
    fun `탈퇴한 계정은 목록에서 빠진다`() {
        val gone = guest()
        val stay = guest()
        insertRun(gone, 20, LAST_MONTH)
        insertRun(stay, 10, LAST_MONTH)
        jdbc.sql("update users set deleted_at = now() where id = :id").param("id", gone.id).update()
        val entries = getJson("/ranking", stay.token)["entries"]
        assertThat(entries.items().map { it["nickname"].asString() }).containsExactly(stay.nickname)
    }

    @Test
    fun `기간 값이 틀리면 400, 로그인 없으면 401`() {
        val token = guest().token
        assertThat(getJson("/ranking?period=monthly", token, 400)["code"].asString()).isEqualTo("BAD_REQUEST")
        assertThat(getJson("/ranking/me?period=daily", token, 400)["code"].asString()).isEqualTo("BAD_REQUEST")
        assertThat(getJson("/ranking", null, 401)["code"].asString()).isEqualTo("UNAUTHORIZED")
        assertThat(getJson("/ranking/me", null, 401)["code"].asString()).isEqualTo("UNAUTHORIZED")
    }

    companion object {
        private val NOW: Instant = Instant.parse("2027-03-10T03:00:00Z")
        private val WEEK_START: Instant = Instant.parse("2027-03-07T15:00:00Z")
        private val LAST_MONTH: Instant = Instant.parse("2027-02-01T00:00:00Z")
    }
}
