package com.laserops.common

import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

@RestControllerAdvice
class GlobalExceptionHandler : ResponseEntityExceptionHandler() {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 404, 405, 요청 값 오류 등 Spring MVC가 던지는 예외의 본문을 공통 형식으로 바꾼다. */
    override fun handleExceptionInternal(
        ex: Exception,
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? =
        super.handleExceptionInternal(ex, errorResponse(statusCode), headers, statusCode, request)

    /** 예상하지 못한 예외는 로그로만 남기고, 내부 내용은 응답에 싣지 않는다. */
    @ExceptionHandler(Exception::class)
    fun handleUnexpected(ex: Exception): ResponseEntity<ErrorResponse> {
        log.error("Unhandled exception", ex)
        val status = HttpStatus.INTERNAL_SERVER_ERROR
        return ResponseEntity.status(status).body(errorResponse(status))
    }

    private fun errorResponse(statusCode: HttpStatusCode): ErrorResponse {
        val status = HttpStatus.resolve(statusCode.value())
        return ErrorResponse(
            code = status?.name ?: "HTTP_${statusCode.value()}",
            message = status?.reasonPhrase ?: "Error",
        )
    }
}
