package com.laserops.room

import com.laserops.support.PostgresIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.http.MediaType
import org.springframework.messaging.converter.JacksonJsonMessageConverter
import org.springframework.messaging.simp.stomp.StompFrameHandler
import org.springframework.messaging.simp.stomp.StompHeaders
import org.springframework.messaging.simp.stomp.StompSession
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.patch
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

/** WebSocket(STOMP) 대기실: 연결 인증, 구독 권한, ROOM_STATE, READY (docs/contracts/realtime.md) */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class RoomRealtimeIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val jdbc: JdbcClient,
) : PostgresIntegrationTest() {

    @LocalServerPort
    private var port: Int = 0

    private val sessions = mutableListOf<StompSession>()

    @AfterEach
    fun disconnect() {
        sessions.filter { it.isConnected }.forEach { it.disconnect() }
    }

    private data class Guest(val id: UUID, val nickname: String, val token: String)

    private fun guest(): Guest {
        val body = jsonMapper.readTree(mockMvc.post("/auth/guest").andReturn().response.contentAsString)
        return Guest(
            UUID.fromString(body["user"]["id"].asString()),
            body["user"]["nickname"].asString(),
            body["tokens"]["accessToken"].asString(),
        )
    }

    private fun createDuel(host: Guest): String =
        jsonMapper.readTree(
            mockMvc.post("/rooms") {
                header("Authorization", "Bearer ${host.token}")
                contentType = MediaType.APPLICATION_JSON
                content = """{"mode":"DUEL"}"""
            }.andReturn().response.contentAsString,
        )["code"].asString()

    private fun join(code: String, g: Guest) =
        mockMvc.post("/rooms/$code/join") { header("Authorization", "Bearer ${g.token}") }.andReturn().response.status

    private fun connect(token: String?): StompSession {
        val client = WebSocketStompClient(StandardWebSocketClient()).apply {
            messageConverter = JacksonJsonMessageConverter()
        }
        val handshakeHeaders = WebSocketHttpHeaders().apply { if (token != null) add("Authorization", "Bearer $token") }
        val session = client.connectAsync("ws://localhost:$port/ws", handshakeHeaders, StompHeaders(), object : StompSessionHandlerAdapter() {})
            .get(5, TimeUnit.SECONDS)
        sessions += session
        return session
    }

    private fun StompSession.listen(destination: String): LinkedBlockingQueue<JsonNode> {
        val queue = LinkedBlockingQueue<JsonNode>()
        subscribe(
            destination,
            object : StompFrameHandler {
                override fun getPayloadType(headers: StompHeaders): Type = JsonNode::class.java
                override fun handleFrame(headers: StompHeaders, payload: Any?) {
                    queue.add(payload as JsonNode)
                }
            },
        )
        return queue
    }

    /** 방 변경(나에게 오는 큐)을 구독하고, 이어서 지금 상태를 한 번 받는다 (계약의 순서) */
    private fun StompSession.watchRoom(code: String): LinkedBlockingQueue<JsonNode> {
        val queue = listen("/user/queue/room")
        subscribe(
            "/app/rooms/$code/state",
            object : StompFrameHandler {
                override fun getPayloadType(headers: StompHeaders): Type = JsonNode::class.java
                override fun handleFrame(headers: StompHeaders, payload: Any?) {
                    queue.add(payload as JsonNode)
                }
            },
        )
        return queue
    }

    /** 조건에 맞는 메시지가 올 때까지 기다린다 (그 전 메시지는 버린다) */
    private fun LinkedBlockingQueue<JsonNode>.await(seconds: Long = 5, match: (JsonNode) -> Boolean): JsonNode {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (true) {
            val left = deadline - System.nanoTime()
            check(left > 0) { "기다린 메시지가 오지 않았습니다" }
            val next = poll(left, TimeUnit.NANOSECONDS) ?: continue
            if (match(next)) return next
        }
    }

    private fun JsonNode.players(): List<JsonNode> = (0 until this["room"]["players"].size()).map { this["room"]["players"][it] }

    @Test
    fun `토큰 없이 또는 틀린 토큰으로는 연결되지 않는다 (HTTP 단계에서 바로 거절)`() {
        assertThatThrownBy { connect(null) }.isInstanceOf(Exception::class.java)
        assertThatThrownBy { connect("not-a-jwt") }.isInstanceOf(Exception::class.java)
    }

    @Test
    fun `방 사람이 구독하면 현재 상태를 받고, 상대가 들어오면 다시 받는다`() {
        val host = guest()
        val code = createDuel(host)
        val hostEvents = connect(host.token).watchRoom(code)

        val first = hostEvents.await { it["type"].asString() == "ROOM_STATE" }
        assertThat(first.players().map { it["nickname"].asString() }).containsExactly(host.nickname)

        val friend = guest()
        assertThat(join(code, friend)).isEqualTo(200)
        val second = hostEvents.await { it["type"].asString() == "ROOM_STATE" && it["room"]["players"].size() == 2 }
        assertThat(second.players()[1]["nickname"].asString()).isEqualTo(friend.nickname)
        assertThat(second.players()[1]["isMe"].asBoolean()).isFalse()
        assertThat(second.players()[0]["isMe"].asBoolean()).isTrue()
        assertThat(second.players()[1].has("userId")).isFalse()
        assertThat(second.players()[1]["ready"].asBoolean()).isFalse()
        assertThat(second["room"]["version"].asLong()).isGreaterThan(first["room"]["version"].asLong())
    }

    @Test
    fun `방에 없는 사람은 방을 구독할 수 없고, 이유는 나에게만 온다`() {
        val code = createDuel(guest())
        val stranger = connect(guest().token)
        val errors = stranger.listen("/user/queue/errors")
        val events = stranger.watchRoom(code)

        val error = errors.await { true }
        assertThat(error["code"].asString()).isEqualTo("FORBIDDEN")
        Thread.sleep(300)
        assertThat(events).isEmpty()
        assertThat(stranger.isConnected).isTrue()
        // 다른 주소도 막는다 (방 주소를 모두가 구독하는 방식은 없다)
        stranger.listen("/topic/rooms/$code")
        assertThat(errors.await { true }["code"].asString()).isEqualTo("FORBIDDEN")
    }

    @Test
    fun `READY를 보내면 방 전체에 준비 상태가 가고, 규칙이 바뀌면 준비가 풀린다`() {
        val host = guest()
        val code = createDuel(host)
        val friend = guest()
        join(code, friend)

        val hostEvents = connect(host.token).watchRoom(code)
        hostEvents.await { it["type"].asString() == "ROOM_STATE" } // 지금 상태가 오면 구독이 끝난 것
        val friendSession = connect(friend.token)
        val friendErrors = friendSession.listen("/user/queue/errors")
        val friendEvents = friendSession.watchRoom(code)
        friendEvents.await { it["type"].asString() == "ROOM_STATE" }

        friendSession.send("/app/rooms/$code/ready", mapOf("ready" to true, "weaponCode" to "BASIC"))
        val ready = runCatching {
            hostEvents.await { msg -> msg["type"].asString() == "ROOM_STATE" && msg.players().any { it["ready"].asBoolean() } }
        }.getOrElse { throw IllegalStateException("준비 상태가 오지 않았습니다. 받은 오류: ${friendErrors.toList()}", it) }
        val friendRow = ready.players().first { it["nickname"].asString() == friend.nickname }
        assertThat(friendRow["weaponCode"].asString()).isEqualTo("BASIC")

        mockMvc.patch("/rooms/$code/settings") {
            header("Authorization", "Bearer ${host.token}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"wager":"설거지"}"""
        }
        val reset = hostEvents.await { it["type"].asString() == "ROOM_STATE" && it["room"]["settings"]["wager"].asString() == "설거지" }
        assertThat(reset.players().none { it["ready"].asBoolean() }).isTrue()
    }

    @Test
    fun `없는 무기로 준비하면 나에게만 ERROR`() {
        val host = guest()
        val code = createDuel(host)
        val session = connect(host.token)
        val errors = session.listen("/user/queue/errors")
        session.watchRoom(code).await { it["type"].asString() == "ROOM_STATE" }

        session.send("/app/rooms/$code/ready", mapOf("ready" to true, "weaponCode" to "RAILGUN"))
        val error = errors.await { true }
        assertThat(error["type"].asString()).isEqualTo("ERROR")
        assertThat(error["code"].asString()).isEqualTo("UNKNOWN_WEAPON")
    }

    @Test
    fun `방장이 나가면 남은 사람에게 ROOM_CLOSED`() {
        val host = guest()
        val code = createDuel(host)
        val friend = guest()
        join(code, friend)
        val friendEvents = connect(friend.token).watchRoom(code)
        friendEvents.await { it["type"].asString() == "ROOM_STATE" }

        mockMvc.post("/rooms/$code/leave") { header("Authorization", "Bearer ${host.token}") }
        val closed = friendEvents.await { it["type"].asString() == "ROOM_CLOSED" }
        assertThat(closed["code"].asString()).isEqualTo(code)
    }

    @Test
    fun `탈퇴한 계정은 연결되지 않는다`() {
        val gone = guest()
        jdbc.sql("update users set deleted_at = now() where id = :id").param("id", gone.id).update()
        assertThatThrownBy { connect(gone.token) }.isInstanceOf(Exception::class.java)
    }

    @Test
    fun `앱은 서버 쪽 주소로 직접 보낼 수 없다 (가짜 방 상태·오류를 뿌리지 못함)`() {
        val host = guest()
        val code = createDuel(host)
        val hostSession = connect(host.token)
        val hostErrors = hostSession.listen("/user/queue/errors")
        val hostEvents = hostSession.watchRoom(code)
        hostEvents.await { it["type"].asString() == "ROOM_STATE" }

        val attacker = connect(guest().token)
        val fake = mapOf("type" to "ROOM_CLOSED", "code" to code)
        attacker.send("/user/${host.id}/queue/room", fake)
        attacker.send("/user/${host.id}/queue/errors", mapOf("type" to "ERROR", "code" to "FAKE", "message" to "x"))
        attacker.send("/topic/rooms/$code", fake)
        attacker.send("/queue/room", fake)

        Thread.sleep(500)
        assertThat(hostEvents).isEmpty()
        assertThat(hostErrors).isEmpty()
    }

    @Test
    fun `방에서 나간 사람은 마지막 상태 한 번 뒤로는 받지 않는다`() {
        val host = guest()
        val code = createDuel(host)
        val friend = guest()
        join(code, friend)
        val friendEvents = connect(friend.token).watchRoom(code)
        friendEvents.await { it["type"].asString() == "ROOM_STATE" }

        mockMvc.post("/rooms/$code/leave") { header("Authorization", "Bearer ${friend.token}") }
        val last = friendEvents.await { it["type"].asString() == "ROOM_STATE" }
        assertThat(last.players().none { it["isMe"].asBoolean() }).isTrue()

        join(code, guest()) // 다른 사람이 들어와도
        Thread.sleep(500)
        assertThat(friendEvents).isEmpty()
    }

    @Test
    fun `준비를 풀면 무기도 비고, 방에 없는 사람·틀린 메시지는 나에게만 오류`() {
        val host = guest()
        val code = createDuel(host)
        val session = connect(host.token)
        val errors = session.listen("/user/queue/errors")
        val events = session.watchRoom(code)
        events.await { it["type"].asString() == "ROOM_STATE" }

        session.send("/app/rooms/$code/ready", mapOf("ready" to true, "weaponCode" to "BASIC"))
        events.await { msg -> msg["type"].asString() == "ROOM_STATE" && msg.players()[0]["ready"].asBoolean() }
        session.send("/app/rooms/$code/ready", mapOf("ready" to false))
        val unready = events.await { msg -> msg["type"].asString() == "ROOM_STATE" && !msg.players()[0]["ready"].asBoolean() }
        assertThat(unready.players()[0]["weaponCode"].isNull).isTrue()

        session.send("/app/rooms/$code/ready", mapOf("ready" to "maybe"))
        assertThat(errors.await { true }["code"].asString()).isEqualTo("BAD_REQUEST")

        val stranger = connect(guest().token)
        val strangerErrors = stranger.listen("/user/queue/errors")
        stranger.send("/app/rooms/$code/ready", mapOf("ready" to true, "weaponCode" to "RAILGUN"))
        assertThat(strangerErrors.await { true }["code"].asString()).isEqualTo("NOT_IN_ROOM")
    }
}
