package com.laserops.room

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.stereotype.Repository
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 방 상태는 Redis에 둔다 (docs/spec.md 데이터 모델 Redis).
 * - room:{code}          해시: mode, host, maxPlayers, state, createdAt
 * - room:{code}:players  해시: userId → {"nickname","joinedAtMs"}
 * - user:{userId}:room   문자열: 그 사용자가 방장인 방 코드 (방 하나만 갖게)
 *
 * 만들기·입장·나가기는 Lua 스크립트로 한 번에 처리한다. 두 사람이 동시에 마지막 자리에 들어와도 한 명만 들어간다.
 */
@Repository
class RoomRepository(
    private val redis: StringRedisTemplate,
    private val jsonMapper: JsonMapper,
) {
    private data class PlayerValue(val nickname: String, val joinedAtMs: Long)

    /** 코드가 비어 있으면 방을 만들고 true. 이미 쓰는 코드면 false */
    fun createIfAbsent(code: String, mode: RoomMode, host: RoomPlayer, ttlSeconds: Long): Boolean =
        redis.execute(
            CREATE,
            listOf(roomKey(code), playersKey(code), userRoomKey(host.userId)),
            mode.name,
            host.userId.toString(),
            mode.maxPlayers.toString(),
            host.joinedAtMs.toString(),
            ttlSeconds.toString(),
            playerJson(host),
            code,
        ) == 1L

    fun join(code: String, player: RoomPlayer, ttlSeconds: Long): JoinOutcome =
        JoinOutcome.valueOf(
            redis.execute(
                JOIN,
                listOf(roomKey(code), playersKey(code)),
                player.userId.toString(),
                playerJson(player),
                ttlSeconds.toString(),
            ),
        )

    /** 방장이 나가면 방이 없어진다. 방에 없던 사람이면 아무것도 안 한다 */
    fun leave(code: String, userId: UUID) {
        redis.execute(LEAVE, listOf(roomKey(code), playersKey(code), userRoomKey(userId)), userId.toString(), code)
    }

    /** 사용자가 방장인 방 코드 */
    fun hostedRoomCode(userId: UUID): String? = redis.opsForValue().get(userRoomKey(userId))

    fun find(code: String, now: Instant): Room? {
        val room = redis.opsForHash<String, String>().entries(roomKey(code))
        if (room.isEmpty()) return null
        val ttlMs = redis.getExpire(roomKey(code), TimeUnit.MILLISECONDS)
        if (ttlMs == null || ttlMs < 0) return null
        val players = redis.opsForHash<String, String>().entries(playersKey(code)).map { (id, json) ->
            val value = jsonMapper.readValue(json, PlayerValue::class.java)
            RoomPlayer(UUID.fromString(id), value.nickname, value.joinedAtMs)
        }
        val hostId = UUID.fromString(room.getValue("host"))
        return Room(
            code = code,
            mode = RoomMode.valueOf(room.getValue("mode")),
            state = RoomState.valueOf(room.getValue("state")),
            hostId = hostId,
            maxPlayers = room.getValue("maxPlayers").toInt(),
            players = players.sortedWith(compareBy<RoomPlayer> { it.userId != hostId }.thenBy { it.joinedAtMs }),
            expiresAt = now.plusMillis(ttlMs),
        )
    }

    private fun playerJson(player: RoomPlayer) =
        jsonMapper.writeValueAsString(PlayerValue(player.nickname, player.joinedAtMs))

    private companion object {
        fun roomKey(code: String) = "room:$code"
        fun playersKey(code: String) = "room:$code:players"
        fun userRoomKey(userId: UUID) = "user:$userId:room"

        val CREATE: RedisScript<Long> = RedisScript.of(
            """
            if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
            redis.call('HSET', KEYS[1], 'mode', ARGV[1], 'host', ARGV[2], 'maxPlayers', ARGV[3], 'state', 'WAITING', 'createdAt', ARGV[4])
            redis.call('EXPIRE', KEYS[1], ARGV[5])
            redis.call('DEL', KEYS[2])
            redis.call('HSET', KEYS[2], ARGV[2], ARGV[6])
            redis.call('EXPIRE', KEYS[2], ARGV[5])
            redis.call('SET', KEYS[3], ARGV[7], 'EX', ARGV[5])
            return 1
            """.trimIndent(),
            Long::class.java,
        )

        val JOIN: RedisScript<String> = RedisScript.of(
            """
            if redis.call('EXISTS', KEYS[1]) == 0 then return 'NOT_FOUND' end
            if redis.call('HEXISTS', KEYS[2], ARGV[1]) == 1 then return 'ALREADY_IN' end
            if redis.call('HGET', KEYS[1], 'state') ~= 'WAITING' then return 'NOT_WAITING' end
            if redis.call('HLEN', KEYS[2]) >= tonumber(redis.call('HGET', KEYS[1], 'maxPlayers')) then return 'FULL' end
            redis.call('HSET', KEYS[2], ARGV[1], ARGV[2])
            redis.call('EXPIRE', KEYS[1], ARGV[3])
            redis.call('EXPIRE', KEYS[2], ARGV[3])
            local host = redis.call('HGET', KEYS[1], 'host')
            redis.call('EXPIRE', 'user:' .. host .. ':room', ARGV[3])
            return 'JOINED'
            """.trimIndent(),
            String::class.java,
        )

        val LEAVE: RedisScript<Long> = RedisScript.of(
            """
            if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
            if redis.call('HGET', KEYS[1], 'host') == ARGV[1] then
                redis.call('DEL', KEYS[1], KEYS[2])
                if redis.call('GET', KEYS[3]) == ARGV[2] then redis.call('DEL', KEYS[3]) end
                return 2
            end
            return redis.call('HDEL', KEYS[2], ARGV[1])
            """.trimIndent(),
            Long::class.java,
        )
    }
}
