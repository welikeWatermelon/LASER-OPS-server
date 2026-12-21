package com.laserops.config

import org.springframework.stereotype.Service
import java.time.Clock

/** 다른 모듈(single, match)은 이 인터페이스로만 설정을 읽는다 */
interface GameConfigService {
    /** 지금 배포 중인 설정. 하나도 없으면 null */
    fun currentConfig(): GameConfig?

    /** 이미 배포된 특정 버전 (기록 검증용). 배포 전이거나 값 규칙을 어긴 버전이면 null */
    fun publishedVersion(version: Int): GameConfig?
}

@Service
class DefaultGameConfigService(
    private val repository: GameConfigRepository,
    private val clock: Clock,
) : GameConfigService {

    override fun currentConfig(): GameConfig? = repository.findLatestPublished(clock.instant())

    override fun publishedVersion(version: Int): GameConfig? = repository.findPublishedVersion(version, clock.instant())
}
