package com.laserops.share

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SharePageControllerTest {

    @Test
    fun `따옴표가 든 닉네임도 og 속성 밖으로 나가지 못한다`() {
        val escaped = SharePageController.esc("\"><script>x</script>'")
        assertThat(escaped).doesNotContain("\"", "<", ">", "'")
        assertThat(escaped).isEqualTo("&quot;&gt;&lt;script&gt;x&lt;/script&gt;&#39;")
    }

    @Test
    fun `링크 미리보기 봇은 조회 수에서 뺀다`() {
        listOf(
            "facebookexternalhit/1.1",
            "Mozilla/5.0 (compatible; kakaotalk-scrap/1.0)",
            "Slackbot-LinkExpanding 1.0",
            "Twitterbot/1.0",
            "Mozilla/5.0 (compatible; Discordbot/2.0)",
            null,
            "",
        ).forEach { assertThat(SharePageController.isPreviewBot(it)).describedAs(it).isTrue() }
        listOf(
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 KAKAOTALK 10.8.0",
            "Mozilla/5.0 (Linux; Android 15) Chrome/140.0 Mobile Safari/537.36",
        ).forEach { assertThat(SharePageController.isPreviewBot(it)).describedAs(it).isFalse() }
    }
}
