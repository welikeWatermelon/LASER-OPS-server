package com.laserops.single

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class RankingPeriodTest {

    private fun weekly(now: String) = RankingPeriod.WEEKLY.range(Clock.fixed(Instant.parse(now), ZoneOffset.UTC))

    @Test
    fun `월요일 0시 KST 직전은 지난주, 직후는 이번 주`() {
        // 2027-03-07(일) 23:59:59 KST
        assertThat(weekly("2027-03-07T14:59:59Z").first).isEqualTo(Instant.parse("2027-02-28T15:00:00Z"))
        // 2027-03-08(월) 00:00 KST
        assertThat(weekly("2027-03-07T15:00:00Z")).isEqualTo(
            Instant.parse("2027-03-07T15:00:00Z") to Instant.parse("2027-03-14T15:00:00Z"),
        )
    }

    @Test
    fun `UTC로는 일요일이어도 한국이 월요일이면 이번 주`() {
        // 2027-03-07T20:00Z = 03-08(월) 05:00 KST
        assertThat(weekly("2027-03-07T20:00:00Z").first).isEqualTo(Instant.parse("2027-03-07T15:00:00Z"))
    }

    @Test
    fun `기간 값 읽기`() {
        assertThat(RankingPeriod.parse(null)).isEqualTo(RankingPeriod.ALL)
        assertThat(RankingPeriod.parse("")).isEqualTo(RankingPeriod.ALL)
        assertThat(RankingPeriod.parse("Weekly")).isEqualTo(RankingPeriod.WEEKLY)
        assertThat(RankingPeriod.parse("monthly")).isNull()
    }
}
