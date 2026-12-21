package com.laserops.match

import com.laserops.auth.UserQueryService
import com.laserops.common.ErrorResponse
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class MatchSideView(val nickname: String, val weaponCode: String, val roundsWon: Int, val shots: Int, val hits: Int)

/** 경기 결과 다시 보기 (받는 사람 기준). 계약: docs/contracts/realtime.md "결과 다시 보기" */
data class MatchResultView(
    val matchId: UUID,
    val winner: Side,
    val reason: EndReason,
    val bestOf: Int,
    val wager: String,
    val endedAt: Instant,
    val me: MatchSideView,
    val opponent: MatchSideView,
    val headToHead: HeadToHeadView,
    /** 링크를 못 만들었으면 null */
    val shareUrl: String?,
)

@RestController
class MatchController(
    private val matches: MatchQueryService,
    private val users: UserQueryService,
    private val shareLinks: MatchShareLinks,
) {

    /** 경기에 나온 사람만 볼 수 있다. 아니면 없는 것처럼 404 */
    @GetMapping("/matches/{matchId}")
    fun result(@AuthenticationPrincipal jwt: Jwt, @PathVariable matchId: String): ResponseEntity<Any> {
        val userId = runCatching { UUID.fromString(jwt.subject) }.getOrNull()?.takeIf { users.findActiveUser(it) != null }
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ErrorResponse("UNAUTHORIZED", "로그인이 필요합니다"))
        val id = runCatching { UUID.fromString(matchId) }.getOrNull() ?: return notFound()
        val summary = matches.findSummary(id) ?: return notFound()
        val me = summary.players.firstOrNull { it.userId == userId } ?: return notFound()
        val opponent = summary.players.first { it.userId != userId }
        val nicknames = users.findActiveNicknames(summary.players.map { it.userId })
        val side = { p: MatchPlayerSummary -> MatchSideView(nicknames[p.userId] ?: "탈퇴한 사용자", p.weaponCode, p.roundsWon, p.shots, p.hits) }
        val record = matches.headToHead(userId, opponent.userId)
        return ResponseEntity.ok(
            MatchResultView(
                matchId = id,
                winner = when (summary.winnerId) {
                    null -> Side.DRAW
                    userId -> Side.ME
                    else -> Side.OPPONENT
                },
                reason = summary.endReason,
                bestOf = summary.bestOf,
                wager = summary.wager,
                endedAt = summary.endedAt,
                me = side(me),
                opponent = side(opponent),
                headToHead = HeadToHeadView(record.wins, record.losses, record.draws),
                // 링크를 못 만들어도 결과는 보여준다
                shareUrl = runCatching { shareLinks.linkFor(id) }.getOrNull(),
            ),
        )
    }

    private fun notFound(): ResponseEntity<Any> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("MATCH_NOT_FOUND", "경기를 찾지 못했습니다"))
}
