package com.laserops.common

import com.laserops.auth.SecurityConfig
import com.laserops.common.ClockConfig
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.Import
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.health.actuate.endpoint.HealthDescriptor
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint
import org.springframework.boot.health.actuate.endpoint.IndicatedHealthDescriptor
import org.springframework.boot.health.contributor.Status
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** DB·Redis 없이 도는 웹 계층 테스트 */
@WebMvcTest(HealthController::class, properties = ["laserops.auth.jwt-secret=test-only-secret-for-web-layer-32b!!"])
@Import(SecurityConfig::class, ClockConfig::class)
class CommonWebTest(@Autowired private val mockMvc: MockMvc) {

    @MockitoBean
    private lateinit var healthEndpoint: HealthEndpoint

    private fun descriptor(status: Status): HealthDescriptor =
        mock(IndicatedHealthDescriptor::class.java).also { given(it.status).willReturn(status) }

    private fun givenHealth(db: Status, redis: Status) {
        val dbDescriptor = descriptor(db)
        val redisDescriptor = descriptor(redis)
        given(healthEndpoint.healthForPath("db")).willReturn(dbDescriptor)
        given(healthEndpoint.healthForPath("redis")).willReturn(redisDescriptor)
    }

    private fun expectHealth(status: String, db: String, redis: String) {
        mockMvc.get("/health").andExpect {
            status { isOk() }
            content { json("""{"status":"$status","db":"$db","redis":"$redis"}""", JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `DB와 Redis가 살아 있으면 모두 UP`() {
        givenHealth(db = Status.UP, redis = Status.UP)
        expectHealth("UP", db = "UP", redis = "UP")
    }

    @Test
    fun `Redis가 죽어도 200이고 상태만 DOWN`() {
        givenHealth(db = Status.UP, redis = Status.DOWN)
        expectHealth("DOWN", db = "UP", redis = "DOWN")
    }

    @Test
    fun `DB가 죽어도 200이고 상태만 DOWN`() {
        givenHealth(db = Status.DOWN, redis = Status.UP)
        expectHealth("DOWN", db = "DOWN", redis = "UP")
    }

    @Test
    fun `로그인 없이 없는 경로를 부르면 401 (경로가 있는지 알려주지 않는다)`() {
        mockMvc.get("/nope").andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("UNAUTHORIZED") }
        }
    }

    @Test
    fun `로그인한 상태에서 없는 경로는 공통 에러 형식으로 404`() {
        mockMvc.get("/nope") { with(jwt()) }.andExpect {
            status { isNotFound() }
            content { json("""{"code":"NOT_FOUND","message":"Not Found"}""", JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `허용하지 않는 메서드는 공통 에러 형식으로 405`() {
        mockMvc.post("/health").andExpect {
            status { isMethodNotAllowed() }
            content { json("""{"code":"METHOD_NOT_ALLOWED","message":"Method Not Allowed"}""", JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `예상하지 못한 예외는 내부 내용을 숨기고 500`() {
        given(healthEndpoint.healthForPath("db")).willThrow(IllegalStateException("secret"))
        mockMvc.get("/health").andExpect {
            status { isInternalServerError() }
            content { json("""{"code":"INTERNAL_SERVER_ERROR","message":"Internal Server Error"}""", JsonCompareMode.STRICT) }
        }
    }
}
