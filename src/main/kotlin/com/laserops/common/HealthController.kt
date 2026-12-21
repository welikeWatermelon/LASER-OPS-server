package com.laserops.common

import org.springframework.boot.health.actuate.endpoint.HealthEndpoint
import org.springframework.boot.health.contributor.Status
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

data class HealthResponse(
    val status: String,
    val db: String,
    val redis: String,
)

/** DB·Redis가 죽어도 HTTP 200으로 응답하고, 본문의 상태만 DOWN으로 바꾼다. */
@RestController
class HealthController(private val healthEndpoint: HealthEndpoint) {

    @GetMapping("/health")
    fun health(): HealthResponse {
        val db = isUp("db")
        val redis = isUp("redis")
        return HealthResponse(
            status = label(db && redis),
            db = label(db),
            redis = label(redis),
        )
    }

    private fun isUp(component: String): Boolean =
        healthEndpoint.healthForPath(component)?.status == Status.UP

    private fun label(up: Boolean): String = if (up) "UP" else "DOWN"
}
