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
import org.springframework.test.web.servlet.patch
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
        val response = when (method) {
            "GET" -> mockMvc.get(path, dsl = builder)
            "PATCH" -> mockMvc.patch(path, dsl = builder)
            else -> mockMvc.post(path, dsl = builder)
        }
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
        val free = generateSequence { "%04d".format((0..9999).random()) }.first { redis.hasKey("room:$it") != true }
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
    fun `한 사람은 방 하나에만 들어갈 수 있다`() {
        val roomA = createDuel(guest())["code"].asString()
        val roomB = createDuel(guest())["code"].asString()
        val wanderer = guest()
        assertThat(call("POST", "/rooms/$roomA/join", wanderer.token).first).isEqualTo(200)

        val (status, body) = call("POST", "/rooms/$roomB/join", wanderer.token)
        assertThat(status).isEqualTo(409)
        assertThat(body!!["code"].asString()).isEqualTo("ALREADY_IN_OTHER_ROOM")

        // A에서 나오면 B에 들어갈 수 있다
        call("POST", "/rooms/$roomA/leave", wanderer.token)
        assertThat(call("POST", "/rooms/$roomB/join", wanderer.token).first).isEqualTo(200)
    }

    @Test
    fun `손님이 방을 만들면 있던 방에서 나온다`() {
        val host = guest()
        val code = createDuel(host)["code"].asString()
        val friend = guest()
        call("POST", "/rooms/$code/join", friend.token)

        createDuel(friend)
        assertThat(roomService.findRoom(code)!!.players.map { it.userId }).containsExactly(host.id)
    }

    @Test
    fun `방장이 나가서 닫힌 방에 있던 손님은 바로 다른 방에 들어갈 수 있다`() {
        val host = guest()
        val code = createDuel(host)["code"].asString()
        val friend = guest()
        call("POST", "/rooms/$code/join", friend.token)
        call("POST", "/rooms/$code/leave", host.token)
        assertThat(redis.hasKey("user:${friend.id}:room")).isFalse()

        val other = createDuel(guest())["code"].asString()
        assertThat(call("POST", "/rooms/$other/join", friend.token).first).isEqualTo(200)
    }

    @Test
    fun `들어오면 만료가 다시 30분으로 늘고, 만료된 방은 404`() {
        val host = guest()
        val code = createDuel(host)["code"].asString()
        redis.expire("room:$code", java.time.Duration.ofSeconds(60))
        redis.expire("room:$code:players", java.time.Duration.ofSeconds(60))

        val friend = guest()
        call("POST", "/rooms/$code/join", friend.token)
        assertThat(redis.getExpire("room:$code")).isGreaterThan(1700L)
        assertThat(redis.getExpire("user:${host.id}:room")).isGreaterThan(1700L)
        assertThat(redis.getExpire("user:${friend.id}:room")).isGreaterThan(1700L)

        redis.delete(listOf("room:$code", "room:$code:players")) // 만료와 같은 상태
        assertThat(call("GET", "/rooms/$code", friend.token).first).isEqualTo(404)
        assertThat(call("POST", "/rooms/$code/join", guest().token).first).isEqualTo(404)
    }

    @Test
    fun `같은 사람이 방 만들기를 동시에 여러 번 눌러도 방은 하나만 남고 500이 없다`() {
        repeat(50) {
            val host = guest()
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(4)
            val calls = List(4) {
                pool.submit<Room> {
                    start.await()
                    roomService.create(RoomMode.DUEL, host.id, host.nickname)
                }
            }
            start.countDown()
            calls.forEach { it.get(10, TimeUnit.SECONDS) } // 예외가 나면 여기서 실패
            pool.shutdown()

            val live = redis.keys("room:????").count { key ->
                redis.opsForHash<String, String>().get(key, "host") == host.id.toString()
            }
            assertThat(live).isEqualTo(1)
        }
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

    @Test
    fun `새 방의 대결 규칙은 기본값 (내기 없음, 3판 2선승, 90초, 스탯 통일 끔)`() {
        val settings = createDuel(guest())["settings"]
        assertThat(settings["wager"].asString()).isEmpty()
        assertThat(settings["bestOf"].asInt()).isEqualTo(3)
        assertThat(settings["roundSeconds"].asInt()).isEqualTo(90)
        assertThat(settings["evenFooting"].asBoolean()).isFalse()
    }

    @Test
    fun `방장은 보낸 항목만 바꾸고, 들어온 사람도 바뀐 규칙을 본다`() {
        val host = guest()
        val code = createDuel(host)["code"].asString()
        val friend = guest()
        call("POST", "/rooms/$code/join", friend.token)

        val (status, room) = call("PATCH", "/rooms/$code/settings", host.token, """{"wager":"  설거지\n일주일  ","evenFooting":true}""")
        assertThat(status).isEqualTo(200)
        assertThat(room!!["settings"]["wager"].asString()).isEqualTo("설거지 일주일")
        assertThat(room["settings"]["evenFooting"].asBoolean()).isTrue()
        assertThat(room["settings"]["bestOf"].asInt()).isEqualTo(3)

        call("PATCH", "/rooms/$code/settings", host.token, """{"bestOf":5,"roundSeconds":60}""")
        val seen = call("GET", "/rooms/$code", friend.token).second!!["settings"]
        assertThat(seen["wager"].asString()).isEqualTo("설거지 일주일")
        assertThat(seen["bestOf"].asInt()).isEqualTo(5)
        assertThat(seen["roundSeconds"].asInt()).isEqualTo(60)
        assertThat(seen["evenFooting"].asBoolean()).isTrue()

        // 빈 문자열로 내기를 지운다
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"wager":""}""").second!!["settings"]["wager"].asString()).isEmpty()
    }

    @Test
    fun `방장이 아니면 403, 허용 밖 값은 400, 없는 방은 404`() {
        val host = guest()
        val code = createDuel(host)["code"].asString()
        val friend = guest()
        call("POST", "/rooms/$code/join", friend.token)

        val (forbidden, body) = call("PATCH", "/rooms/$code/settings", friend.token, """{"wager":"내가 정함"}""")
        assertThat(forbidden).isEqualTo(403)
        assertThat(body!!["code"].asString()).isEqualTo("NOT_HOST")

        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"bestOf":2}""").first).isEqualTo(400)
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"roundSeconds":30}""").first).isEqualTo(400)
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"wager":"${"가".repeat(41)}"}""").first).isEqualTo(400)
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"wager":"${"가".repeat(40)}"}""").first).isEqualTo(200)
        // 이모지 묶음·국기도 한 글자로 센다
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"wager":"${"👨‍👩‍👧".repeat(40)}"}""").first).isEqualTo(200)
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"wager":"${"🇰🇷".repeat(40)}"}""").first).isEqualTo(200)
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"wager":"${"🇰🇷".repeat(41)}"}""").first).isEqualTo(400)
        // 맞는 값과 틀린 값을 섞으면 아무것도 안 바뀐다
        call("PATCH", "/rooms/$code/settings", host.token, """{"wager":""}""")
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"wager":"x","bestOf":2}""").first).isEqualTo(400)
        assertThat(call("GET", "/rooms/$code", host.token).second!!["settings"]["wager"].asString()).isEmpty()
        // 타입이 틀리면 400 (문자열 "3"을 숫자로 바꿔 받지 않는다)
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"bestOf":"3"}""").first).isEqualTo(400)
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"evenFooting":1}""").first).isEqualTo(400)
        // 짝이 없는 서로게이트
        assertThat(call("PATCH", "/rooms/$code/settings", host.token, """{"wager":"a\ud800b"}""").first).isEqualTo(400)
        // 방에 없는 사람도 403
        assertThat(call("PATCH", "/rooms/$code/settings", guest().token, "{}").first).isEqualTo(403)
        // 바뀌지 않았는지
        assertThat(call("GET", "/rooms/$code", host.token).second!!["settings"]["bestOf"].asInt()).isEqualTo(3)

        assertThat(call("PATCH", "/rooms/abcd/settings", host.token, "{}").first).isEqualTo(404)
        // 닫힌 방: 404이고 키가 다시 생기지 않는다
        val closedHost = guest()
        val closedRoom = createDuel(closedHost)["code"].asString()
        call("POST", "/rooms/$closedRoom/leave", closedHost.token)
        assertThat(call("PATCH", "/rooms/$closedRoom/settings", closedHost.token, """{"bestOf":5}""").first).isEqualTo(404)
        assertThat(redis.hasKey("room:$closedRoom")).isFalse()
        assertThat(call("PATCH", "/rooms/$code/settings", null, "{}").first).isEqualTo(401)
    }

    @Test
    fun `내기 내용의 보이지 않는 문자와 유니코드 줄바꿈·공백을 정리한다`() {
        val host = guest()
        val code = createDuel(host)["code"].asString()
        // U+2028 줄 구분자, U+3000 전각 공백, NBSP, ZWSP(U+200B), RTL override(U+202E)
        val raw = "설거지\u2028\u3000\u3000일주일\u00A0\u00A0확정\u200B\u202E"
        val wager = jsonMapper.writeValueAsString(mapOf("wager" to raw))
        val saved = call("PATCH", "/rooms/$code/settings", host.token, wager).second!!["settings"]["wager"].asString()
        assertThat(saved).isEqualTo("설거지 일주일 확정")
    }

    @Test
    fun `방장이 다른 항목을 동시에 바꿔도 둘 다 남는다`() {
        repeat(20) {
            val host = guest()
            val code = createDuel(host)["code"].asString()
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            val a = pool.submit { start.await(); roomService.updateSettings(code, host.id, DuelSettingsChange(wager = "W")) }
            val b = pool.submit { start.await(); roomService.updateSettings(code, host.id, DuelSettingsChange(bestOf = 5)) }
            start.countDown()
            a.get(10, TimeUnit.SECONDS)
            b.get(10, TimeUnit.SECONDS)
            pool.shutdown()
            val settings = roomService.findRoom(code)!!.settings
            assertThat(settings.wager).isEqualTo("W")
            assertThat(settings.bestOf).isEqualTo(5)
        }
    }

    @Test
    fun `규칙을 바꿔도 방 만료 시간은 그대로`() {
        val host = guest()
        val code = createDuel(host)["code"].asString()
        redis.expire("room:$code", java.time.Duration.ofSeconds(100))
        call("PATCH", "/rooms/$code/settings", host.token, """{"evenFooting":true}""")
        assertThat(redis.getExpire("room:$code")).isBetween(1L, 100L)
    }

    @Test
    fun `끝난 방에서 다른 방으로 옮겨 간 사람은 복수전에서 빠지고, 그 사람은 복수전을 누를 수 없다`() {
        val host = guest()
        val friend = guest()
        val code = createDuel(host)["code"].asString()
        assertThat(call("POST", "/rooms/$code/join", friend.token).first).isEqualTo(200)
        // 경기가 끝났다 (결과 화면)
        redis.opsForHash<String, String>().put("room:$code", "state", "FINISHED")
        redis.opsForHash<String, String>().put("room:$code", "matchId", UUID.randomUUID().toString())

        // 친구는 결과 화면에서 바로 다른 방으로 갔다
        val other = guest()
        val otherCode = createDuel(other)["code"].asString()
        assertThat(call("POST", "/rooms/$otherCode/join", friend.token).first).isEqualTo(200)

        assertThat(call("POST", "/rooms/$code/rematch", friend.token).first).isEqualTo(403)
        val (status, room) = call("POST", "/rooms/$code/rematch", host.token)
        assertThat(status).isEqualTo(200)
        assertThat(room!!["state"].asString()).isEqualTo("WAITING")
        assertThat(room["players"].items().map { it["nickname"].asString() }).containsExactly(host.nickname)
        // 친구가 있는 방은 그대로
        assertThat(redis.opsForValue().get("user:${friend.id}:room")).isEqualTo(otherCode)
        assertThat(call("GET", "/rooms/$otherCode", friend.token).second!!["players"].size()).isEqualTo(2)
    }

    @Test
    fun `방장이 다른 방으로 옮겨 갔으면 복수전을 누른 사람이 방장이 된다`() {
        val host = guest()
        val friend = guest()
        val code = createDuel(host)["code"].asString()
        call("POST", "/rooms/$code/join", friend.token)
        redis.opsForHash<String, String>().put("room:$code", "state", "FINISHED")
        val other = guest()
        val otherCode = createDuel(other)["code"].asString()
        assertThat(call("POST", "/rooms/$otherCode/join", host.token).first).isEqualTo(200)

        val (status, room) = call("POST", "/rooms/$code/rematch", friend.token)
        assertThat(status).isEqualTo(200)
        val players = room!!["players"].items()
        assertThat(players.map { it["nickname"].asString() }).containsExactly(friend.nickname)
        assertThat(players[0]["isHost"].asBoolean()).isTrue()
    }
}
