package com.laserops.match

import com.laserops.common.RealtimeError
import com.laserops.common.StompUser
import com.laserops.common.SubscriptionRule
import org.springframework.beans.factory.ObjectProvider
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.annotation.SubscribeMapping
import org.springframework.stereotype.Component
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

/** `/app/matches/{id}/state`는 진행 중인 경기면 그 경기에 나온 사람만 구독할 수 있다 */
@Component
class MatchSubscriptionRule(
    // MatchService는 메시징 템플릿을 쓰고, 이 규칙은 메시징 설정보다 먼저 만들어지므로 쓸 때 꺼낸다
    private val matchService: ObjectProvider<MatchService>,
) : SubscriptionRule {
    override fun allows(destination: String, userId: UUID): Boolean? {
        val id = MATCH_SNAPSHOT.matchEntire(destination)?.groupValues?.get(1) ?: return null
        // 진행 중인 경기가 아니면(이미 끝남) 구독은 받고, 답으로 MATCH_NOT_FOUND를 준다 (계약). 진행 중이면 나온 사람만
        return runCatching { UUID.fromString(id) }.getOrNull()?.let { matchService.getObject().mayWatch(it, userId) } ?: false
    }

    companion object {
        val MATCH_SNAPSHOT = Regex("^/app/matches/([0-9a-fA-F-]{36})/state$")
    }
}

/** 경기 중 앱이 보내는 메시지 (`/app/matches/{matchId}/...`) */
@Controller
class MatchMessageController(
    private val matchService: MatchService,
    private val messaging: SimpMessagingTemplate,
) {

    /**
     * 지금 경기 상태 한 번. 다시 연결한 앱은 `/user/queue/match`를 구독한 뒤 이걸 구독해 화면을 맞춘다.
     * 그 사이 끝난 경기면 `MATCH_STATE`의 `phase: FINISHED` 대신 아무것도 없으므로 오류를 준다
     */
    @SubscribeMapping("/matches/{matchId}/state")
    fun state(@DestinationVariable matchId: String, principal: Principal): Any {
        val user = principal as StompUser
        val id = runCatching { UUID.fromString(matchId) }.getOrNull()
        return id?.let { matchService.snapshot(it, user.userId) }
            ?: RealtimeError(code = "MATCH_NOT_FOUND", message = "진행 중인 경기가 아닙니다")
    }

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
