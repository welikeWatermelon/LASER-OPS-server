package com.laserops.common

import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.MessageHeaderAccessor
import org.springframework.stereotype.Component
import org.springframework.web.socket.messaging.SessionConnectEvent
import org.springframework.web.socket.messaging.SessionDisconnectEvent
import java.util.UUID

/**
 * 모듈마다 자기 구독 주소의 권한을 정한다. 자기 주소가 아니면 null(모름)을 돌려준다.
 * 예: room은 `/app/rooms/{code}/state`, match는 `/app/matches/{id}/state`
 */
fun interface SubscriptionRule {
    fun allows(destination: String, userId: UUID): Boolean?
}

/**
 * 구독 권한.
 * - `/user/queue/...`(나에게만 오는 메시지)는 누구나
 * - 그 밖의 주소는 [SubscriptionRule] 중 하나가 허락해야 한다
 * - 막으면 구독을 받지 않고 나에게만 FORBIDDEN을 보낸다 (연결은 유지)
 */
@Component
@Order(10)
class SubscriptionGuard(
    private val rules: List<SubscriptionRule>,
    // 메시징 템플릿은 이 인터셉터를 붙이는 설정보다 나중에 만들어지므로 쓸 때 꺼낸다
    private val messaging: ObjectProvider<SimpMessagingTemplate>,
) : InboundStompInterceptor {

    override fun preSend(message: Message<*>, channel: MessageChannel): Message<*>? {
        val accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor::class.java) ?: return message
        if (accessor.command != StompCommand.SUBSCRIBE) return message
        val destination = accessor.destination.orEmpty()
        val user = accessor.user as? StompUser ?: return null
        if (destination.startsWith("/user/queue/")) return message
        if (rules.any { it.allows(destination, user.userId) == true }) return message

        messaging.getObject().convertAndSendToUser(
            user.name,
            "/queue/errors",
            RealtimeError(code = "FORBIDDEN", message = "구독할 수 없는 주소입니다: $destination"),
        )
        return null
    }
}

/** 사용자의 WebSocket 연결이 하나도 없다가 생김 */
data class UserConnectedEvent(val userId: UUID)

/** 사용자의 WebSocket 연결이 모두 끊김 (앱을 껐거나 네트워크가 끊김) */
data class UserDisconnectedEvent(val userId: UUID)

/**
 * 사용자별 연결 수를 센다. 다시 연결하면서 옛 연결이 늦게 끊겨도 "끊김"으로 보지 않게,
 * 연결이 0개가 될 때만 끊김을 알린다.
 *
 * 연결 수 바꾸기와 알림을 한 잠금 안에서 한다. 그래야 "끊김"과 "다시 연결" 알림이 실제 순서와 뒤바뀌지 않는다
 * (뒤바뀌면 연결돼 있는 사람이 끊긴 것으로 남아 판을 계속 진다). 알림을 받는 쪽은 이 잠금을 다시 잡지 않는다.
 */
@Component
class ConnectionTracker(private val events: ApplicationEventPublisher) {
    private val sessions = HashMap<UUID, MutableSet<String>>()

    @EventListener
    fun onConnect(event: SessionConnectEvent) {
        val user = event.user as? StompUser ?: return
        val sessionId = StompHeaderAccessor.wrap(event.message).sessionId ?: return
        synchronized(this) {
            val set = sessions.getOrPut(user.userId) { HashSet() }
            val first = set.isEmpty()
            set.add(sessionId)
            if (first) events.publishEvent(UserConnectedEvent(user.userId))
        }
    }

    @EventListener
    fun onDisconnect(event: SessionDisconnectEvent) {
        val user = event.user as? StompUser ?: return
        synchronized(this) {
            val set = sessions[user.userId] ?: return
            if (!set.remove(event.sessionId)) return
            if (set.isEmpty()) {
                sessions.remove(user.userId)
                events.publishEvent(UserDisconnectedEvent(user.userId))
            }
        }
    }

    @Synchronized
    fun isConnected(userId: UUID): Boolean = sessions[userId]?.isNotEmpty() == true

    /** 연결이 하나도 없으면 [action]을 한다. 확인과 실행 사이에 다시 연결돼 순서가 꼬이지 않게 한 번에 */
    @Synchronized
    fun ifDisconnected(userId: UUID, action: () -> Unit) {
        if (sessions[userId].isNullOrEmpty()) action()
    }
}
