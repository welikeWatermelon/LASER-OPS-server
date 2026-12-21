package com.laserops.match

import com.laserops.support.PostgresIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.StringRedisTemplate
import com.laserops.room.RoomStartedEvent
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.messaging.converter.JacksonJsonMessageConverter
import org.springframework.messaging.simp.stomp.StompFrameHandler
import org.springframework.messaging.simp.stomp.StompHeaders
import org.springframework.messaging.simp.stomp.StompSession
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.web.socket.WebSocketHttpHeaders
import org.springframework.web.socket.client.standard.StandardWebSocketClient
import org.springframework.web.socket.messaging.WebSocketStompClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.lang.reflect.Type
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 1:1 경기 전체를 실제 WebSocket으로: 둘 다 준비 → 시작 → 발사 → 서버가 명중 확정 → 판 끝 → 경기 끝 → 기록 저장.
 * 카운트다운·쉬는 시간은 짧게 줄인다. 기본 무기(v1)는 한 발 100 피해라 한 발에 한 판이 끝난다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestPropertySource(
    properties = ["laserops.match.countdown=100ms", "laserops.match.round-break=100ms", "laserops.match.reconnect-grace=4s"],
)
class MatchRealtimeIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val redis: StringRedisTemplate,
    @Autowired private val events: ApplicationEventPublisher,
) : PostgresIntegrationTest() {

    @LocalServerPort
    private var port: Int = 0

    private val sessions = mutableListOf<StompSession>()

    @AfterEach
    fun disconnect() {
        sessions.filter { it.isConnected }.forEach { it.disconnect() }
    }

    private data class Player(val id: UUID, val token: String) {
        lateinit var session: StompSession
        val match = LinkedBlockingQueue<JsonNode>()
        val room = LinkedBlockingQueue<JsonNode>()
        val errors = LinkedBlockingQueue<JsonNode>()
    }

    private fun guest(): Player {
        val body = jsonMapper.readTree(mockMvc.post("/auth/guest").andReturn().response.contentAsString)
        return Player(UUID.fromString(body["user"]["id"].asString()), body["tokens"]["accessToken"].asString())
    }

    private fun connect(p: Player) {
        val client = WebSocketStompClient(StandardWebSocketClient()).apply { messageConverter = JacksonJsonMessageConverter() }
        val headers = WebSocketHttpHeaders().apply { add("Authorization", "Bearer ${p.token}") }
        p.session = client.connectAsync("ws://localhost:$port/ws", headers, StompHeaders(), object : StompSessionHandlerAdapter() {})
            .get(5, TimeUnit.SECONDS)
        sessions += p.session
        p.session.listen("/user/queue/errors", p.errors)
        p.session.listen("/user/queue/match", p.match)
        p.session.listen("/user/queue/room", p.room)
    }

    private fun StompSession.listen(destination: String, queue: LinkedBlockingQueue<JsonNode>) {
        subscribe(
            destination,
            object : StompFrameHandler {
                override fun getPayloadType(headers: StompHeaders): Type = JsonNode::class.java
                override fun handleFrame(headers: StompHeaders, payload: Any?) {
                    queue.add(payload as JsonNode)
                }
            },
        )
    }

    private fun LinkedBlockingQueue<JsonNode>.await(type: String, seconds: Long = 5): JsonNode {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (true) {
            val left = deadline - System.nanoTime()
            check(left > 0) { "$type 메시지가 오지 않았습니다" }
            val next = poll(left, TimeUnit.NANOSECONDS) ?: continue
            if (next["type"].asString() == type) return next
        }
    }

    private fun startDuel(host: Player, friend: Player, settings: String? = null): Pair<String, String> {
        val code = jsonMapper.readTree(
            mockMvc.post("/rooms") {
                header("Authorization", "Bearer ${host.token}")
                contentType = MediaType.APPLICATION_JSON
                content = """{"mode":"DUEL"}"""
            }.andReturn().response.contentAsString,
        )["code"].asString()
        if (settings != null) {
            mockMvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/rooms/$code/settings")
                    .header("Authorization", "Bearer ${host.token}")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(settings),
            )
        }
        mockMvc.post("/rooms/$code/join") { header("Authorization", "Bearer ${friend.token}") }
        connect(host)
        connect(friend)
        // 구독이 등록된 뒤에 준비하도록, 지금 상태를 한 번 받고 시작한다
        listOf(host, friend).forEach { p ->
            p.session.listen("/app/rooms/$code/state", p.room)
            p.room.await("ROOM_STATE")
        }
        host.session.send("/app/rooms/$code/ready", mapOf("ready" to true, "weaponCode" to "BASIC"))
        friend.session.send("/app/rooms/$code/ready", mapOf("ready" to true, "weaponCode" to "BASIC"))
        val start = host.match.await("MATCH_START")
        friend.match.await("MATCH_START")
        return code to start["matchId"].asString()
    }

    private fun fire(p: Player, matchId: String, angle: Double = 1.5, at: Long = System.currentTimeMillis()) {
        p.session.send(
            "/app/matches/$matchId/fire",
            mapOf(
                "shotId" to UUID.randomUUID().toString(),
                "firedAt" to at,
                "weaponCode" to "BASIC",
                "measurement" to mapOf("angleDeg" to angle, "distanceM" to 4.2, "personDetected" to true),
            ),
        )
    }

    /** 판이 시작될 때까지 (카운트다운 끝) 기다린다 */
    private fun awaitRoundLive(p: Player): JsonNode {
        val round = p.match.await("ROUND_START")
        val wait = round["startsAt"].asLong() - System.currentTimeMillis() + 30
        if (wait > 0) Thread.sleep(wait)
        return round
    }

    @Test
    fun `둘 다 준비하면 시작하고, 서버가 확정한 명중으로 3판 2선승이 끝나 기록이 남는다`() {
        val host = guest()
        val friend = guest()
        val (code, matchId) = startDuel(host, friend, """{"wager":"설거지 일주일"}""")

        // 방 상태도 경기 중으로 바뀐다
        val playing = generateSequence { host.room.poll(5, TimeUnit.SECONDS) }
            .first { it["type"].asString() == "ROOM_STATE" && it["room"]["state"].asString() == "PLAYING" }
        assertThat(playing["room"]["matchId"].asString()).isEqualTo(matchId)

        repeat(2) {
            awaitRoundLive(host)
            friend.match.await("ROUND_START")
            fire(host, matchId)
            val hitForFriend = friend.match.await("HIT")
            assertThat(hitForFriend["target"].asString()).isEqualTo("ME")
            assertThat(hitForFriend["remainingHp"].asInt()).isEqualTo(0)
            val roundEnd = host.match.await("ROUND_END")
            assertThat(roundEnd["winner"].asString()).isEqualTo("ME")
        }

        val end = host.match.await("MATCH_END")
        assertThat(end["winner"].asString()).isEqualTo("ME")
        assertThat(end["score"]["me"].asInt()).isEqualTo(2)
        assertThat(end["wager"].asString()).isEqualTo("설거지 일주일")
        assertThat(friend.match.await("MATCH_END")["winner"].asString()).isEqualTo("OPPONENT")

        // 방은 끝남 상태로 바뀌고, 기록이 저장된다
        val finished = generateSequence { host.room.poll(5, TimeUnit.SECONDS) }
            .first { it["type"].asString() == "ROOM_STATE" && it["room"]["state"].asString() == "FINISHED" }
        assertThat(finished["room"]["matchId"].asString()).isEqualTo(matchId)

        val saved = jdbc.sql("select winner_user_id, wager_text, end_reason, room_code from matches where id = :id")
            .param("id", UUID.fromString(matchId))
            .query { rs, _ -> listOf(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)) }
            .single()
        assertThat(saved).containsExactly(host.id.toString(), "설거지 일주일", "KO", code)
        val hostRow = jdbc.sql("select score, hits, shots from match_players where match_id = :id and user_id = :u")
            .param("id", UUID.fromString(matchId)).param("u", host.id)
            .query { rs, _ -> listOf(rs.getInt(1), rs.getInt(2), rs.getInt(3)) }
            .single()
        assertThat(hostRow).containsExactly(2, 2, 2)
    }

    @Test
    fun `빗나간 발사는 HIT 없이 지나가고, 경기 밖 사람의 발사는 오류`() {
        val host = guest()
        val friend = guest()
        val (_, matchId) = startDuel(host, friend)
        awaitRoundLive(host)

        fire(host, matchId, angle = 30.0)
        Thread.sleep(300)
        assertThat(friend.match.filter { it["type"].asString() == "HIT" }).isEmpty()

        val outsider = guest()
        connect(outsider)
        fire(outsider, matchId)
        assertThat(outsider.match.await("SHOT_REJECTED")["reason"].asString()).isEqualTo("NOT_A_PLAYER")

        outsider.session.send("/app/matches/$matchId/fire", mapOf("shotId" to "nope"))
        assertThat(outsider.errors.await("ERROR")["code"].asString()).isEqualTo("BAD_REQUEST")
    }

    @Test
    fun `경기 중에 나가면 상대가 이긴다`() {
        val host = guest()
        val friend = guest()
        val (code, _) = startDuel(host, friend)
        awaitRoundLive(host)

        mockMvc.post("/rooms/$code/leave") { header("Authorization", "Bearer ${friend.token}") }
        val end = host.match.await("MATCH_END")
        assertThat(end["winner"].asString()).isEqualTo("ME")
        assertThat(end["reason"].asString()).isEqualTo("FORFEIT")
    }

    @Test
    fun `방장이 경기 중에 나가면 방은 닫히고 손님이 이긴다`() {
        val host = guest()
        val friend = guest()
        val (code, _) = startDuel(host, friend)
        awaitRoundLive(friend)

        mockMvc.post("/rooms/$code/leave") { header("Authorization", "Bearer ${host.token}") }
        val end = friend.match.await("MATCH_END")
        assertThat(end["winner"].asString()).isEqualTo("ME")
        assertThat(end["reason"].asString()).isEqualTo("FORFEIT")
        friend.room.await("ROOM_CLOSED")
    }

    @Test
    fun `시작 직후 경기를 열 수 없으면 방은 대기로 돌아가고 준비가 풀린다`() {
        val host = guest()
        val code = jsonMapper.readTree(
            mockMvc.post("/rooms") {
                header("Authorization", "Bearer ${host.token}")
                contentType = MediaType.APPLICATION_JSON
                content = """{"mode":"DUEL"}"""
            }.andReturn().response.contentAsString,
        )["code"].asString()
        // 시작 처리(TRY_START)와 경기 열기 사이에 상대가 나간 상황: 방은 PLAYING인데 한 명뿐
        val matchId = UUID.randomUUID()
        redis.opsForHash<String, String>().putAll("room:$code", mapOf("state" to "PLAYING", "matchId" to matchId.toString()))
        connect(host)
        host.session.listen("/app/rooms/$code/state", host.room)
        host.room.await("ROOM_STATE")

        events.publishEvent(RoomStartedEvent(code, matchId))

        val back = generateSequence { host.room.poll(5, TimeUnit.SECONDS) }
            .first { it["type"].asString() == "ROOM_STATE" && it["room"]["state"].asString() == "WAITING" }
        assertThat(back["room"]["matchId"].isNull).isTrue()
        assertThat(host.match).isEmpty()
    }

    @Test
    fun `연결이 끊겼다 다시 붙으면 지금 경기 상태를 받고 상대에게도 알려진다`() {
        val host = guest()
        val friend = guest()
        val (_, matchId) = startDuel(host, friend)
        awaitRoundLive(host)

        friend.session.disconnect()
        assertThat(host.match.await("OPPONENT_DISCONNECTED")["graceMs"].asLong()).isEqualTo(4000)

        connect(friend)
        val state = LinkedBlockingQueue<JsonNode>()
        friend.session.listen("/app/matches/$matchId/state", state)
        val snapshot = state.await("MATCH_STATE")
        assertThat(snapshot["phase"].asString()).isEqualTo("LIVE")
        assertThat(snapshot["round"].asInt()).isEqualTo(1)
        assertThat(snapshot["hp"]["me"].asInt()).isEqualTo(100)
        host.match.await("OPPONENT_RECONNECTED")

        // 다시 붙은 뒤에도 발사가 판정된다
        fire(friend, matchId)
        assertThat(host.match.await("HIT")["target"].asString()).isEqualTo("ME")
    }

    @Test
    fun `정해진 시간 안에 안 돌아오면 그 판은 진다`() {
        val host = guest()
        val friend = guest()
        val (_, matchId) = startDuel(host, friend)
        awaitRoundLive(host)

        friend.session.disconnect()
        val end = host.match.await("ROUND_END", seconds = 10)
        assertThat(end["winner"].asString()).isEqualTo("ME")
        assertThat(end["reason"].asString()).isEqualTo("DISCONNECT")

        // 경기에 안 나온 사람은 경기 상태를 구독할 수 없다
        val outsider = guest()
        connect(outsider)
        outsider.session.listen("/app/matches/$matchId/state", LinkedBlockingQueue())
        assertThat(outsider.errors.await("ERROR")["code"].asString()).isEqualTo("FORBIDDEN")
    }

    @Test
    fun `끝난 경기의 상태를 구독하면 MATCH_NOT_FOUND가 답으로 온다`() {
        val host = guest()
        val friend = guest()
        val (code, matchId) = startDuel(host, friend)
        awaitRoundLive(host)
        mockMvc.post("/rooms/$code/leave") { header("Authorization", "Bearer ${friend.token}") }
        host.match.await("MATCH_END")

        val reply = LinkedBlockingQueue<JsonNode>()
        host.session.listen("/app/matches/$matchId/state", reply)
        val error = reply.await("ERROR")
        assertThat(error["code"].asString()).isEqualTo("MATCH_NOT_FOUND")
    }

    @Test
    fun `경기가 끝나면 둘의 전적과 공유 링크가 오고, 복수전을 하면 전적이 쌓인다`() {
        val host = guest()
        val friend = guest()
        val (code, firstMatch) = startDuel(host, friend, """{"bestOf":1,"wager":"설거지 <b>일주일</b>"}""")
        awaitRoundLive(host)
        fire(host, firstMatch)
        assertThat(host.match.await("MATCH_END")["winner"].asString()).isEqualTo("ME")
        val saved = host.match.await("MATCH_SAVED")
        assertThat(saved["headToHead"]["wins"].asInt()).isEqualTo(1)
        val shareUrl = saved["shareUrl"].asString()
        assertThat(friend.match.await("MATCH_SAVED")["headToHead"]["losses"].asInt()).isEqualTo(1)

        // 결과 다시 보기: 경기에 나온 사람만
        val view = jsonMapper.readTree(
            mockMvc.get("/matches/$firstMatch") { header("Authorization", "Bearer ${friend.token}") }.andReturn().response.contentAsString,
        )
        assertThat(view["winner"].asString()).isEqualTo("OPPONENT")
        assertThat(view["me"]["roundsWon"].asInt()).isEqualTo(0)
        assertThat(view["opponent"]["hits"].asInt()).isEqualTo(1)
        assertThat(view["shareUrl"].asString()).isEqualTo(shareUrl)
        assertThat(mockMvc.get("/matches/$firstMatch") { header("Authorization", "Bearer ${guest().token}") }.andReturn().response.status).isEqualTo(404)

        // 공유 페이지: 로그인 없이, 내기 내용은 HTML로 해석되지 않게
        val page = mockMvc.get(java.net.URI.create(shareUrl).path) { header("User-Agent", "Mozilla/5.0 (iPhone)") }.andReturn().response
        assertThat(page.status).isEqualTo(200)
        assertThat(page.getHeader("Content-Security-Policy")).contains("default-src 'none'")
        assertThat(page.getHeader("X-Content-Type-Options")).isEqualTo("nosniff")
        assertThat(page.contentAsString).contains("1 : 0").contains("og:title").contains("&lt;b&gt;").doesNotContain("<b>일주일")
        assertThat(mockMvc.get("/s/zzzzzzzz").andReturn().response.status).isEqualTo(404)

        // 복수전: 같은 방이 대기로 돌아가고 준비가 풀린다
        val finished = generateSequence { host.room.poll(5, TimeUnit.SECONDS) }
            .first { it["type"].asString() == "ROOM_STATE" && it["room"]["state"].asString() == "FINISHED" }
        assertThat(finished).isNotNull()
        val rematch = mockMvc.post("/rooms/$code/rematch") { header("Authorization", "Bearer ${friend.token}") }.andReturn().response
        assertThat(rematch.status).isEqualTo(200)
        val waiting = jsonMapper.readTree(rematch.contentAsString)
        assertThat(waiting["state"].asString()).isEqualTo("WAITING")
        assertThat(waiting["players"].size()).isEqualTo(2)
        assertThat((0 until 2).map { waiting["players"][it]["ready"].asBoolean() }).containsOnly(false)
        assertThat(waiting["settings"]["bestOf"].asInt()).isEqualTo(1)
        // 상대도 거의 같이 눌렀다: 이미 대기로 돌아갔으니 그대로 성공
        val again = mockMvc.post("/rooms/$code/rematch") { header("Authorization", "Bearer ${host.token}") }.andReturn().response
        assertThat(again.status).isEqualTo(200)
        assertThat(jsonMapper.readTree(again.contentAsString)["version"].asLong()).isEqualTo(waiting["version"].asLong())
        // 방에 없는 사람은 403
        assertThat(mockMvc.post("/rooms/$code/rematch") { header("Authorization", "Bearer ${guest().token}") }.andReturn().response.status).isEqualTo(403)

        host.session.send("/app/rooms/$code/ready", mapOf("ready" to true, "weaponCode" to "BASIC"))
        friend.session.send("/app/rooms/$code/ready", mapOf("ready" to true, "weaponCode" to "BASIC"))
        val second = host.match.await("MATCH_START")["matchId"].asString()
        assertThat(second).isNotEqualTo(firstMatch)
        awaitRoundLive(friend)
        fire(friend, second)
        friend.match.await("MATCH_END")
        val record = friend.match.await("MATCH_SAVED")["headToHead"]
        assertThat(listOf(record["wins"].asInt(), record["losses"].asInt(), record["draws"].asInt())).containsExactly(1, 1, 0)
    }
}
