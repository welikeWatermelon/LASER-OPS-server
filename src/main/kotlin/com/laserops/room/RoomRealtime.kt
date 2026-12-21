package com.laserops.room

import com.laserops.auth.StompUser
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.simp.annotation.SubscribeMapping
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.messaging.support.MessageHeaderAccessor
import org.springframework.stereotype.Component
import org.springframework.stereotype.Controller
import java.security.Principal
import java.time.Instant
import java.util.UUID

/** 실시간 메시지에서 보여주는 참가자. 같은 방 사람끼리는 사용자 id를 본다 (명중 대상 구분용) */
data class RoomStatePlayer(
    val userId: UUID,
    val nickname: String,
    val isHost: Boolean,
    val ready: Boolean,
    val weaponCode: String?,
)

data class RoomStateBody(
    val code: String,
    val mode: RoomMode,
    val state: RoomState,
    val maxPlayers: Int,
    val players: List<RoomStatePlayer>,
    val settings: DuelSettingsView,
    val expiresAt: Instant,
)

/** `/topic/rooms/{code}`로 나가는 메시지. 계약: docs/contracts/realtime.md */
data class RoomTopicMessage(val type: String, val code: String, val room: RoomStateBody? = null)

/** `/user/queue/errors`로 나가는 메시지 */
data class RealtimeError(val type: String = "ERROR", val code: String, val message: String)

data class ReadyMessage(val ready: Boolean? = null, val weaponCode: String? = null)

/** 방이 바뀔 때마다 그 방의 전체 상태를 `/topic/rooms/{code}`로 보낸다 */
@Component
class RoomBroadcaster(
    private val rooms: RoomQueryService,
    private val messaging: SimpMessagingTemplate,
) {

    @EventListener
    fun onRoomChanged(event: RoomChangedEvent) = messaging.convertAndSend("/topic/rooms/${event.code}", snapshot(event.code))

    /** 지금 상태. 방이 없으면 ROOM_CLOSED */
    fun snapshot(code: String): RoomTopicMessage {
        val room = rooms.findRoom(code) ?: return RoomTopicMessage(type = "ROOM_CLOSED", code = code)
        return RoomTopicMessage(type = "ROOM_STATE", code = code, room = room.toStateBody())
    }

    private fun Room.toStateBody() = RoomStateBody(
        code = code,
        mode = mode,
        state = state,
        maxPlayers = maxPlayers,
        players = players.map { RoomStatePlayer(it.userId, it.nickname, it.userId == hostId, it.ready, it.weaponCode) },
        settings = settings.let { DuelSettingsView(it.wager, it.bestOf, it.roundSeconds, it.evenFooting) },
        expiresAt = expiresAt,
    )

    companion object {
        val ROOM_TOPIC = Regex("^/topic/rooms/([0-9]{4})$")
        val ROOM_SNAPSHOT = Regex("^/app/rooms/([0-9]{4})/state$")
    }
}

/**
 * 구독 권한. `/topic/rooms/{code}`(바뀔 때마다)와 `/app/rooms/{code}/state`(지금 상태 한 번)는
 * 그 방에 자리를 잡은 사람만 구독할 수 있다. `/user/queue/...`(나에게만 오는 메시지)는 누구나 구독한다.
 * 그 밖의 주소는 아직 없으니 막는다.
 */
@Component
@Order(10)
class RoomSubscriptionInterceptor(
    private val rooms: RoomQueryService,
    // 메시징 템플릿은 이 인터셉터를 붙이는 설정보다 나중에 만들어지므로 쓸 때 꺼낸다
    private val messaging: ObjectProvider<SimpMessagingTemplate>,
) : ChannelInterceptor {

    override fun preSend(message: Message<*>, channel: MessageChannel): Message<*>? {
        val accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor::class.java) ?: return message
        if (accessor.command != StompCommand.SUBSCRIBE) return message
        val destination = accessor.destination.orEmpty()
        val user = accessor.user as? StompUser ?: return null
        if (destination.startsWith("/user/queue/")) return message

        val code = (RoomBroadcaster.ROOM_TOPIC.matchEntire(destination) ?: RoomBroadcaster.ROOM_SNAPSHOT.matchEntire(destination))
            ?.groupValues?.get(1)
        if (code != null && rooms.isMember(code, user.userId)) return message

        // 구독을 받지 않고, 나에게만 이유를 알린다 (연결은 끊지 않는다)
        messaging.getObject().convertAndSendToUser(
            user.name,
            "/queue/errors",
            RealtimeError(code = "FORBIDDEN", message = "이 방을 구독할 수 없습니다: $destination"),
        )
        return null
    }
}

/** 대기실에서 앱이 보내는 메시지 (`/app/rooms/{code}/...`) */
@Controller
class RoomMessageController(
    private val roomService: RoomService,
    private val broadcaster: RoomBroadcaster,
    private val messaging: SimpMessagingTemplate,
) {

    /**
     * 지금 상태 한 번 (구독한 사람에게만 바로 답한다).
     * 앱은 `/topic/rooms/{code}`를 먼저 구독하고 이걸 구독한다. 그러면 그 사이에 바뀐 내용도 놓치지 않는다
     */
    @SubscribeMapping("/rooms/{code}/state")
    fun state(@DestinationVariable code: String): RoomTopicMessage = broadcaster.snapshot(code)

    /** 준비 / 준비 풀기. 결과는 방 전체에 ROOM_STATE로 간다. 실패하면 나에게만 ERROR */
    @MessageMapping("/rooms/{code}/ready")
    fun ready(@DestinationVariable code: String, message: ReadyMessage, principal: Principal) {
        val user = principal as? StompUser ?: return
        val result = roomService.setReady(code, user.userId, message.ready == true, message.weaponCode)
        val error = when (result) {
            is RoomResult.Ok -> null
            RoomResult.NotFound -> RealtimeError(code = "ROOM_NOT_FOUND", message = "방이 없거나 끝났습니다")
            RoomResult.NotInRoom -> RealtimeError(code = "NOT_IN_ROOM", message = "방에 들어와 있지 않습니다")
            RoomResult.NotWaiting -> RealtimeError(code = "ROOM_NOT_WAITING", message = "이미 시작한 방입니다")
            RoomResult.UnknownWeapon -> RealtimeError(code = "UNKNOWN_WEAPON", message = "없는 무기입니다")
            else -> RealtimeError(code = "BAD_REQUEST", message = "처리할 수 없는 요청입니다")
        }
        error?.let { messaging.convertAndSendToUser(user.name, "/queue/errors", it) }
    }
}
