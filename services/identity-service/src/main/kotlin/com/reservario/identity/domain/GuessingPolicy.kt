package com.reservario.identity.domain

import java.time.Duration
import java.time.Instant

/**
 * Slows down whoever keeps getting a password wrong.
 *
 * Counted for one account from one network address. Counting by account alone would let anybody
 * who knows an email lock its owner out, and that is easier to do than guessing a password.
 */
object GuessingPolicy {
    const val FREE_ATTEMPTS = 5
    val WINDOW: Duration = Duration.ofHours(1)
    private val FIRST_WAIT: Duration = Duration.ofSeconds(30)
    private val LONGEST_WAIT: Duration = Duration.ofMinutes(15)
    private const val DOUBLINGS = 5

    /** How much longer to wait after [failures], the last of them at [lastFailure]. */
    fun wait(
        failures: Int,
        lastFailure: Instant?,
        now: Instant,
    ): Duration {
        if (lastFailure == null || failures < FREE_ATTEMPTS) return Duration.ZERO
        val doublings = (failures - FREE_ATTEMPTS).coerceAtMost(DOUBLINGS)
        val pause = FIRST_WAIT.multipliedBy(1L shl doublings).coerceAtMost(LONGEST_WAIT)
        return Duration.between(now, lastFailure.plus(pause)).coerceAtLeast(Duration.ZERO)
    }
}
