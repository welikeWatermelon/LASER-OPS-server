package com.laserops.match

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * 1:1 경기 진행 값. 무기 스탯은 game_configs에서 오고, 여기는 판정·진행에 쓰는 값이다.
 * 플레이어 HP는 아직 game_configs에 자리가 없어서 여기 둔다 (설정 모양을 정할 때 옮긴다).
 */
@ConfigurationProperties("laserops.match")
data class MatchProperties(
    /** 판 시작 전 카운트다운 */
    val countdown: Duration = Duration.ofSeconds(3),
    /** 판이 끝나고 다음 판까지 쉬는 시간 */
    val roundBreak: Duration = Duration.ofSeconds(3),
    val playerHp: Int = 100,
    /** 명중으로 보는 최대 각도(도). game-events.md의 임시 8도 */
    val hitAngleDeg: Double = 8.0,
    /** 명중으로 보는 최대 거리(m). UWB가 재는 범위 */
    val maxDistanceM: Double = 30.0,
    /** 앱 시계와 서버 시계 차이를 얼마나 봐줄지 */
    val clockSkew: Duration = Duration.ofSeconds(1),
    /** 비긴 판이 계속 나와도 끝나도록 판 수 상한 = bestOf × 이 값 */
    val maxRoundsFactor: Int = 2,
)
