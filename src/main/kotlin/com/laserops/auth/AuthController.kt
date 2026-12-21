package com.laserops.auth

import com.laserops.common.ErrorResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class UserResponse(val id: UUID, val nickname: String, val isGuest: Boolean, val createdAt: Instant) {
    companion object {
        fun of(user: UserAccount) = UserResponse(user.id, user.nickname, user.isGuest, user.createdAt)
    }
}

data class AuthResponse(val user: UserResponse, val tokens: AuthTokens) {
    companion object {
        fun of(result: AuthResult) = AuthResponse(UserResponse.of(result.user), result.tokens)
    }
}

data class RefreshRequest(@field:NotBlank @field:Size(max = 128) val refreshToken: String?)

/** 계약: docs/contracts/auth.md */
@RestController
class AuthController(private val authService: AuthService) {

    @PostMapping("/auth/guest")
    fun startGuest(): ResponseEntity<AuthResponse> =
        ResponseEntity.status(HttpStatus.CREATED).body(AuthResponse.of(authService.startGuest()))

    @PostMapping("/auth/refresh")
    fun refresh(@Valid @RequestBody request: RefreshRequest): ResponseEntity<Any> {
        val result = authService.refresh(request.refreshToken!!)
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ErrorResponse(code = "INVALID_REFRESH_TOKEN", message = "다시 로그인해 주세요"))
        return ResponseEntity.ok(AuthResponse.of(result))
    }

    @GetMapping("/me")
    fun me(@AuthenticationPrincipal jwt: Jwt): ResponseEntity<Any> {
        // 토큰은 유효한데 그사이 탈퇴한 계정이면 401로 다시 로그인하게 한다
        val userId = runCatching { UUID.fromString(jwt.subject) }.getOrNull()
        val user = userId?.let(authService::findActiveUser)
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ErrorResponse(code = "UNAUTHORIZED", message = "로그인이 필요합니다"))
        return ResponseEntity.ok(UserResponse.of(user))
    }
}
