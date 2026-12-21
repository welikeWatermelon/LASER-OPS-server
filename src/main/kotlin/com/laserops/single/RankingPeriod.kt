package com.laserops.single

import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** 랭킹 기간. 주간은 한국 시간 월요일 00:00부터 다음 월요일 00:00 전까지 */
enum class RankingPeriod {
    ALL,
    WEEKLY,
    ;

    /** [from, to). ALL은 기간 제한 없음 */
    fun range(clock: Clock): Pair<Instant, Instant> = when (this) {
        ALL -> Instant.EPOCH to FAR_FUTURE
        WEEKLY -> {
            val weekStart = clock.instant().atZone(ZONE).toLocalDate()
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .atStartOfDay(ZONE)
            weekStart.toInstant() to weekStart.plusWeeks(1).toInstant()
        }
    }

    companion object {
        val ZONE: ZoneId = ZoneId.of("Asia/Seoul")
        private val FAR_FUTURE: Instant = Instant.parse("9999-01-01T00:00:00Z")

        /** "all" / "weekly" (대소문자 무시). 없거나 빈 값이면 ALL, 그 밖이면 null */
        fun parse(value: String?): RankingPeriod? = when (value?.trim()?.lowercase()) {
            null, "", "all" -> ALL
            "weekly" -> WEEKLY
            else -> null
        }
    }
}
