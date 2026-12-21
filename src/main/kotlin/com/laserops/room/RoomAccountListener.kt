package com.laserops.room

import com.laserops.auth.UserDeletedEvent
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener

/** 탈퇴가 커밋되면 들어가 있던 방에서 나온다 (경기 중이면 진 걸로) */
@Component
class RoomAccountListener(private val rooms: RoomRepository, private val roomService: RoomService) {

    @TransactionalEventListener
    fun onUserDeleted(event: UserDeletedEvent) {
        rooms.currentRoomCode(event.userId)?.let { roomService.leave(it, event.userId) }
    }
}
