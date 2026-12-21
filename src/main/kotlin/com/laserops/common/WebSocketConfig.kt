package com.laserops.common

import org.springframework.context.annotation.Configuration
import org.springframework.messaging.simp.config.ChannelRegistration
import org.springframework.messaging.simp.config.MessageBrokerRegistry
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker
import org.springframework.web.socket.config.annotation.StompEndpointRegistry
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer
import org.springframework.web.socket.server.HandshakeHandler
import org.springframework.web.socket.server.HandshakeInterceptor

/**
 * 실시간 통신 (STOMP over WebSocket). 계약: docs/contracts/realtime.md
 * - 연결: `/ws`
 * - 서버 → 앱: `/topic/...` (방 전체), `/user/queue/...` (나에게만)
 * - 앱 → 서버: `/app/...`
 *
 * 인증은 연결을 여는 HTTP 요청에서 한다 (auth 모듈의 [HandshakeInterceptor], [HandshakeHandler] 빈).
 * 각 모듈의 [ChannelInterceptor] 빈(구독 권한 등)을 @Order 순서대로 붙인다.
 * 메시지 브로커는 서버 메모리(simple broker)다. 서버를 여러 대로 늘릴 때 외부 브로커로 바꾼다.
 */
@Configuration
@EnableWebSocketMessageBroker
class WebSocketConfig(
    private val inboundInterceptors: List<ChannelInterceptor>,
    private val handshakeInterceptors: List<HandshakeInterceptor>,
    private val handshakeHandler: HandshakeHandler,
) : WebSocketMessageBrokerConfigurer {

    override fun registerStompEndpoints(registry: StompEndpointRegistry) {
        // 앱(네이티브)은 Origin을 보내지 않는다. 인증은 쿠키가 아니라 Authorization 헤더라 출처 제한은 두지 않는다
        registry.addEndpoint("/ws")
            .setAllowedOriginPatterns("*")
            .setHandshakeHandler(handshakeHandler)
            .addInterceptors(*handshakeInterceptors.toTypedArray())
        // 한 연결에서 온 프레임은 받은 순서대로 처리한다 (구독 → 현재 상태 요청 순서가 뒤바뀌지 않게)
        registry.setPreserveReceiveOrder(true)
    }

    override fun configureMessageBroker(registry: MessageBrokerRegistry) {
        registry.enableSimpleBroker("/topic", "/queue")
        registry.setApplicationDestinationPrefixes("/app")
        registry.setUserDestinationPrefix("/user")
        // 서버가 보내는 메시지도 보낸 순서대로 간다 (ROOM_STATE가 뒤바뀌어 옛 상태가 나중에 도착하지 않게)
        registry.setPreservePublishOrder(true)
    }

    override fun configureClientInboundChannel(registration: ChannelRegistration) {
        registration.interceptors(*inboundInterceptors.toTypedArray())
    }
}
