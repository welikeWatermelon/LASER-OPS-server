package com.laserops.single

import com.laserops.auth.UserQueryService
import com.laserops.common.ErrorResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** 계약: docs/contracts/story.md. 범위를 벗어난 값은 검사 전에 400 */
data class StoryResultRequest(
    @field:NotNull val resultId: UUID?,
    @field:NotNull @field:Min(1) val configVersion: Int?,
    @field:NotBlank @field:Pattern(regexp = "^[0-9A-Za-z_-]{1,32}$") val stageCode: String?,
    @field:NotBlank @field:Pattern(regexp = "^[A-Z0-9_]{1,32}$") val weaponCode: String?,
    @field:NotNull val cleared: Boolean?,
    @field:NotNull @field:Min(1) @field:Max(MAX_PLAY_MS) val playMs: Long?,
    @field:NotNull @field:Min(0) @field:Max(1_000_000) val shots: Int?,
    @field:NotNull @field:Min(0) @field:Max(1_000_000) val hits: Int?,
    @field:NotNull @field:Min(0) @field:Max(100_000) val kills: Int?,
    @field:NotNull @field:Min(0) @field:Max(100_000) val hpLeft: Int?,
    @field:NotNull @field:Min(1) @field:Max(100_000) val maxHp: Int?,
    @field:NotNull @field:Size(max = MAX_WAVES) val waveDurationsMs: List<@NotNull @Min(0) @Max(MAX_PLAY_MS) Long>?,
) {
    @get:AssertTrue(message = "hpLeft는 maxHp 이하")
    val isHpInRange: Boolean
        get() = hpLeft == null || maxHp == null || hpLeft <= maxHp

    fun toSubmission() = StoryResultSubmission(
        configVersion = configVersion!!,
        stageCode = stageCode!!,
        weaponCode = weaponCode!!,
        cleared = cleared!!,
        playMs = playMs!!,
        shots = shots!!,
        hits = hits!!,
        kills = kills!!,
        hpLeft = hpLeft!!,
        maxHp = maxHp!!,
        waveDurationsMs = waveDurationsMs!!,
    )

    companion object {
        const val MAX_WAVES = com.laserops.config.StoryStages.MAX_WAVES
        /** 스테이지 하나에 2시간을 넘기는 결과는 받지 않는다 */
        const val MAX_PLAY_MS = 2L * 60 * 60 * 1000
    }
}

data class StoryResultResponse(
    val resultId: UUID,
    val stageCode: String,
    val cleared: Boolean,
    /** 서버 검사를 통과했는지. false면 별 0, 진행도 반영 없음 (사유는 알려주지 않는다) */
    val accepted: Boolean,
    /** 이번 결과로 받은 별. 서버가 계산한다 (앱이 보낸 값이 아님) */
    val stars: Int,
    /** 이 스테이지에서 지금까지 받은 가장 많은 별 */
    val bestStars: Int,
    /** 이번 결과로 새로 열린 스테이지 */
    val unlocked: List<String>,
)

@RestController
class StoryController(
    private val storyService: StoryService,
    private val users: UserQueryService,
) {

    @GetMapping("/story/stages")
    fun stages(@AuthenticationPrincipal jwt: Jwt): ResponseEntity<Any> {
        val userId = activeUserId(jwt) ?: return unauthorized()
        val board = storyService.board(userId)
            ?: return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("CONFIG_UNAVAILABLE", "게임 설정이 없습니다"))
        return ResponseEntity.ok(board)
    }

    @PostMapping("/story/results")
    fun submit(@AuthenticationPrincipal jwt: Jwt, @Valid @RequestBody request: StoryResultRequest): ResponseEntity<Any> {
        val userId = activeUserId(jwt) ?: return unauthorized()
        return when (val outcome = storyService.submit(userId, request.resultId!!, request.toSubmission())) {
            StorySubmitOutcome.Locked ->
                ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("STAGE_LOCKED", "앞 스테이지를 먼저 깨야 합니다"))
            is StorySubmitOutcome.Saved -> {
                val r = outcome.result
                ResponseEntity.status(if (outcome.created) HttpStatus.CREATED else HttpStatus.OK)
                    .body(StoryResultResponse(r.clientResultId, r.stageCode, r.cleared, r.accepted, r.stars, outcome.bestStars, r.unlocked))
            }
        }
    }

    private fun activeUserId(jwt: Jwt): UUID? =
        runCatching { UUID.fromString(jwt.subject) }.getOrNull()?.takeIf { users.findActiveUser(it) != null }

    private fun unauthorized(): ResponseEntity<Any> =
        ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ErrorResponse(code = "UNAUTHORIZED", message = "로그인이 필요합니다"))
}
