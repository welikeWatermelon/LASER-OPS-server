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
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * 인증 규칙. 로그인 없이 부를 수 있는 API는 [PUBLIC_PATHS]뿐이고, 나머지는 access token(JWT)이 필요하다.
 * 세션을 쓰지 않는 API 서버라 CSRF는 끈다. 규칙은 docs/contracts/auth.md
 */
@Configuration
@EnableConfigurationProperties(AuthProperties::class)
class SecurityConfig(private val properties: AuthProperties) {

    private val secretKey: SecretKey = SecretKeySpec(properties.jwtSecret.toByteArray(), "HmacSHA256")

    @Bean
    fun securityFilterChain(http: HttpSecurity, unauthorized: AuthenticationEntryPoint): SecurityFilterChain {
        http
            .csrf { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests {
                it.requestMatchers(*PUBLIC_PATHS).permitAll()
                it.anyRequest().authenticated()
            }
            .oauth2ResourceServer { it.jwt { }.authenticationEntryPoint(unauthorized) }
            .exceptionHandling { it.authenticationEntryPoint(unauthorized) }
        return http.build()
    }

    /** 토큰이 없거나 잘못됐을 때도 다른 API와 같은 에러 모양({code, message})으로 401을 준다 */
    @Bean
    fun unauthorizedEntryPoint(jsonMapper: JsonMapper) = AuthenticationEntryPoint { _, response, _ ->
        response.status = HttpStatus.UNAUTHORIZED.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        jsonMapper.writeValue(response.writer, ErrorResponse(code = "UNAUTHORIZED", message = "로그인이 필요합니다"))
    }

    @Bean
    fun jwtEncoder(): JwtEncoder = NimbusJwtEncoder(ImmutableSecret<SecurityContext>(secretKey))

    /** 만료 검사도 주입된 Clock으로 한다 (테스트에서 시각을 고정할 수 있게) */
    @Bean
    fun jwtDecoder(clock: Clock): JwtDecoder =
        NimbusJwtDecoder.withSecretKey(secretKey).macAlgorithm(MacAlgorithm.HS256).build().apply {
            setJwtValidator(JwtTimestampValidator().apply { setClock(clock) })
        }

    companion object {
        val PUBLIC_PATHS = arrayOf(
            "/health",
            "/actuator/health",
            "/config/game",
            "/auth/guest",
            "/auth/refresh",
            "/error",
        )
    }
}
