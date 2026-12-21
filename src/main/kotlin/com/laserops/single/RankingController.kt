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
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** 계약: docs/contracts/ranking.md. 범위를 벗어난 값은 기록 검사 전에 400 */
data class RankingRunRequest(
    @field:NotNull val runId: UUID?,
    @field:NotNull @field:Min(0) val configVersion: Int?,
    @field:NotBlank @field:Pattern(regexp = "^[A-Z0-9_]{1,32}$") val weaponCode: String?,
    @field:NotNull @field:Min(0) @field:Max(MAX_WAVES.toLong()) val bestWave: Int?,
    @field:NotNull @field:Min(0) val score: Int?,
    @field:NotNull @field:Min(1) @field:Max(MAX_PLAY_MS) val playMs: Long?,
    @field:NotNull @field:Min(0) @field:Max(1_000_000) val shots: Int?,
    @field:NotNull @field:Min(0) @field:Max(1_000_000) val kills: Int?,
    @field:NotNull @field:Size(max = MAX_WAVES) val waveDurationsMs: List<@NotNull @Min(0) @Max(MAX_PLAY_MS) Long>?,
) {
    @get:AssertTrue(message = "waveDurationsMs 길이는 bestWave와 같아야 합니다")
    val isWaveCountMatching: Boolean
        get() = waveDurationsMs == null || bestWave == null || waveDurationsMs.size == bestWave

    fun toSubmission() = RankingRunSubmission(
        configVersion = configVersion!!,
        weaponCode = weaponCode!!,
        bestWave = bestWave!!,
        score = score!!,
        playMs = playMs!!,
        shots = shots!!,
        kills = kills!!,
        waveDurationsMs = waveDurationsMs!!,
    )

    companion object {
        const val MAX_WAVES = 10_000
        /** 한 판에 6시간을 넘기는 기록은 받지 않는다 */
        const val MAX_PLAY_MS = 6L * 60 * 60 * 1000
    }
}

/**
 * VALID/SUSPECT는 돌려주지 않는다. 알려주면 runId만 바꿔가며 검사 기준선을 찾아낼 수 있다.
 * 앱은 어느 쪽이든 결과 화면을 똑같이 보여준다.
 */
data class RankingRunResponse(val runId: UUID, val bestWave: Int, val score: Int)

@RestController
class RankingController(
    private val rankingService: RankingService,
    private val boardService: RankingBoardService,
    private val users: UserQueryService,
) {

    @PostMapping("/ranking/runs")
    fun submit(@AuthenticationPrincipal jwt: Jwt, @Valid @RequestBody request: RankingRunRequest): ResponseEntity<Any> {
        val userId = activeUserId(jwt) ?: return unauthorized()

        val result = rankingService.submit(userId, request.runId!!, request.toSubmission())
        val body = result.run.let { RankingRunResponse(it.clientRunId, it.bestWave, it.score) }
        return ResponseEntity.status(if (result.created) HttpStatus.CREATED else HttpStatus.OK).body(body)
    }

    /** 전체 또는 주간 상위 50명 */
    @GetMapping("/ranking")
    fun top(@AuthenticationPrincipal jwt: Jwt, @RequestParam(required = false) period: String?): ResponseEntity<Any> {
        val userId = activeUserId(jwt) ?: return unauthorized()
        val parsed = RankingPeriod.parse(period) ?: return badPeriod()
        return ResponseEntity.ok(boardService.top(parsed, userId))
    }

    /** 내 순위. 기록이 없으면 rank가 null */
    @GetMapping("/ranking/me")
    fun mine(@AuthenticationPrincipal jwt: Jwt, @RequestParam(required = false) period: String?): ResponseEntity<Any> {
        val userId = activeUserId(jwt) ?: return unauthorized()
        val parsed = RankingPeriod.parse(period) ?: return badPeriod()
        return ResponseEntity.ok(boardService.mine(parsed, userId))
    }

    private fun activeUserId(jwt: Jwt): UUID? =
        runCatching { UUID.fromString(jwt.subject) }.getOrNull()?.takeIf { users.findActiveUser(it) != null }

    private fun unauthorized(): ResponseEntity<Any> =
        ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ErrorResponse(code = "UNAUTHORIZED", message = "로그인이 필요합니다"))

    private fun badPeriod(): ResponseEntity<Any> =
        ResponseEntity.badRequest().body(ErrorResponse(code = "BAD_REQUEST", message = "period는 all 또는 weekly입니다"))
}
