package com.laserops.room

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("laserops.room")
data class RoomProperties(
    /** 대기 중인 방이 사라지기까지. 누가 들어올 때마다 다시 늘어난다 */
    val waitingTtl: Duration = Duration.ofMinutes(30),
    /** 경기가 끝난 방은 결과를 보여줄 동안만 남긴다 */
    val finishedTtl: Duration = Duration.ofMinutes(5),
    /** QR·카톡 공유 링크. {code}가 방 코드로 바뀐다. 도메인이 생기면 유니버설 링크로 바꾼다 */
    val joinUrlTemplate: String = "laserops://join/{code}",
) {
    fun joinUrl(code: String) = joinUrlTemplate.replace("{code}", code)
}
