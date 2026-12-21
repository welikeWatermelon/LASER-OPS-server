package com.laserops.common

import com.laserops.support.MutableClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class StompSendRateGuardTest {
    @Test
    fun `한 번에 40개까지, 그 뒤로는 초당 20개`() {
        val clock = MutableClock(Instant.parse("2027-01-01T00:00:00Z"))
        val guard = StompSendRateGuard(clock)
        assertThat((1..50).count { guard.take("u") }).isEqualTo(40)
        clock.advance(Duration.ofMillis(500))
        assertThat((1..50).count { guard.take("u") }).isEqualTo(10)
        // 다른 사람은 따로 센다
        assertThat(guard.take("other")).isTrue()
    }
}
