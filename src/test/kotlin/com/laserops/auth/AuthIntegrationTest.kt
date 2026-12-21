package com.laserops.auth

import com.laserops.support.MutableClock
import com.laserops.support.PostgresIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 게스트 시작 → /me → refresh 회전·재사용 감지·만료까지 실제 PostgreSQL로 확인한다 (docs/contracts/auth.md) */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AuthIntegrationTest.ClockConfig::class)
class AuthIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val clock: MutableClock,
    @Autowired private val authService: AuthService,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val userRepository: UserRepository,
    @Autowired transactionManager: PlatformTransactionManager,
) : PostgresIntegrationTest() {

    private val transactions = TransactionTemplate(transactionManager)

    @TestConfiguration
    class ClockConfig {
        @Bean
        @Primary
        fun mutableClock() = MutableClock(Instant.parse("2027-01-01T00:00:00Z"))
    }


    private fun startGuest(): JsonNode {
        val body = mockMvc.post("/auth/guest").andExpect { status { isCreated() } }
            .andReturn().response.contentAsString
        return jsonMapper.readTree(body)
    }

    private fun refresh(token: String) = mockMvc.post("/auth/refresh") {
        contentType = MediaType.APPLICATION_JSON
        content = """{"refreshToken": "$token"}"""
    }

    private fun me(accessToken: String?) = mockMvc.get("/me") {
        if (accessToken != null) header("Authorization", "Bearer $accessToken")
    }

    private val JsonNode.accessToken get() = this["tokens"]["accessToken"].asString()
    private val JsonNode.refreshToken get() = this["tokens"]["refreshToken"].asString()

    @Test
    fun `게스트를 시작하면 계정과 토큰을 주고, 그 토큰으로 내 정보를 본다`() {
        val guest = startGuest()

        assertThat(guest["user"]["isGuest"].asBoolean()).isTrue()
        assertThat(guest["user"]["nickname"].asString()).matches("게스트\\d{8}")
        assertThat(guest["tokens"]["accessTokenExpiresAt"].asString()).isEqualTo(clock.instant().plus(Duration.ofHours(1)).toString())

        me(guest.accessToken).andExpect {
            status { isOk() }
            jsonPath("$.id") { value(guest["user"]["id"].asString()) }
            jsonPath("$.nickname") { value(guest["user"]["nickname"].asString()) }
            jsonPath("$.isGuest") { value(true) }
        }
    }

    @Test
    fun `토큰이 없거나 엉터리면 같은 에러 모양으로 401`() {
        me(null).andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("UNAUTHORIZED") }
        }
        me("not-a-jwt").andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("UNAUTHORIZED") }
        }
    }

    @Test
    fun `다른 키로 서명한 토큰은 401`() {
        val forged = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIwMDAwMDAwMC0wMDAwLTAwMDAtMDAwMC0wMDAwMDAwMDAwMDAiLCJleHAiOjk5OTk5OTk5OTl9." +
            "c2lnbmF0dXJlLW1hZGUtd2l0aC1hbm90aGVyLWtleQ"
        me(forged).andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `access token은 1시간 뒤 만료된다 (시계 오차 1분 허용)`() {
        val guest = startGuest()
        clock.advance(Duration.ofMinutes(60))
        me(guest.accessToken).andExpect { status { isOk() } }

        clock.advance(Duration.ofMinutes(2))

        me(guest.accessToken).andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `refresh하면 새 토큰 쌍을 주고, 옛 refresh token은 더 못 쓴다`() {
        val guest = startGuest()

        val renewed = jsonMapper.readTree(
            refresh(guest.refreshToken).andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )
        assertThat(renewed["user"]["id"].asString()).isEqualTo(guest["user"]["id"].asString())
        assertThat(renewed.refreshToken).isNotEqualTo(guest.refreshToken)
        me(renewed.accessToken).andExpect { status { isOk() } }

        refresh(guest.refreshToken).andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("INVALID_REFRESH_TOKEN") }
        }
    }

    @Test
    fun `이미 쓴 refresh token이 다시 오면 같은 로그인의 새 토큰까지 무효가 된다`() {
        val guest = startGuest()
        val renewed = jsonMapper.readTree(refresh(guest.refreshToken).andReturn().response.contentAsString)

        // 10초가 지난 뒤 훔친 옛 토큰을 누군가 쓴다
        clock.advance(Duration.ofSeconds(11))
        refresh(guest.refreshToken).andExpect { status { isUnauthorized() } }

        // 정상 사용자가 가진 새 토큰도 이제 안 된다
        refresh(renewed.refreshToken).andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `다른 게스트의 토큰 묶음은 영향을 받지 않는다`() {
        val victim = startGuest()
        val other = startGuest()
        refresh(victim.refreshToken)
        clock.advance(Duration.ofSeconds(11))
        refresh(victim.refreshToken) // 재사용 → victim 묶음만 무효

        refresh(other.refreshToken).andExpect { status { isOk() } }
    }

    @Test
    fun `refresh token은 60일 뒤 만료된다`() {
        val guest = startGuest()
        clock.advance(Duration.ofDays(60))

        refresh(guest.refreshToken).andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `모르는 refresh token은 401, 비었거나 본문이 없으면 400`() {
        refresh("unknown-token").andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("INVALID_REFRESH_TOKEN") }
        }
        refresh("").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("BAD_REQUEST") }
        }
        mockMvc.post("/auth/refresh") { contentType = MediaType.APPLICATION_JSON }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("BAD_REQUEST") }
        }
        refresh("x".repeat(129)).andExpect { status { isBadRequest() } }
    }

    @Test
    fun `탈퇴한 계정은 refresh도 내 정보도 401`() {
        val guest = startGuest()
        jdbc.sql("update users set deleted_at = :now where id = :id::uuid")
            .param("now", OffsetDateTime.now(ZoneOffset.UTC))
            .param("id", guest["user"]["id"].asString())
            .update()

        refresh(guest.refreshToken).andExpect { status { isUnauthorized() } }
        me(guest.accessToken).andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `refresh token 원문은 DB에 남지 않는다`() {
        val guest = startGuest()
        val stored = jdbc.sql("select count(*) from refresh_tokens where token_hash = :raw")
            .param("raw", guest.refreshToken)
            .query(Long::class.java)
            .single()

        assertThat(stored).isZero()
    }

    @Test
    fun `같은 refresh token으로 동시에 두 번 요청해도 하나만 성공한다`() {
        val token = authService.startGuest().tokens.refreshToken
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        try {
            val results = List(2) {
                pool.submit<AuthResult?> {
                    start.await()
                    authService.refresh(token)
                }
            }
            start.countDown()
            val winners = results.mapNotNull { it.get(10, TimeUnit.SECONDS) }

            assertThat(winners).hasSize(1)
            // 진 요청 때문에 이긴 요청이 받은 새 토큰까지 무효가 되면 안 된다
            assertThat(authService.refresh(winners.single().tokens.refreshToken)).isNotNull()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `10초 안에 같은 토큰이 다시 오면 401만 주고 새 토큰은 살려둔다 (중복 요청)`() {
        val guest = startGuest()
        val renewed = jsonMapper.readTree(refresh(guest.refreshToken).andReturn().response.contentAsString)

        clock.advance(Duration.ofSeconds(3))
        refresh(guest.refreshToken).andExpect { status { isUnauthorized() } }

        refresh(renewed.refreshToken).andExpect { status { isOk() } }
    }

    @Test
    fun `만료된 access token을 헤더에 달고 refresh해도 된다`() {
        val guest = startGuest()
        clock.advance(Duration.ofHours(2))

        mockMvc.post("/auth/refresh") {
            header("Authorization", "Bearer ${guest.accessToken}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"refreshToken": "${guest.refreshToken}"}"""
        }.andExpect { status { isOk() } }

        mockMvc.post("/auth/guest") { header("Authorization", "Bearer garbage") }.andExpect { status { isCreated() } }
        mockMvc.get("/config/game") { header("Authorization", "Bearer ${guest.accessToken}") }.andExpect { status { isOk() } }
    }

    @Test
    fun `actuator는 헬스 체크 말고는 로그인해도 막힌다`() {
        val guest = startGuest()

        mockMvc.get("/actuator") { header("Authorization", "Bearer ${guest.accessToken}") }.andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("FORBIDDEN") }
        }
        // 헬스 체크는 로그인 없이 닿는다 (테스트에는 Redis가 없어서 DOWN=503이 정상)
        val healthStatus = mockMvc.get("/actuator/health").andReturn().response.status
        assertThat(healthStatus).isNotIn(401, 403)
    }

    @Test
    fun `닉네임이 겹쳐도 같은 트랜잭션에서 다른 닉네임으로 다시 넣을 수 있다`() {
        val now = clock.instant()
        val taken = "겹침" + UUID.randomUUID().toString().take(8)
        transactions.execute {
            assertThat(userRepository.insertGuestIfNicknameFree(UUID.randomUUID(), taken, now)).isNotNull()
            assertThat(userRepository.insertGuestIfNicknameFree(UUID.randomUUID(), taken, now)).isNull()
            assertThat(userRepository.insertGuestIfNicknameFree(UUID.randomUUID(), taken + "b", now)).isNotNull()
        }
    }

    @Test
    fun `공개 API는 토큰 없이 부를 수 있다`() {
        mockMvc.get("/config/game").andExpect { status { isOk() } }
        mockMvc.get("/health").andExpect { status { isOk() } }
    }
}
