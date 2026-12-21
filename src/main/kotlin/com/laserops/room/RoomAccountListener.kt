package com.laserops.room

import com.laserops.auth.UserDeletedEvent
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener

/**
 * 탈퇴가 커밋되면 들어가 있던 방에서 나온다 (경기 중이면 진 걸로).
 * 커밋 뒤라 여기서 실패해도 탈퇴는 그대로다 (로그만 남는다). 그때 방은 만료(대기 30분)까지 남는다
 */
@Component
class RoomAccountListener(private val rooms: RoomRepository, private val roomService: RoomService) {

    @TransactionalEventListener
    fun onUserDeleted(event: UserDeletedEvent) {
        rooms.currentRoomCode(event.userId)?.let { roomService.leave(it, event.userId) }
    }
}
