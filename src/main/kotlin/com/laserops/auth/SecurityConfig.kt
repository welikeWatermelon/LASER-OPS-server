package com.laserops.auth

import com.laserops.common.ErrorResponse
import com.nimbusds.jose.jwk.source.ImmutableSecret
import com.nimbusds.jose.proc.SecurityContext
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import jakarta.servlet.DispatcherType
import jakarta.servlet.http.HttpServletResponse
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * 인증 규칙. 로그인 없이 부를 수 있는 API는 [PUBLIC_PATHS]뿐이고, 나머지는 access token(JWT)이 필요하다.
 * 세션을 쓰지 않는 API 서버라 CSRF는 끈다. 규칙은 docs/contracts/auth.md
 */
@Configuration
@EnableConfigurationProperties(AuthProperties::class, SocialProperties::class)
class SecurityConfig(
    private val properties: AuthProperties,
    private val jsonMapper: JsonMapper,
) {

    private val secretKey: SecretKey = SecretKeySpec(properties.jwtSecret.toByteArray(), "HmacSHA256")

    @Bean
    fun securityFilterChain(http: HttpSecurity, unauthorized: AuthenticationEntryPoint): SecurityFilterChain {
        http
            .csrf { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests {
                it.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                it.requestMatchers(*PUBLIC_PATHS).permitAll()
                // 운영 정보(actuator)는 헬스 체크 말고는 로그인한 게스트에게도 막는다
                it.requestMatchers("/actuator/**").denyAll()
                it.anyRequest().authenticated()
            }
            .oauth2ResourceServer {
                it.jwt { }
                it.bearerTokenResolver(bearerTokenResolver())
                it.authenticationEntryPoint(unauthorized)
            }
            .exceptionHandling {
                it.authenticationEntryPoint(unauthorized)
                it.accessDeniedHandler { _, response, _ ->
                    writeError(response, HttpStatus.FORBIDDEN, ErrorResponse(code = "FORBIDDEN", message = "접근할 수 없습니다"))
                }
            }
        return http.build()
    }

    /**
     * 공개 API에서는 Authorization 헤더를 읽지 않는다. 앱이 만료된 access token을 붙인 채
     * /auth/refresh를 불러도 401이 나지 않게 하기 위해서다 (안 그러면 앱이 계정을 버린다).
     */
    private fun bearerTokenResolver(): BearerTokenResolver {
        val default = DefaultBearerTokenResolver()
        val publicMatchers = PUBLIC_PATHS.map { PathPatternRequestMatcher.pathPattern(it) }
        return BearerTokenResolver { request ->
            if (publicMatchers.any { it.matches(request) }) null else default.resolve(request)
        }
    }

    /** 토큰이 없거나 잘못됐을 때도 다른 API와 같은 에러 모양({code, message})으로 401을 준다 */
    @Bean
    fun unauthorizedEntryPoint() = AuthenticationEntryPoint { _, response, _ ->
        writeError(response, HttpStatus.UNAUTHORIZED, ErrorResponse(code = "UNAUTHORIZED", message = "로그인이 필요합니다"))
    }

    private fun writeError(response: HttpServletResponse, status: HttpStatus, body: ErrorResponse) {
        response.status = status.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        jsonMapper.writeValue(response.writer, body)
    }

    @Bean
    fun jwtEncoder(): JwtEncoder = NimbusJwtEncoder(ImmutableSecret<SecurityContext>(secretKey))

    /** 만료 검사도 주입된 Clock으로 한다 (테스트에서 시각을 고정할 수 있게). 발급자(iss)도 확인한다 */
    @Bean
    fun jwtDecoder(clock: Clock): JwtDecoder =
        NimbusJwtDecoder.withSecretKey(secretKey).macAlgorithm(MacAlgorithm.HS256).build().apply {
            setJwtValidator(
                DelegatingOAuth2TokenValidator(
                    JwtTimestampValidator().apply { setClock(clock) },
                    JwtIssuerValidator(TokenIssuer.ISSUER),
                ),
            )
        }

    companion object {
        val PUBLIC_PATHS = arrayOf(
            "/health",
            "/actuator/health",
            "/config/game",
            "/auth/guest",
            "/auth/refresh",
            "/auth/social",
            "/auth/logout",
            // 결과 공유 페이지 (DUEL-06): 링크를 받은 사람이 로그인 없이 본다
            "/s/**",
        )
    }
}
