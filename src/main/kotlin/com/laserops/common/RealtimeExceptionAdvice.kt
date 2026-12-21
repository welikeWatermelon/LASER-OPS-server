package com.laserops.common

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.messaging.converter.MessageConversionException
import org.springframework.messaging.handler.annotation.MessageExceptionHandler
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.web.bind.annotation.ControllerAdvice

/**
 * 실시간 메시지 처리 중 오류가 나도 앱이 알 수 있게, 보낸 사람에게만 ERROR를 보낸다.
 * 메시지 모양이 틀리면 BAD_REQUEST, 그 밖은 INTERNAL_ERROR (내용은 로그에만).
 */
@ControllerAdvice
class RealtimeExceptionAdvice(
    // 웹 계층만 띄우는 테스트(@WebMvcTest)에는 메시징이 없어서, 쓸 때 꺼낸다
    private val messaging: ObjectProvider<SimpMessagingTemplate>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @MessageExceptionHandler(Exception::class)
    fun onError(e: Throwable, headers: SimpMessageHeaderAccessor) {
        val user = headers.user as? StompUser ?: return
        val error = if (e is MessageConversionException) {
            RealtimeError(code = "BAD_REQUEST", message = "메시지 모양이 틀렸습니다")
        } else {
            log.error("실시간 메시지 처리 실패", e)
            RealtimeError(code = "INTERNAL_ERROR", message = "잠시 후 다시 시도해 주세요")
        }
        messaging.ifAvailable { it.convertAndSendToUser(user.name, "/queue/errors", error) }
    }
}
