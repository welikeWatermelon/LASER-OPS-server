package com.laserops.single

import com.laserops.config.GameConfigService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

data class SubmitResult(val run: StoredRankingRun, val created: Boolean)

@Service
class RankingService(
    private val runs: RankingRunRepository,
    private val gameConfigs: GameConfigService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 기록을 검사해서 저장한다. 같은 runId를 다시 내면 저장하지 않고 처음 결과를 돌려준다.
     * SUSPECT도 저장은 한다 (나중에 규칙을 바꿔 다시 볼 수 있게, 반복 부정 확인용).
     */
    @Transactional
    fun submit(userId: UUID, clientRunId: UUID, run: RankingRunSubmission): SubmitResult {
        runs.find(userId, clientRunId)?.let { return SubmitResult(it, created = false) }

        val reasons = RankingRunValidator.suspectReasons(run, configFor(run.configVersion))
        val status = if (reasons.isEmpty()) RankingRunStatus.VALID else RankingRunStatus.SUSPECT
        val inserted = runs.insertIfAbsent(userId, clientRunId, run, status, reasons, clock.instant())
        if (status == RankingRunStatus.SUSPECT) {
            log.info("의심 기록: user={}, run={}, reasons={}", userId, clientRunId, reasons)
        }

        // 동시에 같은 runId가 두 번 온 경우: 먼저 들어간 쪽 결과를 돌려준다
        val stored = runs.find(userId, clientRunId) ?: error("방금 저장한 기록을 찾지 못했습니다: $clientRunId")
        return SubmitResult(stored, created = inserted)
    }

    /** 버전 0은 앱 내장 기본값으로 한 플레이. 서버 첫 설정(v1)과 같은 값이라 v1로 검사한다 */
    private fun configFor(version: Int) = gameConfigs.publishedVersion(if (version == 0) 1 else version)
}
