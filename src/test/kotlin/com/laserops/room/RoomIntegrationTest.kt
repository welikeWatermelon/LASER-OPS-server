package com.laserops.room

import com.laserops.support.PostgresIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 1:1 대결방 만들기·코드 확인·입장·나가기를 실제 Redis로 확인한다 (docs/contracts/rooms.md) */
@SpringBootTest
@AutoConfigureMockMvc
class RoomIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val redis: StringRedisTemplate,
    @Autowired private val roomService: RoomService,
) : PostgresIntegrationTest() {

    private data class Guest(val id: UUID, val nickname: String, val token: String)

    private fun guest(): Guest {
        val body = jsonMapper.readTree(mockMvc.post("/auth/guest").andReturn().response.contentAsString)
        return Guest(
            UUID.fromString(body["user"]["id"].asString()),
            body["user"]["nickname"].asString(),
            body["tokens"]["accessToken"].asString(),
        )
    }

    private fun call(method: String, path: String, token: String?, body: String? = null): Pair<Int, JsonNode?> {
        val builder: org.springframework.test.web.servlet.MockHttpServletRequestDsl.() -> Unit = {
            if (token != null) header("Authorization", "Bearer $token")
            if (body != null) {
                contentType = MediaType.APPLICATION_JSON
                content = body
            }
        }
        val response = (if (method == "GET") mockMvc.get(path, dsl = builder) else mockMvc.post(path, dsl = builder))
            .andReturn().response
        val text = response.contentAsString
        return response.status to (if (text.isBlank()) null else jsonMapper.readTree(text))
    }

    private fun createDuel(host: Guest): JsonNode {
        val (status, body) = call("POST", "/rooms", host.token, """{"mode":"DUEL"}""")
        assertThat(status).isEqualTo(201)
        return body!!
    }

    private fun JsonNode.items(): List<JsonNode> = (0 until size()).map { get(it) }

    @Test
    fun `대결방을 만들면 4자리 코드와 공유 링크, 방장 한 명`() {
        val host = guest()
        val room = createDuel(host)
        val code = room["code"].asString()
        assertThat(code).matches("^[0-9]{4}$")
        assertThat(room["mode"].asString()).isEqualTo("DUEL")
        assertThat(room["state"].asString()).isEqualTo("WAITING")
        assertThat(room["maxPlayers"].asInt()).isEqualTo(2)
        assertThat(room["joinUrl"].asString()).isEqualTo("laserops://join/$code")
        assertThat(room["expiresAt"].asString()).isNotBlank()
        val players = room["players"].items()
        assertThat(players).hasSize(1)
        assertThat(players[0]["nickname"].asString()).isEqualTo(host.nickname)
        assertThat(players[0]["isHost"].asBoolean()).isTrue()
        assertThat(players[0]["isMe"].asBoolean()).isTrue()
        assertThat(players[0].has("userId")).isFalse()
        // Redis에 대기 시간(30분) 만료가 걸려 있다
        assertThat(redis.getExpire("room:$code")).isBetween(1L, 1800L)
    }

    @Test
    fun `코드로 확인하고 들어가면 두 명, 세 번째는 꽉 참`() {
        val host = guest()
        val code = createDuel(host)["code"].asString()
        val friend = guest()

        val (findStatus, found) = call("GET", "/rooms/$code", friend.token)
        assertThat(findStatus).isEqualTo(200)
        assertThat(found!!["players"].size()).isEqualTo(1)

        val (joinStatus, joined) = call("POST", "/rooms/$code/join", friend.token)
        assertThat(joinStatus).isEqualTo(200)
        val players = joined!!["players"].items()
        assertThat(players.map { it["nickname"].asString() }).containsExactly(host.nickname, friend.nickname)
        assertThat(players.map { it["isMe"].asBoolean() }).containsExactly(false, true)

        // 같은 사람이 다시 눌러도 그대로 성공
        assertThat(call("POST", "/rooms/$code/join", friend.token).first).isEqualTo(200)

        val (fullStatus, full) = call("POST", "/rooms/$code/join", guest().token)
        assertThat(fullStatus).isEqualTo(409)
        assertThat(full!!["code"].asString()).isEqualTo("ROOM_FULL")
    }

    @Test
    fun `마지막 자리에 동시에 들어와도 한 명만 들어간다`() {
        val code = createDuel(guest())["code"].asString()
        val challengers = List(6) { guest() }
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(challengers.size)
        val results = challengers.map { g ->
            pool.submit<Boolean> {
                start.await()
                roomService.join(code, g.id, g.nickname) is RoomResult.Ok
            }
        }
        start.countDown()
        val joined = results.count { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()
        assertThat(joined).isEqualTo(1)
        assertThat(roomService.findRoom(code)!!.players).hasSize(2)
    }

    @Test
    fun `없는 코드나 형식이 틀린 코드는 404`() {
        val token = guest().token
        val (status, body) = call("GET", "/rooms/abcd", token)
        assertThat(status).isEqualTo(404)
        assertThat(body!!["code"].asString()).isEqualTo("ROOM_NOT_FOUND")
        assertThat(call("POST", "/rooms/12345/join", token).first).isEqualTo(404)
        // 비어 있는 코드 하나를 찾아 확인
        val free = (0..9999).map { "%04d".format(it) }.first { redis.hasKey("room:$it") != true }
        assertThat(call("GET", "/rooms/$free", token).first).isEqualTo(404)
        assertThat(call("POST", "/rooms/$free/join", token).first).isEqualTo(404)
    }

    @Test
    fun `손님이 나가면 자리가 비고, 방장이 나가면 방이 닫힌다`() {
        val host = guest()
        val code = createDuel(host)["code"].asString()
        val friend = guest()
        call("POST", "/rooms/$code/join", friend.token)

        assertThat(call("POST", "/rooms/$code/leave", friend.token).first).isEqualTo(204)
        assertThat(call("GET", "/rooms/$code", host.token).second!!["players"].size()).isEqualTo(1)

        assertThat(call("POST", "/rooms/$code/leave", host.token).first).isEqualTo(204)
        assertThat(call("GET", "/rooms/$code", friend.token).first).isEqualTo(404)
        assertThat(redis.hasKey("user:${host.id}:room")).isFalse()
        // 없는 방에서 또 나가도 조용히 204
        assertThat(call("POST", "/rooms/$code/leave", host.token).first).isEqualTo(204)
    }

    @Test
    fun `방장이 새 방을 만들면 전에 만든 방은 닫힌다`() {
        val host = guest()
        val first = createDuel(host)["code"].asString()
        val second = createDuel(host)["code"].asString()
        assertThat(roomService.findRoom(first)?.takeIf { it.hostId == host.id }).isNull()
        assertThat(roomService.findRoom(second)!!.hostId).isEqualTo(host.id)
    }

    @Test
    fun `모르는 방 종류는 400, 로그인 없으면 401`() {
        val token = guest().token
        assertThat(call("POST", "/rooms", token, """{"mode":"TEAM"}""").first).isEqualTo(400)
        assertThat(call("POST", "/rooms", token, """{}""").first).isEqualTo(400)
        assertThat(call("POST", "/rooms", null, """{"mode":"DUEL"}""").first).isEqualTo(401)
        assertThat(call("GET", "/rooms/1234", null).first).isEqualTo(401)
    }
}
