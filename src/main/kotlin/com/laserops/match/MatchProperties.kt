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
    /** 발사 시각(서버 시계로 바꾼 값)이 서버 지금보다 앞서도 되는 정도 (시계 맞춤 오차) */
    val clockSkew: Duration = Duration.ofMillis(300),
    /**
     * 발사 시각이 서버 지금보다 얼마나 과거여도 받을지. 판정을 되돌리는 150ms + 네트워크 지연.
     * 이보다 오래된 발사는 받지 않는다 (쏘지 않고 모아 둔 발사를 한꺼번에 보내는 것 방지)
     */
    val maxShotDelay: Duration = Duration.ofMillis(500),
    /** 서버가 받은 시각 기준으로 한꺼번에 몰려 와도 받아 주는 발사 수 (연사 속도로 다시 찬다) */
    val fireBurst: Int = 3,
    /** 연결이 끊겨도 이 시간 안에 다시 붙으면 이어서 한다. 넘으면 그 판은 진다 (스펙 10초) */
    val reconnectGrace: Duration = Duration.ofSeconds(10),
    /** 비긴 판이 계속 나와도 끝나도록 판 수 상한 = bestOf × 이 값 */
    val maxRoundsFactor: Int = 2,
)
