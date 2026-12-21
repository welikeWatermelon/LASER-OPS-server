package com.laserops.share

import com.laserops.auth.UserQueryService
import com.laserops.match.MatchQueryService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.Duration

/**
 * 결과 공유 페이지 (DUEL-06). 로그인 없이 열린다. 카톡·인스타에 붙였을 때 미리보기(og 태그)가 나오게 한다.
 * 결과 카드 이미지는 앱이 만들어 공유하고, 이 페이지는 링크를 연 사람에게 결과와 "앱 열기"를 보여준다.
 */
@RestController
class SharePageController(
    private val shares: ShareService,
    private val matches: MatchQueryService,
    private val users: UserQueryService,
    private val properties: ShareProperties,
) {

    @GetMapping("/s/{code}", produces = [MediaType.TEXT_HTML_VALUE])
    fun page(@PathVariable code: String, request: HttpServletRequest): ResponseEntity<String> {
        val countView = request.method == "GET" && !isPreviewBot(request.getHeader("User-Agent"))
        val matchId = shares.open(code, countView) ?: return notFound()
        val summary = matches.findSummary(matchId) ?: return notFound()
        val nicknames = users.findActiveNicknames(summary.players.map { it.userId })
        val name = { id: java.util.UUID -> nicknames[id] ?: "탈퇴한 사용자" }
        val (a, b) = summary.players.sortedBy { it.seat }.let { it[0] to it[1] }
        val winner = summary.winnerId?.let(name)
        val headline = "${name(a.userId)} ${a.roundsWon} : ${b.roundsWon} ${name(b.userId)}"
        val verdict = when {
            winner == null -> "무승부"
            summary.wager.isNotBlank() -> "$winner 승리! ${summary.wager}은(는) 상대 몫"
            else -> "$winner 승리!"
        }
        val html = """
            <!doctype html>
            <html lang="ko"><head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>${esc("LASER OPS 1:1 결과 · $headline")}</title>
            <meta property="og:title" content="${esc("LASER OPS 1:1 · $headline")}">
            <meta property="og:description" content="${esc(verdict)}">
            <meta property="og:type" content="website">
            <style>
              body{margin:0;background:#05070a;color:#f0f6fc;font-family:-apple-system,system-ui,sans-serif;display:flex;min-height:100vh;align-items:center;justify-content:center}
              main{max-width:420px;padding:32px;text-align:center}
              h1{color:#ff3b3b;letter-spacing:4px;font-size:22px;margin:0 0 24px}
              .score{font-size:28px;font-weight:800;margin:8px 0}
              .verdict{font-size:18px;margin:16px 0 32px;color:#c9d1d9}
              a.button{display:inline-block;background:#ff3b3b;color:#fff;text-decoration:none;padding:14px 28px;border-radius:8px;font-weight:700}
              p.small{color:#8b949e;font-size:13px;margin-top:24px}
            </style>
            </head><body><main>
            <h1>LASER OPS</h1>
            <div class="score">${esc(headline)}</div>
            <div class="verdict">${esc(verdict)}</div>
            <a class="button" href="${esc(properties.appUrl)}">앱에서 열기</a>
            <p class="small">폰 카메라로 하는 AR 레이저 태그. 친구랑 내기 한 판!</p>
            </main></body></html>
        """.trimIndent()
        return ResponseEntity.ok()
            // CDN이 캐시하면 조회 수가 안 올라가므로 브라우저만 잠깐 캐시한다
            .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate())
            .headers(::secureHeaders)
            .contentType(MediaType("text", "html", Charsets.UTF_8))
            .body(html)
    }

    private fun notFound() = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .headers(::secureHeaders)
        .contentType(MediaType("text", "html", Charsets.UTF_8))
        .body("<!doctype html><html lang=\"ko\"><meta charset=\"utf-8\"><title>LASER OPS</title><body>결과를 찾지 못했어요.</body></html>")

    private fun secureHeaders(headers: org.springframework.http.HttpHeaders) {
        // 스크립트·외부 자원 없이 인라인 스타일만 쓴다
        headers.set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
        headers.set("X-Content-Type-Options", "nosniff")
        headers.set("Referrer-Policy", "no-referrer")
    }

    companion object {
        /** 카톡·슬랙·아이메시지 등 링크 미리보기용 요청 (조회 수에서 뺀다) */
        private val PREVIEW_BOT = Regex(
            "bot|crawler|spider|facebookexternalhit|kakaotalk-scrap|slack|twitterbot|discord|whatsapp|telegram|linkedin|embedly|preview",
            RegexOption.IGNORE_CASE,
        )

        fun isPreviewBot(userAgent: String?) = userAgent.isNullOrBlank() || PREVIEW_BOT.containsMatchIn(userAgent)

        fun esc(text: String) = text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
    }
}
