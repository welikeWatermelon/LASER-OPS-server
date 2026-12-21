package com.laserops.auth

import org.slf4j.LoggerFactory
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Clock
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
     */
    @Transactional
    fun refresh(refreshToken: String): AuthResult? {
        val now = clock.instant()
        val stored = refreshTokens.findByHashForUpdate(tokenIssuer.hash(refreshToken)) ?: return null

        if (stored.revokedAt != null) {
            val revoked = refreshTokens.revokeFamily(stored.familyId, now)
            log.warn("이미 쓴 refresh token 재사용: user={}, family={}, 무효 처리 {}개", stored.userId, stored.familyId, revoked)
            return null
        }
        if (!stored.expiresAt.isAfter(now)) return null

        val user = users.findActive(stored.userId) ?: return null
        refreshTokens.revoke(stored.id, now)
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
        repeat(NICKNAME_ATTEMPTS - 1) {
            try {
                return users.insertGuest(UUID.randomUUID(), guestNickname(), now)
            } catch (_: DuplicateKeyException) {
                // 100만 개 중 겹침. 다른 숫자로 다시
            }
        }
        return users.insertGuest(UUID.randomUUID(), guestNickname(), now)
    }

    private fun guestNickname() = "게스트%06d".format(random.nextInt(1_000_000))

    companion object {
        private const val NICKNAME_ATTEMPTS = 5
    }
}
