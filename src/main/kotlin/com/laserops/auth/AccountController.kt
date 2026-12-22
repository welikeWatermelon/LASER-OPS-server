package com.laserops.auth

import com.laserops.common.ErrorResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.text.Normalizer
import java.util.UUID

data class SocialRequest(
    @field:NotBlank val provider: String?,
    /** 제공자 SDK가 준 OIDC id_token */
    @field:NotBlank @field:Size(max = 8192) val idToken: String?,
    /** 앱이 SDK에 넘긴 nonce (원문). 보냈으면 토큰과 맞아야 한다 (앱 SDK와 토큰을 묶는 용도) */
    @field:Size(min = 1, max = 256) val nonce: String?,
)

data class SocialAuthResponse(val user: UserResponse, val tokens: AuthTokens, val created: Boolean)

data class LinkResponse(val user: UserResponse, val providers: List<SocialProvider>)

data class NicknameRequest(@field:NotBlank @field:Size(max = 64) val nickname: String?)

/** 계약: docs/contracts/auth.md 소셜 로그인·계정 */
@RestController
class AccountController(
    private val authService: AuthService,
    private val verifier: IdTokenVerifier,
    private val replayGuard: IdTokenReplayGuard,
) {

    @PostMapping("/auth/social")
    fun social(@Valid @RequestBody request: SocialRequest): ResponseEntity<Any> {
        val identity = when (val check = verify(request)) {
            is Verified -> check.identity
            is Rejected -> return check.response
        }
        val (result, created) = authService.signInWithSocial(identity)
        return ResponseEntity.status(if (created) HttpStatus.CREATED else HttpStatus.OK)
            .body(SocialAuthResponse(UserResponse.of(result.user), result.tokens, created))
    }

    @PostMapping("/auth/link")
    fun link(@AuthenticationPrincipal jwt: Jwt, @Valid @RequestBody request: SocialRequest): ResponseEntity<Any> {
        val userId = userId(jwt) ?: return unauthorized()
        val identity = when (val check = verify(request)) {
            is Verified -> check.identity
            is Rejected -> return check.response
        }
        return when (val outcome = authService.link(userId, identity)) {
            is LinkOutcome.Linked -> ResponseEntity.ok(LinkResponse(UserResponse.of(outcome.user), authService.linkedProviders(userId)))
            LinkOutcome.IdentityInUse -> error(HttpStatus.CONFLICT, "IDENTITY_IN_USE", "이 소셜 계정은 다른 LASER OPS 계정에 연결돼 있어요")
            LinkOutcome.ProviderAlreadyLinked -> error(HttpStatus.CONFLICT, "PROVIDER_ALREADY_LINKED", "이미 같은 종류의 계정이 연결돼 있어요")
            LinkOutcome.UserNotFound -> unauthorized()
        }
    }

    @PatchMapping("/me")
    fun changeNickname(@AuthenticationPrincipal jwt: Jwt, @Valid @RequestBody request: NicknameRequest): ResponseEntity<Any> {
        val userId = userId(jwt) ?: return unauthorized()
        val nickname = when (val check = checkNickname(request.nickname!!)) {
            is NicknameCheck.Ok -> check.nickname
            NicknameCheck.BadFormat -> return error(HttpStatus.BAD_REQUEST, "BAD_NICKNAME", "닉네임은 한글·영문·숫자·_ 2~12자예요")
            NicknameCheck.Reserved -> return error(HttpStatus.BAD_REQUEST, "RESERVED_NICKNAME", "게스트·탈퇴·운영자·admin으로 시작하거나 요원+숫자인 닉네임은 쓸 수 없어요")
        }
        return when (authService.changeNickname(userId, nickname)) {
            NicknameOutcome.CHANGED -> authService.findActiveUser(userId)?.let { ResponseEntity.ok<Any>(UserResponse.of(it)) } ?: unauthorized()
            NicknameOutcome.TAKEN -> error(HttpStatus.CONFLICT, "NICKNAME_TAKEN", "이미 쓰는 닉네임이에요")
            NicknameOutcome.USER_NOT_FOUND -> unauthorized()
        }
    }

    @PostMapping("/auth/logout")
    fun logout(@Valid @RequestBody request: RefreshRequest): ResponseEntity<Void> {
        authService.logout(request.refreshToken!!)
        return ResponseEntity.noContent().build()
    }

    @DeleteMapping("/me")
    fun delete(@AuthenticationPrincipal jwt: Jwt): ResponseEntity<Any> {
        val userId = userId(jwt) ?: return unauthorized()
        if (!authService.deleteAccount(userId)) return unauthorized()
        return ResponseEntity.noContent().build()
    }

    private sealed interface Check
    private data class Verified(val identity: VerifiedIdentity) : Check
    private data class Rejected(val response: ResponseEntity<Any>) : Check

    private fun verify(request: SocialRequest): Check {
        val provider = runCatching { SocialProvider.valueOf(request.provider!!) }.getOrNull()
            ?: return Rejected(error(HttpStatus.BAD_REQUEST, "UNKNOWN_PROVIDER", "provider는 APPLE, GOOGLE, KAKAO예요"))
        return when (val check = verifier.verify(provider, request.idToken!!, request.nonce)) {
            is IdTokenCheck.Valid ->
                if (replayGuard.firstUse(VerifiedToken(check.identity, request.idToken, check.expiresAt))) {
                    Verified(check.identity)
                } else {
                    Rejected(error(HttpStatus.UNAUTHORIZED, "INVALID_ID_TOKEN", "이미 쓴 로그인이에요. 다시 로그인해 주세요"))
                }
            IdTokenCheck.Disabled -> Rejected(error(HttpStatus.SERVICE_UNAVAILABLE, "PROVIDER_NOT_CONFIGURED", "아직 이 로그인을 쓸 수 없어요"))
            IdTokenCheck.Unavailable -> Rejected(error(HttpStatus.SERVICE_UNAVAILABLE, "PROVIDER_UNAVAILABLE", "로그인 서비스에 잠시 연결할 수 없어요. 잠시 후 다시 시도해 주세요"))
            IdTokenCheck.Invalid -> Rejected(error(HttpStatus.UNAUTHORIZED, "INVALID_ID_TOKEN", "로그인을 확인하지 못했어요. 다시 시도해 주세요"))
        }
    }

    private fun userId(jwt: Jwt): UUID? =
        runCatching { UUID.fromString(jwt.subject) }.getOrNull()?.takeIf { authService.findActiveUser(it) != null }

    private fun unauthorized(): ResponseEntity<Any> = error(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "로그인이 필요합니다")

    private fun error(status: HttpStatus, code: String, message: String): ResponseEntity<Any> =
        ResponseEntity.status(status).body(ErrorResponse(code = code, message = message))

    companion object {
        private val NICKNAME = Regex("^[가-힣A-Za-z0-9_]{2,12}$")
        /** 서버가 정하는 닉네임 모양, 탈퇴 표시는 직접 쓸 수 없다 */
        private val RESERVED = listOf(Regex("^게스트"), Regex("^요원[0-9]+$"), Regex("^탈퇴"), Regex("^운영자"), Regex("(?i)^admin"))

        /** NFC로 맞추고 앞뒤 공백을 뗀 뒤, 모양(글자·길이)을 먼저 보고 예약어를 본다 */
        fun checkNickname(raw: String): NicknameCheck {
            val nickname = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)
            if (!NICKNAME.matches(nickname)) return NicknameCheck.BadFormat
            if (RESERVED.any { it.containsMatchIn(nickname) }) return NicknameCheck.Reserved
            return NicknameCheck.Ok(nickname)
        }

        /** 쓸 수 있으면 맞춘 닉네임, 아니면 null */
        fun normalizeNickname(raw: String): String? = (checkNickname(raw) as? NicknameCheck.Ok)?.nickname
    }
}

/** 닉네임 검사 결과. 예약어는 모양이 맞아도 서버가 정하는 이름(게스트·요원 번호)·탈퇴 표시·운영 이름이라 따로 알린다 */
sealed interface NicknameCheck {
    data class Ok(val nickname: String) : NicknameCheck
    data object BadFormat : NicknameCheck
    data object Reserved : NicknameCheck
}
