package com.reservario.identity.application

import com.reservario.identity.infrastructure.RefreshTokenRepository
import com.reservario.identity.infrastructure.UserRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * Writes that must survive the failure they come with.
 *
 * A failed sign-in ends in an exception, which rolls back the caller's transaction and would take
 * the count of attempts with it. So every method here has a transaction of its own, and they are in
 * a separate bean because Spring's proxy does not see calls within one.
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
    fun revokeFamily(
        familyId: UUID,
        reason: String,
        at: Instant,
    ): Int = refreshTokens.revokeFamily(familyId, reason, at)
}
