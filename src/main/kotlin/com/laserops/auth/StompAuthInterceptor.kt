package com.laserops.auth

import com.laserops.common.InboundStompInterceptor
import com.laserops.common.StompUser
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.MessageHeaderAccessor
import org.springframework.stereotype.Component
import org.springframework.web.socket.WebSocketHandler
import org.springframework.web.socket.server.HandshakeInterceptor
import org.springframework.web.socket.server.support.DefaultHandshakeHandler
import java.security.Principal
import java.util.UUID

/**
 * WebSocket 인증은 연결을 여는 HTTP 요청(`GET /ws`)에서 한다 (docs/contracts/realtime.md).
 * `Authorization: Bearer <access token>`은 다른 API와 똑같이 Spring Security가 확인하고(틀리면 401),
 * 여기서는 탈퇴한 계정을 막고(403) 세션 사용자를 [StompUser]로 정한다.
 */
@Component
class ActiveUserHandshakeInterceptor(private val users: UserQueryService) : HandshakeInterceptor {

    override fun beforeHandshake(
        request: ServerHttpRequest,
        response: ServerHttpResponse,
        wsHandler: WebSocketHandler,
        attributes: MutableMap<String, Any>,
    ): Boolean {
        val userId = request.principal?.name?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (userId == null || users.findActiveUser(userId) == null) {
            response.setStatusCode(HttpStatus.FORBIDDEN)
            return false
        }
        attributes[USER_ATTRIBUTE] = StompUser(userId)
        return true
    }

    override fun afterHandshake(request: ServerHttpRequest, response: ServerHttpResponse, wsHandler: WebSocketHandler, exception: Exception?) = Unit

    companion object {
        const val USER_ATTRIBUTE = "laserops.user"
    }
}

/** 세션 사용자를 [StompUser]로 바꾼다 (모듈들이 사용자 id를 바로 꺼내 쓰게) */
@Component
class StompUserHandshakeHandler : DefaultHandshakeHandler() {
    override fun determineUser(request: ServerHttpRequest, wsHandler: WebSocketHandler, attributes: MutableMap<String, Any>): Principal? =
        attributes[ActiveUserHandshakeInterceptor.USER_ATTRIBUTE] as? StompUser
}

/**
 * - 사용자가 정해지지 않은 세션의 구독·전송은 버린다 (정상 경로에서는 일어나지 않는다)
 * - **앱은 `/app/...`으로만 보낼 수 있다.** `/topic`, `/queue`, `/user/...`로 직접 보내면 다른 사람에게
 *   가짜 방 상태나 오류를 뿌릴 수 있으므로 버린다 (승패는 서버가 확정한다는 원칙)
 */
@Component
@Order(0)
class StompAuthInterceptor : InboundStompInterceptor {

    override fun preSend(message: Message<*>, channel: MessageChannel): Message<*>? {
        val accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor::class.java) ?: return message
        return when (accessor.command) {
            StompCommand.SUBSCRIBE -> message.takeIf { accessor.user is StompUser }
            StompCommand.SEND -> message.takeIf { accessor.user is StompUser && accessor.destination.orEmpty().startsWith(APP_PREFIX) }
            else -> message
        }
    }

    private companion object {
        const val APP_PREFIX = "/app/"
    }
}
