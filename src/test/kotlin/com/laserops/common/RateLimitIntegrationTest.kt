package com.laserops.common

import com.laserops.support.PostgresIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper

/** 요청 횟수 제한 (docs/contracts/rate-limit.md). 실제 Redis 카운터로 확인한다 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = ["laserops.rate-limit.enabled=true"])
@org.springframework.context.annotation.Import(RateLimitIntegrationTest.FixedClock::class)
class RateLimitIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val redis: StringRedisTemplate,
) : PostgresIntegrationTest() {


    /** 시계를 고정해 테스트 중에 분이 바뀌어 카운터가 초기화되지 않게 한다 */
    @org.springframework.boot.test.context.TestConfiguration
    class FixedClock {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        fun fixedClock(): java.time.Clock = java.time.Clock.fixed(java.time.Instant.parse("2027-01-01T00:00:10Z"), java.time.ZoneOffset.UTC)
    }

    @BeforeEach
    fun resetCounters() {
        redis.keys("rate:*").takeIf { it.isNotEmpty() }?.let { redis.delete(it) }
    }

    private fun guestToken(ip: String): String {
        val body = mockMvc.post("/auth/guest") { with { it.remoteAddr = ip; it } }.andReturn().response.contentAsString
        return jsonMapper.readTree(body)["tokens"]["accessToken"].asString()
    }

    @Test
    fun `게스트는 IP마다 한 시간에 100개까지, 넘으면 429와 Retry-After`() {
        repeat(100) { guestToken("10.0.0.1") }
        val response = mockMvc.post("/auth/guest") { with { it.remoteAddr = "10.0.0.1"; it } }.andReturn().response
        assertThat(response.status).isEqualTo(429)
        assertThat(jsonMapper.readTree(response.contentAsString)["code"].asString()).isEqualTo("TOO_MANY_REQUESTS")
        assertThat(response.getHeader("Retry-After")!!.toLong()).isEqualTo(3590L)
        // 다른 IP는 영향 없음
        assertThat(mockMvc.post("/auth/guest") { with { it.remoteAddr = "10.0.0.2"; it } }.andReturn().response.status).isEqualTo(201)
    }

    @Test
    fun `방 코드 조회는 사용자마다 1분에 20번까지`() {
        val token = guestToken("10.0.1.1")
        repeat(20) {
            val status = mockMvc.get("/rooms/%04d".format(it)) { header("Authorization", "Bearer $token") }.andReturn().response.status
            assertThat(status).isEqualTo(404)
        }
        val blocked = mockMvc.get("/rooms/9999") { header("Authorization", "Bearer $token") }.andReturn().response
        assertThat(blocked.status).isEqualTo(429)
        // 다른 사용자는 영향 없음
        val other = guestToken("10.0.1.2")
        assertThat(mockMvc.get("/rooms/9999") { header("Authorization", "Bearer $other") }.andReturn().response.status).isEqualTo(404)
    }

    @Test
    fun `방 만들기는 사용자마다 1분에 10번까지`() {
        val token = guestToken("10.0.2.1")
        repeat(10) {
            val status = mockMvc.post("/rooms") {
                header("Authorization", "Bearer $token")
                contentType = MediaType.APPLICATION_JSON
                content = """{"mode":"DUEL"}"""
            }.andReturn().response.status
            assertThat(status).isEqualTo(201)
        }
        val blocked = mockMvc.post("/rooms") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"mode":"DUEL"}"""
        }.andReturn().response
        assertThat(blocked.status).isEqualTo(429)
    }

    @Test
    fun `인코딩한 경로로 우회하지 못한다`() {
        repeat(100) { guestToken("10.0.3.1") }
        val encoded = mockMvc.perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(java.net.URI.create("/auth/gu%65st"))
                .with { it.remoteAddr = "10.0.3.1"; it },
        ).andReturn().response
        assertThat(encoded.status).isEqualTo(429)
    }

    @Test
    fun `IPv6는 같은 64비트 앞부분이면 같은 곳으로 센다`() {
        assertThat(RateLimitFilter.clientKey("2001:db8:1:2:aaaa::1")).isEqualTo(RateLimitFilter.clientKey("2001:db8:1:2:bbbb::9"))
        assertThat(RateLimitFilter.clientKey("2001:db8:1:3::1")).isNotEqualTo(RateLimitFilter.clientKey("2001:db8:1:2::1"))
        assertThat(RateLimitFilter.clientKey("10.0.0.1")).isEqualTo("10.0.0.1")
    }
}
