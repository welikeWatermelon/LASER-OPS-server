package com.laserops.match

import com.laserops.common.RealtimeError
import com.laserops.common.StompUser
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Controller
import java.security.Principal
import java.util.UUID

data class MeasurementMessage(val angleDeg: Double? = null, val distanceM: Double? = null, val personDetected: Boolean? = null)

/** 앱이 보내는 발사 (game-events.md ShotInput) */
data class FireMessage(
    val shotId: UUID? = null,
    val firedAt: Long? = null,
    val weaponCode: String? = null,
    val measurement: MeasurementMessage? = null,
)

/** 경기 중 앱이 보내는 메시지 (`/app/matches/{matchId}/...`) */
@Controller
class MatchMessageController(
    private val matchService: MatchService,
    private val messaging: SimpMessagingTemplate,
) {

    /** 발사. 결과(HIT, SHOT_REJECTED, ROUND_END …)는 `/user/queue/match`로 간다 */
    @MessageMapping("/matches/{matchId}/fire")
    fun fire(@DestinationVariable matchId: String, message: FireMessage, principal: Principal) {
        val user = principal as? StompUser ?: return
        val id = runCatching { UUID.fromString(matchId) }.getOrNull()
        val m = message.measurement
        val shot = if (message.shotId != null && message.firedAt != null && message.weaponCode != null &&
            m?.angleDeg != null && m.distanceM != null && m.personDetected != null
        ) {
            Shot(message.shotId, message.firedAt, message.weaponCode, m.angleDeg, m.distanceM, m.personDetected)
        } else {
            null
        }
        val error = when {
            shot == null -> RealtimeError(code = "BAD_REQUEST", message = "발사 메시지 모양이 틀렸습니다")
            id == null || !matchService.fire(id, user.userId, shot) -> RealtimeError(code = "MATCH_NOT_FOUND", message = "진행 중인 경기가 아닙니다")
            else -> null
        }
        error?.let { messaging.convertAndSendToUser(user.name, "/queue/errors", it) }
    }
}
