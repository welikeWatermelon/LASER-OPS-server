package com.laserops.share

import com.laserops.match.MatchShareLinks
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import java.security.SecureRandom
import java.time.Clock
import java.time.ZoneOffset
import java.util.UUID

@ConfigurationProperties("laserops.share")
data class ShareProperties(
    /** 공유 링크 앞부분. 도메인이 생기면 https://도메인/s/ 로 바꾼다 */
    val baseUrl: String = "http://localhost:8080/s/",
    /** 공유 페이지의 "앱 열기" 링크 */
    val appUrl: String = "laserops://",
)

@Configuration
@EnableConfigurationProperties(ShareProperties::class)
class ShareConfig

@Service
class ShareService(
    private val jdbc: JdbcClient,
    private val properties: ShareProperties,
    private val clock: Clock,
) : MatchShareLinks {
    private val random = SecureRandom()

    override fun linkFor(matchId: UUID): String {
        findCode(matchId)?.let { return url(it) }
        repeat(5) {
            val code = newCode()
            val inserted = jdbc.sql(
                "insert into share_cards (id, match_id, created_at) values (:id, :match, :now) on conflict do nothing",
            )
                .param("id", code)
                .param("match", matchId)
                .param("now", clock.instant().atOffset(ZoneOffset.UTC))
                .update()
            if (inserted == 1) return url(code)
            // 같은 경기 카드를 동시에 만들었거나 코드가 겹쳤다
            findCode(matchId)?.let { return url(it) }
        }
        error("공유 코드를 만들지 못했습니다: $matchId")
    }

    /**
     * 공개 페이지가 열릴 때. 경기 id, 없으면 null.
     * [countView]가 false면 조회 수를 올리지 않는다 (링크 미리보기 봇, HEAD 요청)
     */
    fun open(code: String, countView: Boolean): UUID? {
        if (!CODE_PATTERN.matches(code)) return null
        if (!countView) {
            return jdbc.sql("select match_id from share_cards where id = :id")
                .param("id", code)
                .query(UUID::class.java)
                .optional()
                .orElse(null)
        }
        return jdbc.sql("update share_cards set view_count = view_count + 1 where id = :id returning match_id")
            .param("id", code)
            .query(UUID::class.java)
            .optional()
            .orElse(null)
    }

    private fun findCode(matchId: UUID): String? =
        jdbc.sql("select id from share_cards where match_id = :match")
            .param("match", matchId)
            .query(String::class.java)
            .optional()
            .orElse(null)

    private fun url(code: String) = properties.baseUrl + code

    private fun newCode() = (1..CODE_LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")

    companion object {
        private const val ALPHABET = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private const val CODE_LENGTH = 8
        val CODE_PATTERN = Regex("^[A-Za-z0-9]{8}$")
    }
}
