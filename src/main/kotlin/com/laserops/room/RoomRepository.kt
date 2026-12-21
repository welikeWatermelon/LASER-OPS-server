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
 * - room:{code}          해시: mode, host, maxPlayers, state, createdAt, version(바뀔 때마다 +1), 대결 규칙(wager, bestOf, roundSeconds, evenFooting)
 * - room:{code}:players  해시: userId → {"nickname","joinedAtMs","ready","weaponCode"}
 * - user:{userId}:room   문자열: 그 사용자가 지금 들어가 있는 방 코드 (방장이든 손님이든 한 방만)
 *
 * 만들기·입장·나가기는 Lua 스크립트로 한 번에 처리한다. 두 사람이 동시에 마지막 자리에 들어와도 한 명만 들어가고,
 * 같은 사람이 방 만들기를 연달아 눌러도 방이 하나만 남는다.
 *
 * 스크립트가 KEYS로 넘기지 않은 키(다른 사람의 user 키, 전에 있던 방)도 건드리므로 **Redis 한 대(단일 노드) 전용**이다.
 * Redis Cluster로 옮길 때는 키 설계를 다시 한다.
 */
@Repository
class RoomRepository(
    private val redis: StringRedisTemplate,
    private val jsonMapper: JsonMapper,
) {
    private data class PlayerValue(val nickname: String, val joinedAtMs: Long, val ready: Boolean = false, val weaponCode: String? = null)

    /**
     * 코드가 비어 있으면 방을 만들고 true. 이미 쓰는 코드면 false.
     * 방장이 다른 방에 들어가 있었으면 먼저 그 방에서 나온다 (자기가 방장이던 방이면 닫는다).
     */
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

    /** 방장만, 대기 중에만 바꾼다. [fields]에 있는 항목만 쓴다 (비어 있으면 확인만) */
    fun updateSettings(code: String, hostId: UUID, fields: Map<String, String>): UpdateOutcome =
        UpdateOutcome.valueOf(
            redis.execute(
                UPDATE_SETTINGS,
                listOf(roomKey(code)),
                hostId.toString(),
                *fields.flatMap { (name, value) -> listOf(name, value) }.toTypedArray(),
            ),
        )

    /** 준비 / 준비 풀기. 방에 있는 사람만, 대기 중에만 */
    fun setReady(code: String, userId: UUID, ready: Boolean, weaponCode: String?): ReadyOutcome =
        ReadyOutcome.valueOf(
            redis.execute(
                SET_READY,
                listOf(roomKey(code), playersKey(code)),
                userId.toString(),
                ready.toString(),
                weaponCode.orEmpty(),
            ),
        )

    /** 꽉 찼고 모두 준비됐으면 경기 중으로 바꾸고 true */
    fun tryStart(code: String, matchId: UUID, ttlSeconds: Long): Boolean =
        redis.execute(TRY_START, listOf(roomKey(code), playersKey(code)), matchId.toString(), ttlSeconds.toString()) == 1L

    /** 경기를 열지 못했다. 방을 대기로 되돌리고 모두의 준비를 푼다 */
    fun abortStart(code: String, matchId: UUID): Boolean =
        redis.execute(ABORT_START, listOf(roomKey(code), playersKey(code)), matchId.toString()) == 1L

    /** 복수전: 끝난 방을 같은 사람·같은 규칙으로 대기로 되돌린다. 방에 있는 사람만 */
    fun rematch(code: String, userId: UUID, ttlSeconds: Long): UpdateOutcome =
        UpdateOutcome.valueOf(redis.execute(REMATCH, listOf(roomKey(code), playersKey(code)), userId.toString(), ttlSeconds.toString(), code))

    /** 경기가 끝났다. 결과를 보여줄 동안만 남긴다 */
    fun finish(code: String, matchId: UUID, ttlSeconds: Long): Boolean =
        redis.execute(FINISH, listOf(roomKey(code), playersKey(code)), matchId.toString(), ttlSeconds.toString()) == 1L

    fun join(code: String, player: RoomPlayer, ttlSeconds: Long): JoinOutcome =
        JoinOutcome.valueOf(
            redis.execute(
                JOIN,
                listOf(roomKey(code), playersKey(code), userRoomKey(player.userId)),
                player.userId.toString(),
                playerJson(player),
                ttlSeconds.toString(),
                code,
            ),
        )

    /** 방장이 나가면 방이 없어진다. 방에 없던 사람이면 아무것도 안 하고 false */
    fun leave(code: String, userId: UUID): Boolean =
        (redis.execute(LEAVE, listOf(roomKey(code), playersKey(code), userRoomKey(userId)), userId.toString(), code) ?: 0L) > 0L

    /** 사용자가 지금 들어가 있는 방 코드 (방이 이미 사라졌을 수도 있다) */
    fun currentRoomCode(userId: UUID): String? = redis.opsForValue().get(userRoomKey(userId))

    fun find(code: String, now: Instant): Room? {
        val room = redis.opsForHash<String, String>().entries(roomKey(code))
        if (room.isEmpty()) return null
        val ttlMs = redis.getExpire(roomKey(code), TimeUnit.MILLISECONDS)
        if (ttlMs == null || ttlMs < 0) return null
        val players = redis.opsForHash<String, String>().entries(playersKey(code)).map { (id, json) ->
            val value = jsonMapper.readValue(json, PlayerValue::class.java)
            RoomPlayer(UUID.fromString(id), value.nickname, value.joinedAtMs, value.ready, value.weaponCode)
        }
        val hostId = UUID.fromString(room.getValue("host"))
        return Room(
            code = code,
            mode = RoomMode.valueOf(room.getValue("mode")),
            state = RoomState.valueOf(room.getValue("state")),
            hostId = hostId,
            maxPlayers = room.getValue("maxPlayers").toInt(),
            version = room["version"]?.toLong() ?: 0L,
            players = players.sortedWith(compareBy<RoomPlayer> { it.userId != hostId }.thenBy { it.joinedAtMs }),
            settings = DuelSettings(
                wager = room["wager"] ?: DEFAULT_SETTINGS.wager,
                bestOf = room["bestOf"]?.toInt() ?: DEFAULT_SETTINGS.bestOf,
                roundSeconds = room["roundSeconds"]?.toInt() ?: DEFAULT_SETTINGS.roundSeconds,
                evenFooting = room["evenFooting"]?.toBoolean() ?: DEFAULT_SETTINGS.evenFooting,
            ),
            expiresAt = now.plusMillis(ttlMs),
            matchId = room["matchId"]?.let(UUID::fromString),
        )
    }

    private fun playerJson(player: RoomPlayer) =
        jsonMapper.writeValueAsString(PlayerValue(player.nickname, player.joinedAtMs, player.ready, player.weaponCode))

    private companion object {
        val DEFAULT_SETTINGS = DuelSettings()

        fun roomKey(code: String) = "room:$code"
        fun playersKey(code: String) = "room:$code:players"
        fun userRoomKey(userId: UUID) = "user:$userId:room"

        /**
         * 방 코드 [code]에서 사용자 [userId]를 뺀다. 방장이면 방을 닫고 남은 사람의 user 키도 지운다.
         * 사용자 자신의 user 키가 이 방을 가리키면 지운다.
         */
        const val LEAVE_FN = """
            local function leave_room(code, userId)
                local roomKey = 'room:' .. code
                local playersKey = roomKey .. ':players'
                local userKey = 'user:' .. userId .. ':room'
                if redis.call('GET', userKey) == code then redis.call('DEL', userKey) end
                if redis.call('EXISTS', roomKey) == 0 then return 0 end
                if redis.call('HGET', roomKey, 'host') == userId then
                    for _, other in ipairs(redis.call('HKEYS', playersKey)) do
                        local otherKey = 'user:' .. other .. ':room'
                        if redis.call('GET', otherKey) == code then redis.call('DEL', otherKey) end
                    end
                    redis.call('DEL', roomKey, playersKey)
                    return 2
                end
                local removed = redis.call('HDEL', playersKey, userId)
                if removed == 1 then redis.call('HINCRBY', roomKey, 'version', 1) end
                return removed
            end
        """

        val CREATE: RedisScript<Long> = RedisScript.of(
            LEAVE_FN + """
            if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
            local previous = redis.call('GET', KEYS[3])
            if previous then leave_room(previous, ARGV[2]) end
            redis.call('HSET', KEYS[1], 'mode', ARGV[1], 'host', ARGV[2], 'maxPlayers', ARGV[3], 'state', 'WAITING', 'createdAt', ARGV[4], 'version', 1)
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
            local current = redis.call('GET', KEYS[3])
            -- 끝난 경기의 방(결과 화면)에 남아 있는 건 다른 방에 있는 걸로 치지 않는다
            if current and current ~= ARGV[4] and redis.call('EXISTS', 'room:' .. current) == 1
                and redis.call('HGET', 'room:' .. current, 'state') ~= 'FINISHED' then
                return 'IN_OTHER_ROOM'
            end
            if redis.call('HGET', KEYS[1], 'state') ~= 'WAITING' then return 'NOT_WAITING' end
            if redis.call('HLEN', KEYS[2]) >= tonumber(redis.call('HGET', KEYS[1], 'maxPlayers')) then return 'FULL' end
            redis.call('HSET', KEYS[2], ARGV[1], ARGV[2])
            redis.call('HINCRBY', KEYS[1], 'version', 1)
            redis.call('EXPIRE', KEYS[1], ARGV[3])
            redis.call('EXPIRE', KEYS[2], ARGV[3])
            for _, member in ipairs(redis.call('HKEYS', KEYS[2])) do
                redis.call('SET', 'user:' .. member .. ':room', ARGV[4], 'EX', ARGV[3])
            end
            return 'JOINED'
            """.trimIndent(),
            String::class.java,
        )

        val UPDATE_SETTINGS: RedisScript<String> = RedisScript.of(
            """
            if redis.call('EXISTS', KEYS[1]) == 0 then return 'NOT_FOUND' end
            if redis.call('HGET', KEYS[1], 'host') ~= ARGV[1] then return 'NOT_HOST' end
            if redis.call('HGET', KEYS[1], 'state') ~= 'WAITING' then return 'NOT_WAITING' end
            if #ARGV > 1 then
                redis.call('HSET', KEYS[1], unpack(ARGV, 2))
                redis.call('HINCRBY', KEYS[1], 'version', 1)
                -- 규칙이 바뀌면 다시 확인하도록 모두의 준비를 푼다
                local playersKey = KEYS[1] .. ':players'
                local all = redis.call('HGETALL', playersKey)
                for i = 1, #all, 2 do
                    local player = cjson.decode(all[i + 1])
                    if player.ready then
                        player.ready = false
                        redis.call('HSET', playersKey, all[i], cjson.encode(player))
                    end
                end
            end
            return 'UPDATED'
            """.trimIndent(),
            String::class.java,
        )

        val SET_READY: RedisScript<String> = RedisScript.of(
            """
            if redis.call('EXISTS', KEYS[1]) == 0 then return 'NOT_FOUND' end
            local raw = redis.call('HGET', KEYS[2], ARGV[1])
            if not raw then return 'NOT_IN_ROOM' end
            if redis.call('HGET', KEYS[1], 'state') ~= 'WAITING' then return 'NOT_WAITING' end
            local player = cjson.decode(raw)
            player.ready = (ARGV[2] == 'true')
            if player.ready then player.weaponCode = ARGV[3] else player.weaponCode = cjson.null end
            redis.call('HSET', KEYS[2], ARGV[1], cjson.encode(player))
            redis.call('HINCRBY', KEYS[1], 'version', 1)
            return 'UPDATED'
            """.trimIndent(),
            String::class.java,
        )

        val TRY_START: RedisScript<Long> = RedisScript.of(
            """
            if redis.call('HGET', KEYS[1], 'state') ~= 'WAITING' then return 0 end
            local all = redis.call('HGETALL', KEYS[2])
            if #all / 2 < tonumber(redis.call('HGET', KEYS[1], 'maxPlayers')) then return 0 end
            for i = 2, #all, 2 do
                if not cjson.decode(all[i]).ready then return 0 end
            end
            redis.call('HSET', KEYS[1], 'state', 'PLAYING', 'matchId', ARGV[1])
            redis.call('HINCRBY', KEYS[1], 'version', 1)
            redis.call('EXPIRE', KEYS[1], ARGV[2])
            redis.call('EXPIRE', KEYS[2], ARGV[2])
            for i = 1, #all, 2 do redis.call('EXPIRE', 'user:' .. all[i] .. ':room', ARGV[2]) end
            return 1
            """.trimIndent(),
            Long::class.java,
        )

        val ABORT_START: RedisScript<Long> = RedisScript.of(
            """
            if redis.call('HGET', KEYS[1], 'state') ~= 'PLAYING' then return 0 end
            if redis.call('HGET', KEYS[1], 'matchId') ~= ARGV[1] then return 0 end
            redis.call('HSET', KEYS[1], 'state', 'WAITING')
            redis.call('HDEL', KEYS[1], 'matchId')
            local all = redis.call('HGETALL', KEYS[2])
            for i = 1, #all, 2 do
                local player = cjson.decode(all[i + 1])
                player.ready = false
                player.weaponCode = cjson.null
                redis.call('HSET', KEYS[2], all[i], cjson.encode(player))
            end
            redis.call('HINCRBY', KEYS[1], 'version', 1)
            return 1
            """.trimIndent(),
            Long::class.java,
        )

        val REMATCH: RedisScript<String> = RedisScript.of(
            """
            if redis.call('EXISTS', KEYS[1]) == 0 then return 'NOT_FOUND' end
            -- 다른 방으로 옮겨 간 사람은 이 방 사람이 아니다 (끝난 방에 있던 사람은 다른 방에 들어갈 수 있다)
            local function still_here(member)
                local pointer = redis.call('GET', 'user:' .. member .. ':room')
                return (not pointer) or pointer == ARGV[3]
            end
            if redis.call('HEXISTS', KEYS[2], ARGV[1]) == 0 or not still_here(ARGV[1]) then return 'NOT_HOST' end
            local state = redis.call('HGET', KEYS[1], 'state')
            -- 둘이 거의 같이 누르는 게 보통이라, 이미 복수전으로 돌아가 있으면 그대로 성공
            if state == 'WAITING' and redis.call('HEXISTS', KEYS[1], 'matchId') == 0 then return 'UNCHANGED' end
            if state ~= 'FINISHED' then return 'NOT_WAITING' end
            redis.call('HSET', KEYS[1], 'state', 'WAITING')
            redis.call('HDEL', KEYS[1], 'matchId')
            local all = redis.call('HGETALL', KEYS[2])
            for i = 1, #all, 2 do
                if still_here(all[i]) then
                    local player = cjson.decode(all[i + 1])
                    player.ready = false
                    player.weaponCode = cjson.null
                    redis.call('HSET', KEYS[2], all[i], cjson.encode(player))
                    redis.call('SET', 'user:' .. all[i] .. ':room', ARGV[3], 'EX', ARGV[2])
                else
                    redis.call('HDEL', KEYS[2], all[i])
                end
            end
            -- 방장이 다른 방으로 갔으면 누른 사람이 방장이 된다
            if redis.call('HEXISTS', KEYS[2], redis.call('HGET', KEYS[1], 'host')) == 0 then
                redis.call('HSET', KEYS[1], 'host', ARGV[1])
            end
            redis.call('HINCRBY', KEYS[1], 'version', 1)
            redis.call('EXPIRE', KEYS[1], ARGV[2])
            redis.call('EXPIRE', KEYS[2], ARGV[2])
            return 'UPDATED'
            """.trimIndent(),
            String::class.java,
        )

        val FINISH: RedisScript<Long> = RedisScript.of(
            """
            if redis.call('HGET', KEYS[1], 'state') ~= 'PLAYING' then return 0 end
            if redis.call('HGET', KEYS[1], 'matchId') ~= ARGV[1] then return 0 end
            redis.call('HSET', KEYS[1], 'state', 'FINISHED')
            redis.call('HINCRBY', KEYS[1], 'version', 1)
            redis.call('EXPIRE', KEYS[1], ARGV[2])
            redis.call('EXPIRE', KEYS[2], ARGV[2])
            for _, member in ipairs(redis.call('HKEYS', KEYS[2])) do
                local userKey = 'user:' .. member .. ':room'
                if redis.call('GET', userKey) == string.sub(KEYS[1], 6) then redis.call('EXPIRE', userKey, ARGV[2]) end
            end
            return 1
            """.trimIndent(),
            Long::class.java,
        )

        val LEAVE: RedisScript<Long> = RedisScript.of(
            LEAVE_FN + """
            return leave_room(ARGV[2], ARGV[1])
            """.trimIndent(),
            Long::class.java,
        )
    }
}
