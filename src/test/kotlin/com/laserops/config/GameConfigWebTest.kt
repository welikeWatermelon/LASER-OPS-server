package com.laserops.config

import com.laserops.auth.SecurityConfig
import com.laserops.common.ClockConfig
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.Import
import org.mockito.BDDMockito.given
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import tools.jackson.databind.node.JsonNodeFactory
import java.time.Instant

/** DB 없이 도는 웹 계층 테스트. 응답 모양은 docs/contracts/game-config.md */
@WebMvcTest(GameConfigController::class, properties = ["laserops.auth.jwt-secret=test-only-secret-for-web-layer-32b!!"])
@Import(SecurityConfig::class, ClockConfig::class)
class GameConfigWebTest(@Autowired private val mockMvc: MockMvc) {

    @MockitoBean
    private lateinit var gameConfigService: GameConfigService

    private val config = GameConfig(
        version = 3,
        publishedAt = Instant.parse("2026-12-21T00:00:00Z"),
        weapons = listOf(WeaponStat("BASIC", "기본", damage = 100, rpm = 300, magazineSize = 30, reloadMs = 1500)),
        enemies = listOf(EnemyStat("DUMMY", "연습용 적", hp = 100, radiusM = 0.3)),
        stages = JsonNodeFactory.instance.arrayNode(),
    )

    @Test
    fun `설정을 ETag와 함께 돌려준다`() {
        given(gameConfigService.currentConfig()).willReturn(config)

        mockMvc.get("/config/game").andExpect {
            status { isOk() }
            header { string("ETag", "\"3\"") }
            header { string("Cache-Control", "no-cache") }
            content {
                json(
                    """
                    {
                      "version": 3,
                      "publishedAt": "2026-12-21T00:00:00Z",
                      "weapons": [{"code": "BASIC", "name": "기본", "damage": 100, "rpm": 300, "magazineSize": 30, "reloadMs": 1500}],
                      "enemies": [{"code": "DUMMY", "name": "연습용 적", "hp": 100, "radiusM": 0.3, "points": 100, "role": "DRONE", "speedMps": 0.22, "stopDistanceM": 2.0, "attackEveryMs": 3000, "attackDamage": 10, "attackWarnMs": 700, "rankingWeight": 1}],
                      "stages": []
                    }
                    """,
                    JsonCompareMode.STRICT,
                )
            }
        }
    }

    @Test
    fun `저장본 버전이 같으면 304이고 본문이 없다`() {
        given(gameConfigService.currentConfig()).willReturn(config)

        mockMvc.get("/config/game") { header("If-None-Match", "\"3\"") }.andExpect {
            status { isNotModified() }
            header { string("ETag", "\"3\"") }
            content { string("") }
        }
    }

    @Test
    fun `저장본 버전이 다르면 새 설정을 준다`() {
        given(gameConfigService.currentConfig()).willReturn(config)

        mockMvc.get("/config/game") { header("If-None-Match", "\"2\"") }.andExpect {
            status { isOk() }
            jsonPath("$.version") { value(3) }
        }
    }

    @Test
    fun `배포된 설정이 없으면 503`() {
        given(gameConfigService.currentConfig()).willReturn(null)

        mockMvc.get("/config/game").andExpect {
            status { isServiceUnavailable() }
            jsonPath("$.code") { value("CONFIG_UNAVAILABLE") }
        }
    }
}
