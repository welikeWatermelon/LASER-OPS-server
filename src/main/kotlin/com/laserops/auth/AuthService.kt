package com.laserops.auth

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class AuthTokens(
    val accessToken: String,
    val accessTokenExpiresAt: Instant,
    val refreshToken: String,
    val refreshTokenExpiresAt: Instant,
)

data class AuthResult(val user: UserAccount, val tokens: AuthTokens)

/** 다른 모듈이 계정을 조회할 때 쓰는 입구 */
interface UserQueryService {
    fun findActiveUser(id: UUID): UserAccount?

    /** 탈퇴하지 않은 계정의 닉네임. 없는(탈퇴한) id는 결과에 없다 */
    fun findActiveNicknames(ids: Collection<UUID>): Map<UUID, String>
}

@Service
class AuthService(
    private val users: UserRepository,
    private val refreshTokens: RefreshTokenRepository,
    private val tokenIssuer: TokenIssuer,
    private val properties: AuthProperties,
    private val clock: Clock,
) : UserQueryService {

    private val log = LoggerFactory.getLogger(javaClass)
    private val random = SecureRandom()

    override fun findActiveUser(id: UUID): UserAccount? = users.findActive(id)

    override fun findActiveNicknames(ids: Collection<UUID>): Map<UUID, String> = users.findActiveNicknames(ids)

    /** 새 게스트 계정과 토큰 쌍. 닉네임이 겹치면 다른 숫자로 몇 번 다시 시도한다 */
    @Transactional
    fun startGuest(): AuthResult {
        val now = clock.instant()
        val user = createGuestWithUniqueNickname(now)
        return AuthResult(user, issueTokens(user.id, familyId = UUID.randomUUID(), now))
    }

    /**
     * refresh token 회전. 정상이면 새 토큰 쌍, 아니면 null(→ 401).
     * 이미 쓴 토큰이 다시 오면 탈취로 보고 같은 로그인 묶음을 전부 무효로 만든다.
     * 이때도 무효 처리는 커밋돼야 하므로 예외를 던지지 않고 null을 돌려준다.
     *
     * 단, 무효가 된 지 [REUSE_GRACE] 안에 다시 온 경우는 같은 기기의 중복 요청(동시 요청, 재시도)으로 보고
     * 묶음은 건드리지 않는다. 안 그러면 동시에 온 두 요청 중 이긴 쪽이 받은 새 토큰까지 무효가 된다.
     */
    @Transactional
    fun refresh(refreshToken: String): AuthResult? {
        val now = clock.instant()
        val stored = refreshTokens.findByHashForUpdate(tokenIssuer.hash(refreshToken)) ?: return null

        if (stored.revokedAt != null) {
            if (stored.revokedAt.isAfter(now.minus(REUSE_GRACE))) return null
            val revoked = refreshTokens.revokeFamily(stored.familyId, now)
            log.warn("이미 쓴 refresh token 재사용: user={}, family={}, 무효 처리 {}개", stored.userId, stored.familyId, revoked)
            return null
        }
        if (!stored.expiresAt.isAfter(now)) return null

        val user = users.findActive(stored.userId) ?: return null
        if (!refreshTokens.revoke(stored.id, now)) return null
        return AuthResult(user, issueTokens(user.id, stored.familyId, now))
    }

    private fun issueTokens(userId: UUID, familyId: UUID, now: Instant): AuthTokens {
        val access = tokenIssuer.accessToken(userId, now)
        val refresh = tokenIssuer.newRefreshToken()
        val refreshExpiresAt = now.plus(properties.refreshTokenTtl)
        refreshTokens.insert(UUID.randomUUID(), userId, familyId, refresh.hash, refreshExpiresAt, now)
        return AuthTokens(access.value, access.expiresAt, refresh.value, refreshExpiresAt)
    }

    private fun createGuestWithUniqueNickname(now: Instant): UserAccount {
        repeat(NICKNAME_ATTEMPTS) {
            users.insertGuestIfNicknameFree(UUID.randomUUID(), guestNickname(), now)?.let { return it }
        }
        error("게스트 닉네임을 ${NICKNAME_ATTEMPTS}번 연속으로 겹쳐 만들지 못했습니다")
    }

    /** 게스트 + 숫자 8자리 (1억 개). 탈퇴한 계정도 닉네임을 쥐고 있으므로 넉넉하게 */
    private fun guestNickname() = "게스트%08d".format(random.nextInt(100_000_000))

    companion object {
        private const val NICKNAME_ATTEMPTS = 5

        /** 같은 토큰이 이 시간 안에 다시 오면 탈취가 아니라 중복 요청으로 본다 */
        val REUSE_GRACE: Duration = Duration.ofSeconds(10)
    }
}
