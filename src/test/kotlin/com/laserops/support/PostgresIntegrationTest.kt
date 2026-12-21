package com.laserops.support

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

/**
 * 실제 PostgreSQL·Redis로 도는 통합 테스트의 부모. Docker 없이 도는 임베디드 PostgreSQL을
 * 테스트 JVM 전체에서 하나만 띄워 같이 쓴다 (JVM이 끝날 때 같이 내려간다). Redis는 [TestRedis] 참고.
 * 테이블은 Flyway가 만든다. 테스트끼리 데이터가 섞이지 않게 id·값을 매번 새로 만든다.
 */
abstract class PostgresIntegrationTest {

    companion object {
        const val TEST_JWT_SECRET = "test-only-secret-for-integration-32b!!"

        private val postgres: EmbeddedPostgres by lazy { EmbeddedPostgres.start() }

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { postgres.getJdbcUrl("postgres", "postgres") }
            registry.add("spring.datasource.username") { "postgres" }
            registry.add("spring.datasource.password") { "postgres" }
            registry.add("laserops.auth.jwt-secret") { TEST_JWT_SECRET }
            registry.add("spring.data.redis.host") { "localhost" }
            registry.add("spring.data.redis.port") { TestRedis.port }
            registry.add("spring.data.redis.database") { TestRedis.database }
        }
    }
}
