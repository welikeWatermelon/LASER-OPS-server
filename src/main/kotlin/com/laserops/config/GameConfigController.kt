package com.laserops.config

import com.laserops.common.ErrorResponse
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 앱이 켜질 때 부르는 설정 조회 (CFG-01).
 * ETag가 버전이라, 앱이 If-None-Match로 저장본 버전을 보내면 Spring이 알아서 304를 돌려준다.
 */
@RestController
class GameConfigController(private val gameConfigService: GameConfigService) {

    @GetMapping("/config/game")
    fun gameConfig(): ResponseEntity<Any> {
        val config = gameConfigService.currentConfig()
            ?: return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ErrorResponse(code = "CONFIG_UNAVAILABLE", message = "배포된 게임 설정이 없습니다"))

        return ResponseEntity.ok()
            .eTag(config.version.toString())
            .cacheControl(CacheControl.noCache())
            .body(config)
    }
}
