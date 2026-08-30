package com.reservario.identity.domain

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LockoutPolicyTest {
    private val now = Instant.parse("2026-09-12T18:00:00Z")

    @Test
    fun `an account with no lock is open`() {
        assertFalse(LockoutPolicy.isLocked(null, now))
    }

    @Test
    fun `early failures do not lock the account`() {
        (0..2).forEach { attempts ->
            assertNull(LockoutPolicy.lockAfterFailure(attempts, now), "attempt $attempts should not lock")
        }
    }

    @Test
    fun `the fifth failure locks the account`() {
        val lockedUntil = LockoutPolicy.lockAfterFailure(4, now)

        assertEquals(now.plus(Duration.ofMinutes(15)), lockedUntil)
    }

    @Test
    fun `a lock in the future holds`() {
        assertTrue(LockoutPolicy.isLocked(now.plusSeconds(60), now))
    }

    @Test
    fun `a lock in the past has expired`() {
        assertFalse(LockoutPolicy.isLocked(now.minusSeconds(1), now))
    }

    @Test
    fun `remaining time is zero once the lock expires`() {
        assertEquals(Duration.ZERO, LockoutPolicy.remaining(now.minusSeconds(1), now))
    }
}
