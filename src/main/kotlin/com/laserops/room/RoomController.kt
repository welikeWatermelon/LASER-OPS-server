package com.laserops.room

import com.laserops.auth.UserAccount
import com.laserops.auth.UserQueryService
import com.laserops.common.ErrorResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class CreateRoomRequest(@field:NotBlank val mode: String?)

data class RoomPlayerView(val nickname: String, val isHost: Boolean, val isMe: Boolean)

/** 계약: docs/contracts/rooms.md. 다른 사람의 사용자 id는 내려주지 않는다 */
data class RoomView(
    val code: String,
    val mode: RoomMode,
    val state: RoomState,
    val maxPlayers: Int,
    val players: List<RoomPlayerView>,
    val joinUrl: String,
    val expiresAt: Instant,
)

@RestController
@EnableConfigurationProperties(RoomProperties::class)
class RoomController(
    private val roomService: RoomService,
    private val users: UserQueryService,
    private val properties: RoomProperties,
) {

    @PostMapping("/rooms")
    fun create(@AuthenticationPrincipal jwt: Jwt, @Valid @RequestBody request: CreateRoomRequest): ResponseEntity<Any> {
        val user = activeUser(jwt) ?: return error(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "로그인이 필요합니다")
        val mode = RoomMode.entries.firstOrNull { it.name == request.mode!!.trim().uppercase() }
            ?: return error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "지금 만들 수 있는 방은 DUEL뿐입니다")
        val room = roomService.create(mode, user.id, user.nickname)
        return ResponseEntity.status(HttpStatus.CREATED).body(view(room, user.id))
    }

    @GetMapping("/rooms/{code}")
    fun find(@AuthenticationPrincipal jwt: Jwt, @PathVariable code: String): ResponseEntity<Any> {
        val user = activeUser(jwt) ?: return error(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "로그인이 필요합니다")
        val room = roomService.findRoom(code) ?: return notFound()
        return ResponseEntity.ok(view(room, user.id))
    }

    @PostMapping("/rooms/{code}/join")
    fun join(@AuthenticationPrincipal jwt: Jwt, @PathVariable code: String): ResponseEntity<Any> {
        val user = activeUser(jwt) ?: return error(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "로그인이 필요합니다")
        return when (val result = roomService.join(code, user.id, user.nickname)) {
            is RoomResult.Ok -> ResponseEntity.ok(view(result.room, user.id))
            RoomResult.NotFound -> notFound()
            RoomResult.Full -> error(HttpStatus.CONFLICT, "ROOM_FULL", "방이 꽉 찼습니다")
            RoomResult.NotWaiting -> error(HttpStatus.CONFLICT, "ROOM_NOT_WAITING", "이미 시작한 방입니다")
        }
    }

    @PostMapping("/rooms/{code}/leave")
    fun leave(@AuthenticationPrincipal jwt: Jwt, @PathVariable code: String): ResponseEntity<Any> {
        val user = activeUser(jwt) ?: return error(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "로그인이 필요합니다")
        roomService.leave(code, user.id)
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(RoomCodeExhaustedException::class)
    fun codeExhausted(): ResponseEntity<Any> =
        error(HttpStatus.SERVICE_UNAVAILABLE, "ROOM_CODE_EXHAUSTED", "잠시 후 다시 시도해 주세요")

    private fun view(room: Room, viewerId: UUID) = RoomView(
        code = room.code,
        mode = room.mode,
        state = room.state,
        maxPlayers = room.maxPlayers,
        players = room.players.map { RoomPlayerView(it.nickname, isHost = it.userId == room.hostId, isMe = it.userId == viewerId) },
        joinUrl = properties.joinUrl(room.code),
        expiresAt = room.expiresAt,
    )

    private fun activeUser(jwt: Jwt): UserAccount? =
        runCatching { UUID.fromString(jwt.subject) }.getOrNull()?.let { users.findActiveUser(it) }

    private fun notFound() = error(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "방이 없거나 끝났습니다")

    private fun error(status: HttpStatus, code: String, message: String): ResponseEntity<Any> =
        ResponseEntity.status(status).body(ErrorResponse(code, message))
}
