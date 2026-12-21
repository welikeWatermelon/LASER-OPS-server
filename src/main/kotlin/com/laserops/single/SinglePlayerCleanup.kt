package com.laserops.single

import com.laserops.auth.UserDeletedEvent
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/** 탈퇴하면 싱글 기록(랭킹·스토리)을 지운다. 탈퇴 트랜잭션 안에서 같이 커밋된다 */
@Component
class SinglePlayerCleanup(private val jdbc: JdbcClient) {

    @EventListener
    fun onUserDeleted(event: UserDeletedEvent) {
        listOf("ranking_runs", "story_results", "story_progress").forEach { table ->
            jdbc.sql("delete from $table where user_id = :u").param("u", event.userId).update()
        }
    }
}
