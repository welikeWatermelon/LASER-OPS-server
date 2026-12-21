package com.laserops.common

import org.springframework.context.annotation.Configuration
import org.springframework.messaging.simp.config.ChannelRegistration
import org.springframework.messaging.simp.config.MessageBrokerRegistry
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Lazy
import org.springframework.scheduling.TaskScheduler
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker
import org.springframework.web.socket.config.annotation.StompEndpointRegistry
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer
import org.springframework.web.socket.server.HandshakeHandler
import org.springframework.web.socket.server.HandshakeInterceptor

/**
 * 실시간 통신 (STOMP over WebSocket). 계약: docs/contracts/realtime.md
 * - 연결: `/ws`
 * - 서버 → 앱: `/user/queue/...` (사람마다 따로 보낸다. 방에서 나가면 더는 받지 않는다)
 * - 앱 → 서버: `/app/...`
 *
 * 인증은 연결을 여는 HTTP 요청에서 한다 (auth 모듈의 [HandshakeInterceptor], [HandshakeHandler] 빈).
 * 각 모듈의 [InboundStompInterceptor] 빈(보내기 주소 제한, 구독 권한 등)을 @Order 순서대로 붙인다.
 * 메시지 브로커는 서버 메모리(simple broker)다. 서버를 여러 대로 늘릴 때 외부 브로커로 바꾼다.
 */
@Configuration
@EnableWebSocketMessageBroker
class WebSocketConfig(
    private val inboundInterceptors: List<InboundStompInterceptor>,
    private val handshakeInterceptors: List<HandshakeInterceptor>,
    private val handshakeHandler: HandshakeHandler,
    // Spring이 만들고 닫는 메시징용 스케줄러 (하트비트 확인)
    @param:Lazy @param:Qualifier("messageBrokerTaskScheduler") private val brokerScheduler: TaskScheduler,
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
        // 하트비트: 서로 2초마다 신호를 보낸다. 서버는 3배(6초) 동안 아무것도 못 받으면 연결을 닫으므로,
        // 앱이 조용히 사라져도(네트워크 끊김) 6~8초 안에 끊김을 안다
        registry.enableSimpleBroker("/topic", "/queue")
            .setHeartbeatValue(longArrayOf(HEARTBEAT_MS, HEARTBEAT_MS))
            .setTaskScheduler(brokerScheduler)
        registry.setApplicationDestinationPrefixes("/app")
        registry.setUserDestinationPrefix("/user")
        // 서버가 보내는 메시지도 보낸 순서대로 간다. 그래도 동시에 바뀐 상태는 뒤바뀔 수 있어서 ROOM_STATE에 version을 싣는다
        registry.setPreservePublishOrder(true)
    }

    override fun configureClientInboundChannel(registration: ChannelRegistration) {
        registration.interceptors(*inboundInterceptors.toTypedArray())
    }

    companion object {
        const val HEARTBEAT_MS = 2_000L
    }
}
