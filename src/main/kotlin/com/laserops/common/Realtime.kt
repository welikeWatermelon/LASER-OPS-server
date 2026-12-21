package com.laserops.common

import org.springframework.messaging.support.ChannelInterceptor
import java.security.Principal
import java.util.UUID

/** WebSocket 세션의 사용자. name은 사용자 id 문자열이다 (`/user/...` 개인 메시지 주소에 쓰인다) */
data class StompUser(val userId: UUID) : Principal {
    override fun getName(): String = userId.toString()
}

/** 앱 → 서버 방향(inbound) STOMP 프레임에 붙일 검사. 이 표시가 있는 빈만 [WebSocketConfig]가 붙인다 */
interface InboundStompInterceptor : ChannelInterceptor

/** `/user/queue/errors`로 나가는 메시지 (docs/contracts/realtime.md) */
data class RealtimeError(val type: String = "ERROR", val code: String, val message: String)
