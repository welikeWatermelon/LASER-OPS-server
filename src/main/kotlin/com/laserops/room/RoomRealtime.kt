package com.laserops.room

import com.laserops.common.InboundStompInterceptor
import com.laserops.common.StompUser
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageExceptionHandler
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.annotation.SubscribeMapping
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.MessageHeaderAccessor
import org.springframework.stereotype.Component
import org.springframework.stereotype.Controller
import java.security.Principal
import java.time.Instant
import java.util.UUID

/** 실시간 메시지에서 보여주는 참가자. REST와 같이 다른 사람의 사용자 id는 주지 않는다 */
data class RoomStatePlayer(
    val nickname: String,
    val isHost: Boolean,
    val isMe: Boolean,
    val ready: Boolean,
    val weaponCode: String?,
)

data class RoomStateBody(
    val code: String,
    val mode: RoomMode,
    val state: RoomState,
    val version: Long,
    val maxPlayers: Int,
    val players: List<RoomStatePlayer>,
    val settings: DuelSettingsView,
    val expiresAt: Instant,
)

/** `/user/queue/room`으로 나가는 메시지. 계약: docs/contracts/realtime.md */
data class RoomMessage(val type: String, val code: String, val room: RoomStateBody? = null)

/** `/user/queue/errors`로 나가는 메시지 */
data class RealtimeError(val type: String = "ERROR", val code: String, val message: String)

data class ReadyMessage(val ready: Boolean? = null, val weaponCode: String? = null)

/**
 * 방이 바뀔 때마다 **지금 방에 있는 사람에게 한 명씩** 방 전체 상태를 보낸다 (`/user/queue/room`).
 * 방 주소를 모두가 구독하는 방식(`/topic`)이 아니라서, 나간 사람은 더는 받지 않는다.
 * 이번 변경으로 빠진 사람에게는 마지막 상태(또는 ROOM_CLOSED)를 한 번 보낸다.
 */
@Component
class RoomBroadcaster(
    private val rooms: RoomQueryService,
    private val messaging: SimpMessagingTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 알림이 실패해도 이미 끝난 변경(REST 응답)은 실패로 만들지 않는다 */
    @EventListener
    fun onRoomChanged(event: RoomChangedEvent) {
        try {
            val room = rooms.findRoom(event.code)
            val recipients = room?.players?.map { it.userId }.orEmpty() + event.formerMembers
            recipients.toSet().forEach { userId ->
                messaging.convertAndSendToUser(userId.toString(), ROOM_QUEUE, snapshot(event.code, userId, room))
            }
        } catch (e: Exception) {
            log.warn("방 상태 알림 실패: room={}", event.code, e)
        }
    }

    /** [viewerId]가 보는 지금 상태. 방이 없으면 ROOM_CLOSED */
    fun snapshot(code: String, viewerId: UUID, room: Room? = rooms.findRoom(code)): RoomMessage {
        if (room == null) return RoomMessage(type = "ROOM_CLOSED", code = code)
        return RoomMessage(
            type = "ROOM_STATE",
            code = code,
            room = RoomStateBody(
                code = room.code,
                mode = room.mode,
                state = room.state,
                version = room.version,
                maxPlayers = room.maxPlayers,
                players = room.players.map {
                    RoomStatePlayer(it.nickname, it.userId == room.hostId, it.userId == viewerId, it.ready, it.weaponCode)
                },
                settings = room.settings.let { DuelSettingsView(it.wager, it.bestOf, it.roundSeconds, it.evenFooting) },
                expiresAt = room.expiresAt,
            ),
        )
    }

    companion object {
        const val ROOM_QUEUE = "/queue/room"
        val ROOM_SNAPSHOT = Regex("^/app/rooms/([0-9]{4})/state$")
    }
}

/**
 * 구독 권한.
 * - `/user/queue/...`(나에게만 오는 메시지)는 누구나
 * - `/app/rooms/{code}/state`(지금 상태 한 번)는 그 방에 자리를 잡은 사람만
 * - 그 밖의 주소는 막는다. 막으면 구독을 받지 않고 나에게만 FORBIDDEN을 보낸다 (연결은 유지)
 */
@Component
@Order(10)
class RoomSubscriptionInterceptor(
    private val rooms: RoomQueryService,
    // 메시징 템플릿은 이 인터셉터를 붙이는 설정보다 나중에 만들어지므로 쓸 때 꺼낸다
    private val messaging: ObjectProvider<SimpMessagingTemplate>,
) : InboundStompInterceptor {

    override fun preSend(message: Message<*>, channel: MessageChannel): Message<*>? {
        val accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor::class.java) ?: return message
        if (accessor.command != StompCommand.SUBSCRIBE) return message
        val destination = accessor.destination.orEmpty()
        val user = accessor.user as? StompUser ?: return null
        if (destination.startsWith("/user/queue/")) return message

        val code = RoomBroadcaster.ROOM_SNAPSHOT.matchEntire(destination)?.groupValues?.get(1)
        if (code != null && rooms.isMember(code, user.userId)) return message

        messaging.getObject().convertAndSendToUser(
            user.name,
            "/queue/errors",
            RealtimeError(code = "FORBIDDEN", message = "구독할 수 없는 주소입니다: $destination"),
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
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 지금 상태 한 번 (구독한 사람에게만 바로 답한다).
     * 앱은 `/user/queue/room`을 먼저 구독하고 이걸 구독한다. 그 사이 바뀐 내용은 `/user/queue/room`으로 오고,
     * 순서가 엇갈려도 `version`이 큰 쪽이 최신이다.
     */
    @SubscribeMapping("/rooms/{code}/state")
    fun state(@DestinationVariable code: String, principal: Principal): RoomMessage =
        broadcaster.snapshot(code, (principal as StompUser).userId)

    /** 준비 / 준비 풀기. 결과는 방 사람 모두에게 ROOM_STATE로 간다. 실패하면 나에게만 ERROR */
    @MessageMapping("/rooms/{code}/ready")
    fun ready(@DestinationVariable code: String, message: ReadyMessage, principal: Principal) {
        val user = principal as? StompUser ?: return
        val error = when (roomService.setReady(code, user.userId, message.ready == true, message.weaponCode)) {
            is RoomResult.Ok -> null
            RoomResult.NotFound -> RealtimeError(code = "ROOM_NOT_FOUND", message = "방이 없거나 끝났습니다")
            RoomResult.NotInRoom -> RealtimeError(code = "NOT_IN_ROOM", message = "방에 들어와 있지 않습니다")
            RoomResult.NotWaiting -> RealtimeError(code = "ROOM_NOT_WAITING", message = "이미 시작한 방입니다")
            RoomResult.UnknownWeapon -> RealtimeError(code = "UNKNOWN_WEAPON", message = "없는 무기입니다")
            else -> RealtimeError(code = "BAD_REQUEST", message = "처리할 수 없는 요청입니다")
        }
        error?.let { messaging.convertAndSendToUser(user.name, "/queue/errors", it) }
    }

    /** 메시지 모양이 틀렸거나 서버 오류가 나도 앱이 알 수 있게 나에게만 ERROR */
    @MessageExceptionHandler(Exception::class)
    fun onError(e: Throwable, headers: SimpMessageHeaderAccessor) {
        val user = headers.user as? StompUser ?: return
        val error = if (e is org.springframework.messaging.converter.MessageConversionException) {
            RealtimeError(code = "BAD_REQUEST", message = "메시지 모양이 틀렸습니다")
        } else {
            log.error("실시간 메시지 처리 실패", e)
            RealtimeError(code = "INTERNAL_ERROR", message = "잠시 후 다시 시도해 주세요")
        }
        messaging.convertAndSendToUser(user.name, "/queue/errors", error)
    }
}
