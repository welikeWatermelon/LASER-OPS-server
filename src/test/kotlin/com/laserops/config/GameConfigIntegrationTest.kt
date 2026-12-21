package com.laserops.config

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.ZoneOffset

/**
 * Flyway 마이그레이션 → 저장소 → API까지 실제 PostgreSQL로 확인한다.
 * Docker 없이 도는 임베디드 PostgreSQL을 쓴다. 각 테스트는 끝나면 롤백된다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class GameConfigIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val repository: GameConfigRepository,
    @Autowired private val jdbc: JdbcClient,
) {

    companion object {
        private val postgres: EmbeddedPostgres = EmbeddedPostgres.start()

        @JvmStatic
        @DynamicPropertySource
        fun datasource(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { postgres.getJdbcUrl("postgres", "postgres") }
            registry.add("spring.datasource.username") { "postgres" }
            registry.add("spring.datasource.password") { "postgres" }
        }

        @JvmStatic
        @AfterAll
        fun stop() = postgres.close()
    }

    private fun insertConfig(version: Int, publishedAt: Instant?) {
        jdbc.sql(
            """
            insert into game_configs (version, weapons, enemies, published_at)
            values (:version, '[]'::jsonb, '[]'::jsonb, :publishedAt)
            """.trimIndent(),
        )
            .param("version", version)
            .param("publishedAt", publishedAt?.atOffset(ZoneOffset.UTC))
            .update()
    }

    @Test
    fun `마이그레이션의 첫 설정을 API로 내려준다`() {
        mockMvc.get("/config/game").andExpect {
            status { isOk() }
            header { string("ETag", "\"1\"") }
            jsonPath("$.version") { value(1) }
            jsonPath("$.publishedAt") { value("2026-12-21T00:00:00Z") }
            jsonPath("$.weapons[0].code") { value("BASIC") }
            jsonPath("$.weapons[0].reloadMs") { value(1500) }
            jsonPath("$.enemies[0].code") { value("DUMMY") }
            jsonPath("$.enemies[0].radiusM") { value(0.3) }
            jsonPath("$.stages") { isEmpty() }
        }
    }

    @Test
    fun `배포 시각이 없거나 미래인 버전은 내려주지 않는다`() {
        val now = Instant.parse("2027-01-01T00:00:00Z")
        insertConfig(version = 2, publishedAt = null)
        insertConfig(version = 3, publishedAt = now.plusSeconds(60))

        assertThat(repository.findLatestPublished(now)?.version).isEqualTo(1)
    }

    @Test
    fun `배포된 버전 중 가장 큰 버전을 내려준다`() {
        val now = Instant.parse("2027-01-01T00:00:00Z")
        insertConfig(version = 2, publishedAt = now.minusSeconds(60))
        insertConfig(version = 3, publishedAt = now.plusSeconds(60))

        assertThat(repository.findLatestPublished(now)?.version).isEqualTo(2)
    }

    @Test
    fun `배포 전 시각에는 설정이 없다`() {
        assertThat(repository.findLatestPublished(Instant.parse("2026-01-01T00:00:00Z"))).isNull()
    }
}
