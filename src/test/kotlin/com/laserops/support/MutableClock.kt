package com.laserops.support

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** 테스트에서 시간을 앞으로 돌릴 수 있는 Clock (토큰 만료 확인용) */
class MutableClock(now: Instant) : Clock() {
    @Volatile
    private var now: Instant = now

    fun advance(duration: Duration) {
        now = now.plus(duration)
    }

    override fun instant(): Instant = now
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
}
