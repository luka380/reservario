package com.reservario.identity.domain

import java.time.Duration
import java.time.Instant

/**
 * Rate-limits guessing without letting an attacker lock a real person out permanently.
 *
 * The lock is short and self-clearing: long enough to make online guessing useless, short
 * enough that a guest who mistyped their password four times can still get in over dinner.
 */
object LockoutPolicy {
    const val MAX_ATTEMPTS = 5
    val LOCK_DURATION: Duration = Duration.ofMinutes(15)

    fun isLocked(
        lockedUntil: Instant?,
        now: Instant,
    ): Boolean = lockedUntil != null && now.isBefore(lockedUntil)

    /** The lock instant to store after a failure, or null when the account stays open. */
    fun lockAfterFailure(
        failedAttempts: Int,
        now: Instant,
    ): Instant? = if (failedAttempts + 1 >= MAX_ATTEMPTS) now.plus(LOCK_DURATION) else null

    fun remaining(
        lockedUntil: Instant?,
        now: Instant,
    ): Duration = if (isLocked(lockedUntil, now)) Duration.between(now, lockedUntil) else Duration.ZERO
}
