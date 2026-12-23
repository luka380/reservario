package com.reservario.identity.application

import com.reservario.contracts.identity.v1.UserRegistered
import com.reservario.identity.domain.GuessingPolicy
import com.reservario.identity.domain.PasswordPolicy
import com.reservario.identity.domain.RefreshTokenRecord
import com.reservario.identity.domain.RoleAssignment
import com.reservario.identity.domain.ScopeType
import com.reservario.identity.domain.UserAccount
import com.reservario.identity.domain.UserStatus
import com.reservario.identity.infrastructure.IdentityEvents
import com.reservario.identity.infrastructure.OpaqueTokens
import com.reservario.identity.infrastructure.PasswordHasher
import com.reservario.identity.infrastructure.RefreshTokenRepository
import com.reservario.identity.infrastructure.RoleRepository
import com.reservario.identity.infrastructure.TokenIssuer
import com.reservario.identity.infrastructure.UserRepository
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class AuthenticatedSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSeconds: Int,
    val user: UserAccount,
    val assignments: List<RoleAssignment>,
    val permVersion: Int,
)

data class ClientContext(
    val userAgent: String? = null,
    val ip: String? = null,
)

@Service
class AuthenticationService(
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val refreshTokens: RefreshTokenRepository,
    private val hasher: PasswordHasher,
    private val issuer: TokenIssuer,
    private val events: IdentityEvents,
    private val ledger: SecurityLedger,
    @Value("\${reservario.security.refresh-token-ttl}") private val refreshTokenTtl: Duration,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Something to check a password against when there is no account. */
    private val nobodysHash: String by lazy { hasher.hash(OpaqueTokens.generate()) }

    @Transactional
    fun registerCustomer(
        email: String,
        password: String,
        displayName: String,
        phone: String?,
        client: ClientContext = ClientContext(),
    ): AuthenticatedSession {
        val normalised = normalise(email)
        requireValidEmail(normalised)
        PasswordPolicy.validate(password)
        if (users.existsByEmail(normalised)) {
            throw DomainError.Conflict("Nalog sa tom email adresom već postoji")
        }
        if (displayName.isBlank()) throw DomainError.Invalid("displayName", "Ime je obavezno")
        if (displayName.length > MAX_NAME_LENGTH) throw DomainError.Invalid("displayName", "Ime je predugačko")
        if (phone.orEmpty().length > MAX_PHONE_LENGTH) throw DomainError.Invalid("phone", "Broj telefona je predugačak")

        val user =
            UserAccount(
                id = Uuid7.generate(),
                email = normalised,
                displayName = displayName.trim(),
                phone = phone?.takeIf(String::isNotBlank),
            )
        users.insert(user, hasher.hash(password))
        roles.assign(user.id, CUSTOMER_ROLE, ScopeType.GLOBAL, null, grantedBy = null, expiresAt = null)

        events.publish(
            eventType = "user.registered",
            restaurantId = null,
            streamId = user.id,
            payload =
                UserRegistered
                    .newBuilder()
                    .setUserId(protoUuid(user.id))
                    .setEmail(user.email)
                    .setDisplayName(user.displayName)
                    .build(),
            actorName = user.displayName,
        )

        return startSession(user, client)
    }

    @Transactional
    fun authenticate(
        email: String,
        password: String,
        client: ClientContext = ClientContext(),
    ): AuthenticatedSession {
        val normalised = normalise(email)
        val now = Instant.now(clock)
        val guesses = users.guessesAt(normalised, client.ip, since = now.minus(GuessingPolicy.WINDOW))
        val wait = GuessingPolicy.wait(guesses.failures, guesses.lastFailure, now)
        if (!wait.isZero) throw DomainError.RateLimited(wait.seconds.toInt().coerceAtLeast(1))

        val user = users.findByEmail(normalised)
        // A password is checked even when there is no account, so that both answers take as long
        // and the form does not tell anybody who asks who has an account here.
        val storedHash = user?.let { users.passwordHashOf(it.id) } ?: nobodysHash
        if (!hasher.matches(password, storedHash) || user == null) {
            ledger.recordAttempt(normalised, succeeded = false, ip = client.ip, userAgent = client.userAgent)
            throw invalidCredentials()
        }
        // Only somebody who knows the password is told that the account exists and is switched off.
        requireEnabled(user)

        users.recordSuccessfulLogin(user.id, now)
        ledger.recordAttempt(normalised, succeeded = true, ip = client.ip, userAgent = client.userAgent)
        return startSession(user.copy(lastLoginAt = now), client)
    }

    private fun requireEnabled(user: UserAccount) {
        if (user.status == UserStatus.DISABLED) throw DomainError.Unauthenticated("Nalog je onemogućen")
    }

    /**
     * Rotates a refresh token.
     *
     * Presenting a token that has already been used means either it was stolen or a client is
     * replaying; in both cases the whole family is revoked, because there is no way to tell
     * the attacker's copy from the victim's.
     *
     * There is one exception. A page that is reloaded while it is refreshing has spent its
     * token and never saw the answer. It asks again with the [attemptId] it made up for the
     * first try, which nobody who only holds the token knows, and gets a fresh answer as long as
     * the lost one was never used.
     */
    @Transactional
    fun refresh(
        rawToken: String,
        client: ClientContext = ClientContext(),
        attemptId: String? = null,
    ): AuthenticatedSession {
        val now = Instant.now(clock)
        val presented = refreshTokens.findByRawToken(rawToken) ?: throw invalidCredentials()
        val record = if (presented.usedAt == null) presented else unansweredSuccessor(presented, attemptId, now)
        requireUsable(record, now)
        val user = users.findById(record.userId) ?: throw invalidCredentials()
        requireEnabled(user)

        val successorId = Uuid7.generate()
        val successorToken = OpaqueTokens.generate()
        refreshTokens.insert(
            id = successorId,
            userId = user.id,
            familyId = record.familyId,
            rawToken = successorToken,
            expiresAt = now.plus(refreshTokenTtl),
            userAgent = client.userAgent,
            ip = client.ip,
        )
        // The check above and this write are two steps; only this one decides who was first.
        // Losing rolls the successor back, so one token never buys two sessions.
        if (!refreshTokens.markUsed(record.id, successorId, attemptId, now)) {
            throw DomainError.Unauthenticated("Sesija je već obnovljena")
        }
        return issueFor(user, record.familyId, successorToken)
    }

    private fun requireUsable(
        record: RefreshTokenRecord,
        now: Instant,
    ) {
        if (record.revokedAt != null) throw DomainError.Unauthenticated("Sesija je opozvana")
        if (!now.isBefore(record.expiresAt)) throw DomainError.Unauthenticated("Sesija je istekla")
    }

    /**
     * The token this spent one was exchanged for, if the caller is the one who made the
     * exchange and never got it. Anything else is reuse, and ends the whole family.
     *
     * Followed along the chain, because a page can be reloaded more than once.
     */
    private fun unansweredSuccessor(
        spent: RefreshTokenRecord,
        attemptId: String?,
        now: Instant,
    ): RefreshTokenRecord {
        val attempt = attemptId?.takeIf(String::isNotBlank)?.let { OpaqueTokens.hash(it).toHexString() }
        var record = spent
        while (attempt != null && record.wasSpentBy(attempt)) {
            record = record.replacedBy?.let(refreshTokens::find) ?: break
        }
        if (record.usedAt == null) return record

        if (spent.revokedAt == null) {
            val revoked = ledger.revokeFamily(spent.familyId, "refresh token reuse detected", now)
            log.warn("refresh token reuse detected for user {}, revoked {} tokens", spent.userId, revoked)
        }
        throw DomainError.Unauthenticated("Sesija je opozvana")
    }

    @Transactional
    fun revoke(
        rawToken: String?,
        userId: UUID?,
        allSessions: Boolean,
    ) {
        val now = Instant.now(clock)
        when {
            allSessions && userId != null -> refreshTokens.revokeAllForUser(userId, "logout all sessions", now)
            rawToken != null -> {
                val record = refreshTokens.findByRawToken(rawToken) ?: return
                refreshTokens.revokeFamily(record.familyId, "logout", now)
            }
            else -> throw DomainError.Invalid("refreshToken", "Nedostaje token za odjavu")
        }
    }

    private fun startSession(
        user: UserAccount,
        client: ClientContext,
    ): AuthenticatedSession {
        val now = Instant.now(clock)
        // One login is one token family; the family id doubles as the session id in the token.
        val familyId = Uuid7.generate()
        val rawToken = OpaqueTokens.generate()
        refreshTokens.insert(
            id = Uuid7.generate(),
            userId = user.id,
            familyId = familyId,
            rawToken = rawToken,
            expiresAt = now.plus(refreshTokenTtl),
            userAgent = client.userAgent,
            ip = client.ip,
        )
        return issueFor(user, familyId, rawToken)
    }

    private fun issueFor(
        user: UserAccount,
        sessionId: UUID,
        rawRefreshToken: String,
    ): AuthenticatedSession {
        val assignments = roles.assignmentsOf(user.id)
        val permVersion = roles.permissionVersion()
        return AuthenticatedSession(
            accessToken = issuer.issue(user, sessionId, assignments, permVersion),
            refreshToken = rawRefreshToken,
            expiresInSeconds = issuer.ttlSeconds(),
            user = user,
            assignments = assignments,
            permVersion = permVersion,
        )
    }

    private fun normalise(email: String) = email.trim().lowercase()

    private fun requireValidEmail(email: String) {
        if (email.length > MAX_EMAIL_LENGTH || !EMAIL.matches(email)) throw DomainError.Invalid("email", "Neispravna email adresa")
    }

    private fun invalidCredentials() = DomainError.Unauthenticated("Pogrešan email ili lozinka")

    private fun protoUuid(value: UUID) =
        com.reservario.contracts.common.v1.Uuid
            .newBuilder()
            .setValue(value.toString())
            .build()

    private companion object {
        const val CUSTOMER_ROLE = "CUSTOMER"
        const val MAX_NAME_LENGTH = 120
        const val MAX_EMAIL_LENGTH = 254
        const val MAX_PHONE_LENGTH = 30
        val EMAIL = Regex("^[^@\\s]+@[^@\\s.]+(\\.[^@\\s.]+)+$")
    }
}
