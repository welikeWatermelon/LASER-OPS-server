package com.laserops.common

import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.actuate.health.Health
import org.springframework.boot.actuate.health.HealthEndpoint
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** DB·Redis 없이 도는 웹 계층 테스트 */
@WebMvcTest(HealthController::class)
class CommonWebTest(@Autowired private val mockMvc: MockMvc) {

    @MockitoBean
    private lateinit var healthEndpoint: HealthEndpoint

    private fun givenHealth(db: Health, redis: Health) {
        given(healthEndpoint.healthForPath("db")).willReturn(db)
        given(healthEndpoint.healthForPath("redis")).willReturn(redis)
    }

    private fun expectHealth(status: String, db: String, redis: String) {
        mockMvc.get("/health").andExpect {
            status { isOk() }
            content { json("""{"status":"$status","db":"$db","redis":"$redis"}""", JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `DB와 Redis가 살아 있으면 모두 UP`() {
        givenHealth(db = Health.up().build(), redis = Health.up().build())
        expectHealth("UP", db = "UP", redis = "UP")
    }

    @Test
    fun `Redis가 죽어도 200이고 상태만 DOWN`() {
        givenHealth(db = Health.up().build(), redis = Health.down().build())
        expectHealth("DOWN", db = "UP", redis = "DOWN")
    }

    @Test
    fun `DB가 죽어도 200이고 상태만 DOWN`() {
        givenHealth(db = Health.down().build(), redis = Health.up().build())
        expectHealth("DOWN", db = "DOWN", redis = "UP")
    }

    @Test
    fun `없는 경로는 공통 에러 형식으로 404`() {
        mockMvc.get("/nope").andExpect {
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
