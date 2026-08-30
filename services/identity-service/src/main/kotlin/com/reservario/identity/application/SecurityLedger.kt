package com.reservario.identity.application

import com.reservario.identity.infrastructure.RefreshTokenRepository
import com.reservario.identity.infrastructure.UserRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * Writes that must survive the failure they accompany.
 *
 * A failed login ends in an exception, and an exception rolls the transaction back — which
 * would take the attempt counter with it and make the lockout permanently ineffective. The
 * same applies to revoking a token family on reuse detection: the revocation happens on the
 * way to throwing, so it cannot share the caller's transaction.
 *
 * Every method here therefore runs in its own transaction, and this class is a separate bean
 * so the calls go through Spring's proxy rather than being self-invocations that silently do
 * nothing.
 */
@Component
class SecurityLedger(
    private val users: UserRepository,
    private val refreshTokens: RefreshTokenRepository,
) {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun recordAttempt(
        email: String,
        succeeded: Boolean,
        ip: String?,
        userAgent: String?,
    ) {
        users.recordAttempt(email, succeeded, ip, userAgent)
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun recordFailedLogin(
        userId: UUID,
        lockUntil: Instant?,
        email: String,
        ip: String?,
        userAgent: String?,
    ) {
        users.recordFailedLogin(userId, lockUntil)
        users.recordAttempt(email, succeeded = false, ip = ip, userAgent = userAgent)
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun revokeFamily(
        familyId: UUID,
        reason: String,
        at: Instant,
    ): Int = refreshTokens.revokeFamily(familyId, reason, at)
}
