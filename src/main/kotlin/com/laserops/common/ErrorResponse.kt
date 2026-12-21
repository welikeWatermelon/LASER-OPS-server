package com.laserops.common

/** 모든 API가 같이 쓰는 에러 응답 형식 */
data class ErrorResponse(
    val code: String,
    val message: String,
)
