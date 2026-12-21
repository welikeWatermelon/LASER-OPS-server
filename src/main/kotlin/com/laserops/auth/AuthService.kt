package com.laserops.auth

import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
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

/** 탈퇴했다. 다른 모듈은 이 사람의 데이터를 지운다 (같은 트랜잭션 안에서 불린다) */
data class UserDeletedEvent(val userId: UUID)

sealed interface LinkOutcome {
    data class Linked(val user: UserAccount) : LinkOutcome
    /** 그 소셜 계정은 이미 다른 LASER OPS 계정에 연결돼 있다 */
    data object IdentityInUse : LinkOutcome
    /** 이 계정에는 같은 제공자의 다른 계정이 이미 연결돼 있다 */
    data object ProviderAlreadyLinked : LinkOutcome
    data object UserNotFound : LinkOutcome
}

enum class NicknameOutcome { CHANGED, TAKEN, USER_NOT_FOUND }

/** 다른 모듈이 계정을 조회할 때 쓰는 입구 */
interface UserQueryService {
    fun findActiveUser(id: UUID): UserAccount?

    /** 탈퇴하지 않은 계정의 닉네임. 없는(탈퇴한) id는 결과에 없다 */
    fun findActiveNicknames(ids: Collection<UUID>): Map<UUID, String>
}

@Service
class AuthService(
    private val users: UserRepository,
    private val identities: IdentityRepository,
    private val refreshTokens: RefreshTokenRepository,
    private val events: ApplicationEventPublisher,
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

    /**
     * 소셜 로그인. 연결된 계정이 있으면 그 계정, 없으면 새 정식 계정을 만든다.
     * @return 계정과 토큰, 그리고 새로 만들었는지
     */
    @Transactional
    fun signInWithSocial(identity: VerifiedIdentity): Pair<AuthResult, Boolean> {
        val now = clock.instant()
        identities.lock(identity)
        identities.findUserId(identity)?.let { userId ->
            users.findActive(userId)?.let { user ->
                return AuthResult(user, issueTokens(user.id, UUID.randomUUID(), now)) to false
            }
            // 탈퇴한 계정에 연결이 남아 있다 (연결과 탈퇴가 겹친 옛 기록 등). 연결을 지우고 새 계정으로
            log.warn("탈퇴한 계정에 남은 소셜 연결을 지웁니다: user={}, provider={}", userId, identity.provider)
            identities.delete(identity)
        }
        val user = createMemberWithUniqueNickname(now)
        check(identities.insertIfAbsent(user.id, identity, now)) { "소셜 계정을 연결하지 못했습니다" }
        return AuthResult(user, issueTokens(user.id, UUID.randomUUID(), now)) to true
    }

    /** 지금 계정(보통 게스트)에 소셜 계정을 연결한다. 게스트 기록은 같은 계정이라 그대로 남는다 */
    @Transactional
    fun link(userId: UUID, identity: VerifiedIdentity): LinkOutcome {
        identities.lock(identity)
        // 사용자 행을 잠가 탈퇴와 순서를 정한다 (탈퇴가 먼저 커밋되면 여기서 없는 사용자로 끝난다)
        val user = users.lockActive(userId) ?: return LinkOutcome.UserNotFound
        when (identities.findUserId(identity)) {
            userId -> return LinkOutcome.Linked(user)
            null -> Unit
            else -> return LinkOutcome.IdentityInUse
        }
        if (identity.provider in identities.providersOf(userId)) return LinkOutcome.ProviderAlreadyLinked
        if (!identities.insertIfAbsent(userId, identity, clock.instant())) {
            // 같은 제공자의 다른 계정이 동시에 연결됐으면 그쪽이 이긴 것
            return if (identity.provider in identities.providersOf(userId)) LinkOutcome.ProviderAlreadyLinked else LinkOutcome.IdentityInUse
        }
        users.markMember(userId)
        return LinkOutcome.Linked(user.copy(isGuest = false))
    }

    fun linkedProviders(userId: UUID): List<SocialProvider> = identities.providersOf(userId)

    fun changeNickname(userId: UUID, nickname: String): NicknameOutcome {
        if (users.findActive(userId) == null) return NicknameOutcome.USER_NOT_FOUND
        return if (users.changeNickname(userId, nickname)) NicknameOutcome.CHANGED else NicknameOutcome.TAKEN
    }

    /** 이 refresh token이 속한 로그인을 끝낸다. 모르는 토큰이어도 조용히 끝 */
    @Transactional
    fun logout(refreshToken: String) {
        val stored = refreshTokens.findByHashForUpdate(tokenIssuer.hash(refreshToken)) ?: return
        refreshTokens.revokeFamily(stored.familyId, clock.instant())
    }

    /**
     * 탈퇴 (spec.md: deleted_at 표시 후 개인정보 파기, 랭킹에서 제외).
     * 닉네임을 지우고, 소셜 연결과 토큰을 없애고, 다른 모듈이 기록을 지우게 알린다.
     * 이미 탈퇴했으면 false
     */
    @Transactional
    fun deleteAccount(userId: UUID): Boolean {
        val now = clock.instant()
        if (!users.softDelete(userId, now)) return false
        identities.deleteAll(userId)
        refreshTokens.revokeAllForUser(userId, now)
        events.publishEvent(UserDeletedEvent(userId))
        log.info("탈퇴: user={}", userId)
        return true
    }

    private fun createMemberWithUniqueNickname(now: Instant): UserAccount {
        repeat(NICKNAME_ATTEMPTS) {
            users.insertMemberIfNicknameFree(UUID.randomUUID(), "요원%08d".format(random.nextInt(100_000_000)), now)?.let { return it }
        }
        error("닉네임을 ${NICKNAME_ATTEMPTS}번 연속으로 겹쳐 만들지 못했습니다")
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
