package com.reservario.identity.domain

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class GuessingPolicyTest {
    private val now = Instant.parse("2026-09-12T18:00:00Z")

    private fun waitAfter(
        failures: Int,
        ago: Duration = Duration.ZERO,
    ) = GuessingPolicy.wait(failures, now.minus(ago), now).seconds

    @Test
    fun `a few mistakes cost nothing`() {
        assertEquals(0, GuessingPolicy.wait(0, null, now).seconds)
        assertEquals(listOf(0L, 0L, 0L, 0L), (1..4).map { waitAfter(it) })
    }

    @Test
    fun `every mistake after that costs twice as much, up to a quarter of an hour`() {
        assertEquals(listOf(30L, 60L, 120L, 240L, 480L, 900L, 900L), (5..11).map { waitAfter(it) })
        assertEquals(900, waitAfter(5_000))
    }

    @Test
    fun `the wait runs out by itself`() {
        assertEquals(10, waitAfter(5, ago = Duration.ofSeconds(20)))
        assertEquals(0, waitAfter(5, ago = Duration.ofSeconds(31)))
    }
}
