package com.laserops.common

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration

@ConfigurationProperties("laserops.rate-limit")
data class RateLimitProperties(
    /** 통합 테스트처럼 한 주소에서 계정을 많이 만드는 곳에서는 끈다 */
    val enabled: Boolean = true,
)

@Configuration
@EnableConfigurationProperties(RateLimitProperties::class)
class RateLimitConfig {
    /**
     * 인증(Spring Security) 필터 뒤에 둔다. 그래야 로그인한 요청을 사용자마다 셀 수 있다.
     * 로그인이 필요한데 토큰이 없는 요청은 인증 필터가 먼저 401로 끝낸다
     */
    @Bean
    fun rateLimitFilterRegistration(filter: RateLimitFilter) = FilterRegistrationBean(filter).apply {
        order = SecurityFilterProperties.DEFAULT_FILTER_ORDER + 10
    }
}

/**
 * 요청 횟수 제한 규칙 하나. [key]가 같은 요청은 [window] 동안 [limit]번까지만 받는다.
 * 사용자(로그인했으면 사용자 id, 아니면 IP)마다 따로 센다.
 */
data class RateRule(
    val name: String,
    val method: String?,
    val path: Regex,
    val limit: Int,
    val window: Duration,
    /** true면 로그인했어도 IP로 센다 (계정을 새로 만들어 피하는 것을 막을 때) */
    val perIp: Boolean = false,
)

/**
 * 고정 창(fixed window) 방식 카운터. Redis에 `rate:{규칙}:{대상}:{창 번호}`로 센다.
 * Redis가 죽으면 막지 않고 통과시킨다 (서비스가 멈추는 것보다 낫다).
 */
@Component
class RateLimiter(private val redis: StringRedisTemplate, private val clock: Clock) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 받아도 되면 null, 넘었으면 다시 시도할 수 있을 때까지 남은 초 */
    fun tryAcquire(rule: RateRule, subject: String): Long? {
        val windowMs = rule.window.toMillis()
        val now = clock.millis()
        val windowIndex = now / windowMs
        val key = "rate:${rule.name}:$subject:$windowIndex"
        val count = try {
            redis.execute(INCR_WITH_TTL, listOf(key), (rule.window.seconds + 1).toString()) ?: return null
        } catch (e: Exception) {
            log.warn("요청 횟수 제한 확인 실패 (통과시킴): rule={}", rule.name, e)
            return null
        }
        if (count <= rule.limit) return null
        return ((windowIndex + 1) * windowMs - now + 999) / 1000
    }

    private companion object {
        val INCR_WITH_TTL: RedisScript<Long> = RedisScript.of(
            """
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
            return count
            """.trimIndent(),
            Long::class.java,
        )
    }
}

/**
 * HTTP 요청 횟수 제한 (서버 이슈 #17). 계약: docs/contracts/rate-limit.md
 * 인증 필터 뒤에서 돌아, 로그인한 요청은 사용자마다, 아니면 IP마다 센다.
 * 넘으면 429 `{ "code": "TOO_MANY_REQUESTS" }`와 `Retry-After`(초).
 */
@Component
class RateLimitFilter(
    // 웹 계층만 띄우는 테스트(@WebMvcTest)에는 Redis·설정이 없어서, 있을 때만 쓴다
    private val limiterProvider: ObjectProvider<RateLimiter>,
    private val propertiesProvider: ObjectProvider<RateLimitProperties>,
    private val jsonMapper: JsonMapper,
) : OncePerRequestFilter() {

    override fun shouldNotFilter(request: HttpServletRequest) =
        propertiesProvider.ifAvailable?.enabled != true || limiterProvider.ifAvailable == null

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val limiter = limiterProvider.getObject()
        val path = request.requestURI.removePrefix(request.contextPath)
        val userId = SecurityContextHolder.getContext().authentication
            ?.takeIf { it.isAuthenticated && it.name != "anonymousUser" }?.name
        val ip = request.remoteAddr ?: "unknown"

        for (rule in RULES) {
            if (rule.method != null && !rule.method.equals(request.method, ignoreCase = true)) continue
            if (!rule.path.matches(path)) continue
            val subject = if (rule.perIp || userId == null) "ip:$ip" else "user:$userId"
            val retryAfter = limiter.tryAcquire(rule, subject) ?: continue
            response.status = HttpStatus.TOO_MANY_REQUESTS.value()
            response.setHeader("Retry-After", retryAfter.toString())
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.characterEncoding = "UTF-8"
            response.writer.write(
                jsonMapper.writeValueAsString(ErrorResponse(code = "TOO_MANY_REQUESTS", message = "요청이 너무 많아요. ${retryAfter}초 뒤에 다시 시도해 주세요")),
            )
            return
        }
        chain.doFilter(request, response)
    }

    companion object {
        /** 위에서부터 모두 검사한다. 하나라도 넘으면 429 */
        val RULES = listOf(
            // 게스트를 마구 만들어 방 코드·닉네임을 고갈시키는 것 막기
            RateRule("guest-create", "POST", Regex("^/auth/guest$"), limit = 20, window = Duration.ofHours(1), perIp = true),
            RateRule("token-refresh", "POST", Regex("^/auth/refresh$"), limit = 30, window = Duration.ofMinutes(1), perIp = true),
            // 방 만들기: 사용자마다, 그리고 IP마다 (계정을 바꿔 가며 만드는 것)
            RateRule("room-create", "POST", Regex("^/rooms$"), limit = 10, window = Duration.ofMinutes(1)),
            RateRule("room-create-ip", "POST", Regex("^/rooms$"), limit = 30, window = Duration.ofMinutes(1), perIp = true),
            // 4자리 코드 훑기 막기
            RateRule("room-lookup", "GET", Regex("^/rooms/[^/]+$"), limit = 20, window = Duration.ofMinutes(1)),
            RateRule("room-join", "POST", Regex("^/rooms/[^/]+/join$"), limit = 20, window = Duration.ofMinutes(1)),
            // 같은 사람의 랭킹 기록 반복 제출 (ranking.md 나중에 할 것)
            RateRule("ranking-submit", "POST", Regex("^/ranking/runs$"), limit = 30, window = Duration.ofMinutes(10)),
            // 그 밖의 모든 요청
            RateRule("any", null, Regex("^/.*$"), limit = 300, window = Duration.ofMinutes(1)),
        )
    }
}

/**
 * WebSocket으로 앱이 보내는 프레임(SEND) 수 제한. 사람마다 초당 [SEND_PER_SECOND]개, 한 번에 [SEND_BURST]개까지.
 * 넘는 프레임은 버린다. 발사(FIRE)는 경기 판정에서 연사 속도로 따로 묶는다.
 */
@Component
@org.springframework.core.annotation.Order(5)
class StompSendRateGuard(private val clock: Clock) : InboundStompInterceptor {
    private class Bucket(var tokens: Double, var updatedAt: Long)

    private val buckets = java.util.concurrent.ConcurrentHashMap<String, Bucket>()

    override fun preSend(message: org.springframework.messaging.Message<*>, channel: org.springframework.messaging.MessageChannel): org.springframework.messaging.Message<*>? {
        val accessor = org.springframework.messaging.support.MessageHeaderAccessor.getAccessor(
            message,
            org.springframework.messaging.simp.stomp.StompHeaderAccessor::class.java,
        ) ?: return message
        if (accessor.command == org.springframework.messaging.simp.stomp.StompCommand.DISCONNECT) {
            accessor.user?.name?.let { buckets.remove(it) }
            return message
        }
        if (accessor.command != org.springframework.messaging.simp.stomp.StompCommand.SEND) return message
        val name = accessor.user?.name ?: return message
        return message.takeIf { take(name) }
    }

    fun take(key: String): Boolean {
        val now = clock.millis()
        var allowed = false
        buckets.compute(key) { _, existing ->
            val bucket = existing ?: Bucket(SEND_BURST.toDouble(), now)
            bucket.tokens = minOf(SEND_BURST.toDouble(), bucket.tokens + (now - bucket.updatedAt).coerceAtLeast(0) * SEND_PER_SECOND / 1000.0)
            bucket.updatedAt = now
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0
                allowed = true
            }
            bucket
        }
        return allowed
    }

    companion object {
        const val SEND_PER_SECOND = 20.0
        const val SEND_BURST = 40
    }
}
