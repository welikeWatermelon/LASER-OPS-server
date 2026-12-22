package com.laserops.config

import com.laserops.support.PostgresIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Flyway 마이그레이션 → 저장소 → API까지 실제 PostgreSQL로 확인한다.
 * 각 테스트는 끝나면 롤백된다.
 * 시각은 고정 Clock(2027-01-01)이라 실행 시각과 상관없이 같은 결과가 나온다.
 */
@SpringBootTest
@Import(GameConfigIntegrationTest.FixedClockConfig::class)
@AutoConfigureMockMvc
@Transactional
class GameConfigIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val repository: GameConfigRepository,
    @Autowired private val jdbc: JdbcClient,
) : PostgresIntegrationTest() {

    @TestConfiguration
    class FixedClockConfig {
        @Bean
        @Primary
        fun fixedClock(): Clock = Clock.fixed(NOW, java.time.ZoneOffset.UTC)
    }

    companion object {
        private val NOW: Instant = Instant.parse("2027-01-01T00:00:00Z")
        private const val VALID_WEAPONS =
            "[{\"code\":\"BASIC\",\"name\":\"기본\",\"damage\":100,\"rpm\":300,\"magazineSize\":30,\"reloadMs\":1500}]"
        private const val VALID_ENEMIES = "[{\"code\":\"DUMMY\",\"name\":\"적\",\"hp\":100,\"radiusM\":0.3}]"

    }

    private fun insertConfig(version: Int, publishedAt: Instant?) {
        jdbc.sql(
            """
            insert into game_configs (version, weapons, enemies, published_at)
            values (:version, :weapons::jsonb, :enemies::jsonb, :publishedAt)
            """.trimIndent(),
        )
            .param("weapons", VALID_WEAPONS)
            .param("enemies", VALID_ENEMIES)
            .param("version", version)
            .param("publishedAt", publishedAt?.atOffset(ZoneOffset.UTC))
            .update()
    }

    @Test
    fun `마이그레이션의 설정 중 최신(v4, P17 권총 17발 + v3의 적 4종과 스토리 챕터 1)을 API로 내려준다`() {
        mockMvc.get("/config/game").andExpect {
            status { isOk() }
            header { string("ETag", "\"4\"") }
            jsonPath("$.version") { value(4) }
            jsonPath("$.publishedAt") { value("2026-12-22T04:00:00Z") }
            jsonPath("$.weapons.length()") { value(1) }
            jsonPath("$.weapons[0].code") { value("P17") }
            jsonPath("$.weapons[0].name") { value("P17 권총") }
            jsonPath("$.weapons[0].magazineSize") { value(17) }
            jsonPath("$.weapons[0].damage") { value(100) }
            jsonPath("$.weapons[0].rpm") { value(300) }
            jsonPath("$.weapons[0].reloadMs") { value(1500) }
            jsonPath("$.enemies[0].code") { value("DUMMY") }
            jsonPath("$.enemies[0].radiusM") { value(0.3) }
            jsonPath("$.enemies.length()") { value(5) }
            jsonPath("$.enemies[4].role") { value("BOSS") }
            jsonPath("$.enemies[4].rankingWeight") { value(0) }
            jsonPath("$.stages.length()") { value(5) }
            jsonPath("$.stages[0].code") { value("1-1") }
            jsonPath("$.stages[0].briefing") { exists() }
            jsonPath("$.stages[4].waves[1].enemies[0].code") { value("BOSS") }
        }
    }

    @Test
    fun `행동 값이 없는 옛 설정(v2)은 기본값으로 읽는다`() {
        val dummy = repository.findPublishedVersion(2, NOW)!!.enemies[0]
        assertThat(dummy.role).isEqualTo("DRONE")
        assertThat(dummy.speedMps).isEqualTo(0.22)
        assertThat(dummy.rankingWeight).isEqualTo(1)
        assertThat(dummy.points).isEqualTo(100)
    }

    @Test
    fun `v4는 무기만 바꾸고 적·스테이지는 v3와 같다`() {
        val same = jdbc.sql(
            "select (a.enemies = b.enemies and a.stages = b.stages) from game_configs a, game_configs b where a.version = 3 and b.version = 4",
        ).query(Boolean::class.java).single()
        assertThat(same).isTrue()
    }

    @Test
    fun `첫 설정 v1은 스테이지가 비어 있다`() {
        assertThat(repository.findPublishedVersion(1, NOW)?.stages?.isEmpty).isTrue()
    }

    @Test
    fun `API도 고정 시각 기준으로 최신 배포 버전을 고른다`() {
        insertConfig(version = 5, publishedAt = NOW.minusSeconds(60))
        insertConfig(version = 6, publishedAt = NOW.plusSeconds(60))

        mockMvc.get("/config/game").andExpect {
            status { isOk() }
            header { string("ETag", "\"5\"") }
        }
    }

    @Test
    fun `배열이 아닌 JSON은 DB가 거절한다`() {
        val error = runCatching {
            jdbc.sql("insert into game_configs (version, weapons, enemies) values (9, '{}'::jsonb, '[]'::jsonb)").update()
        }.exceptionOrNull()

        assertThat(error).isNotNull()
    }

    @Test
    fun `값 규칙을 어긴 버전은 건너뛰고 그 아래 올바른 버전을 준다`() {
        val weaponWithZeroDamage =
            "[{\"code\":\"BASIC\",\"name\":\"기본\",\"damage\":0,\"rpm\":300,\"magazineSize\":30,\"reloadMs\":1500}]"
        val enemy = VALID_ENEMIES
        jdbc.sql(
            "insert into game_configs (version, weapons, enemies, published_at) values (5, :w::jsonb, :e::jsonb, :p)",
        ).param("w", weaponWithZeroDamage).param("e", enemy).param("p", NOW.minusSeconds(60).atOffset(ZoneOffset.UTC)).update()
        // 필드가 빠진 버전 (reloadMs 없음)
        jdbc.sql(
            "insert into game_configs (version, weapons, enemies, published_at) values (6, :w::jsonb, :e::jsonb, :p)",
        ).param("w", "[{\"code\":\"BASIC\",\"name\":\"기본\",\"damage\":100,\"rpm\":300,\"magazineSize\":30}]")
            .param("e", enemy).param("p", NOW.minusSeconds(30).atOffset(ZoneOffset.UTC)).update()

        assertThat(repository.findLatestPublished(NOW)?.version).isEqualTo(4)
    }

    @Test
    fun `배포 시각이 없거나 미래인 버전은 내려주지 않는다`() {
        val now = NOW
        insertConfig(version = 5, publishedAt = null)
        insertConfig(version = 6, publishedAt = now.plusSeconds(60))

        assertThat(repository.findLatestPublished(now)?.version).isEqualTo(4)
    }

    @Test
    fun `배포된 버전 중 가장 큰 버전을 내려준다`() {
        val now = NOW
        insertConfig(version = 5, publishedAt = now.minusSeconds(60))
        insertConfig(version = 6, publishedAt = now.plusSeconds(60))

        assertThat(repository.findLatestPublished(now)?.version).isEqualTo(5)
    }

    @Test
    fun `배포 전 시각에는 설정이 없다`() {
        assertThat(repository.findLatestPublished(Instant.parse("2026-01-01T00:00:00Z"))).isNull()
    }
}
