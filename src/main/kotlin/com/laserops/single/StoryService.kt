package com.laserops.single

import com.laserops.config.GameConfigService
import com.laserops.config.StageDef
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

enum class StageStatus { LOCKED, OPEN, CLEARED }

data class StageView(
    val code: String,
    val order: Int,
    val name: String,
    val waveCount: Int,
    val enemyCount: Int,
    val status: StageStatus,
    /** 받은 별 (0~3) */
    val stars: Int,
    val bestTimeMs: Long?,
)

data class ChapterView(val chapter: Int, val stages: List<StageView>)

/** 화면 3(진행률)·4(스테이지 선택) */
data class StoryBoard(
    val configVersion: Int,
    val cleared: Int,
    val total: Int,
    /** 지금 할 차례인 스테이지 (모두 깼으면 null) */
    val current: String?,
    val chapters: List<ChapterView>,
)

sealed interface StorySubmitOutcome {
    data class Saved(val result: StoredStoryResult, val bestStars: Int, val created: Boolean) : StorySubmitOutcome
    /** 아직 열리지 않은 스테이지 (앞 스테이지를 먼저 깨야 함) */
    data object Locked : StorySubmitOutcome
}

@Service
class StoryService(
    private val repository: StoryRepository,
    private val gameConfigs: GameConfigService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 지금 설정의 스테이지와 내 진행도. 설정이 없으면 null */
    fun board(userId: UUID): StoryBoard? {
        val config = gameConfigs.currentConfig() ?: return null
        val stages = config.storyStages()
        val progress = repository.progress(userId)
        val statuses = statuses(stages, progress)
        val views = stages.map { stage ->
            val mine = progress[stage.code]
            StageView(
                code = stage.code,
                order = stage.order,
                name = stage.name,
                waveCount = stage.waves.size,
                enemyCount = stage.enemyCount,
                status = statuses.getValue(stage.code),
                stars = mine?.stars ?: 0,
                bestTimeMs = mine?.bestTimeMs,
            )
        }
        return StoryBoard(
            configVersion = config.version,
            cleared = views.count { it.status == StageStatus.CLEARED },
            total = views.size,
            current = views.firstOrNull { it.status == StageStatus.OPEN }?.code,
            chapters = views.groupBy { v -> stages.first { it.code == v.code }.chapter }
                .toSortedMap()
                .map { (chapter, list) -> ChapterView(chapter, list) },
        )
    }

    /**
     * 결과를 검사해서 저장하고, VALID 클리어면 진행도를 올린다. 같은 resultId를 다시 내면 처음 답을 돌려준다.
     * 잠긴 스테이지인지는 **지금 설정**의 순서로 본다 (앱이 옛 설정으로 했어도 열림 규칙은 지금 기준).
     */
    @Transactional
    fun submit(userId: UUID, clientResultId: UUID, result: StoryResultSubmission): StorySubmitOutcome {
        repository.find(userId, clientResultId)?.let { return saved(userId, it, created = false) }
        // 같은 사람의 결과가 동시에 와도 하나씩 처리한다 (같은 스테이지가 두 번 "새로 열림"으로 나가지 않게)
        repository.lockUser(userId)
        repository.find(userId, clientResultId)?.let { return saved(userId, it, created = false) }

        val currentStages = gameConfigs.currentConfig()?.storyStages().orEmpty()
        val progress = repository.progress(userId)
        val before = statuses(currentStages, progress)
        if (before[result.stageCode] == StageStatus.LOCKED) return StorySubmitOutcome.Locked

        val played = gameConfigs.publishedVersion(result.configVersion)
        val stage = played?.storyStages()?.find { it.code == result.stageCode }
        val reasons = StoryResultValidator.suspectReasons(result, played, stage)
        val valid = reasons.isEmpty()
        val stars = if (valid && stage != null) StoryResultValidator.stars(result, stage) else 0
        val clears = valid && result.cleared

        // 이 결과로 새로 열리는 스테이지
        val unlocked = if (clears) {
            val after = statuses(currentStages, progress + (result.stageCode to StageProgress(result.stageCode, stars, result.playMs)))
            currentStages.map { it.code }.filter { before[it] == StageStatus.LOCKED && after[it] == StageStatus.OPEN }
        } else {
            emptyList()
        }

        val status = if (valid) RankingRunStatus.VALID else RankingRunStatus.SUSPECT
        val now = clock.instant()
        val inserted = repository.insertIfAbsent(userId, clientResultId, result, stars, status, reasons, unlocked, now)
        if (inserted) {
            if (clears) repository.recordClear(userId, result.stageCode, stars, result.playMs, now)
            if (!valid) log.info("의심 스토리 결과: user={}, result={}, reasons={}", userId, clientResultId, reasons)
        }
        val stored = repository.find(userId, clientResultId) ?: error("방금 저장한 결과를 찾지 못했습니다: $clientResultId")
        return saved(userId, stored, created = inserted)
    }

    private fun saved(userId: UUID, stored: StoredStoryResult, created: Boolean) =
        StorySubmitOutcome.Saved(stored, repository.progress(userId)[stored.stageCode]?.stars ?: 0, created)

    /** 첫 스테이지는 열려 있고, 앞 스테이지를 깨면 다음이 열린다 */
    private fun statuses(stages: List<StageDef>, progress: Map<String, StageProgress>): Map<String, StageStatus> {
        var previousCleared = true
        return stages.associate { stage ->
            val status = when {
                stage.code in progress -> StageStatus.CLEARED
                previousCleared -> StageStatus.OPEN
                else -> StageStatus.LOCKED
            }
            previousCleared = status == StageStatus.CLEARED
            stage.code to status
        }
    }
}
