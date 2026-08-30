package com.reservario.reservation.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class TurnTimeTest {
    private val bands =
        listOf(
            TurnTime.Band(minParty = 1, maxParty = 2, minutes = 90),
            TurnTime.Band(minParty = 3, maxParty = 4, minutes = 105),
            TurnTime.Band(minParty = 5, maxParty = 8, minutes = 120),
        )

    @Test
    fun `a couple gets the shortest turn time`() {
        assertEquals(90, TurnTime.forParty(2, bands))
    }

    @Test
    fun `a party of four gets the middle band`() {
        assertEquals(105, TurnTime.forParty(4, bands))
    }

    @Test
    fun `a party of six gets the longest band`() {
        assertEquals(120, TurnTime.forParty(6, bands))
    }

    @Test
    fun `a party larger than every band gets the widest band, not the default`() {
        // The bands exist to say that bigger parties sit longer; falling back to 90 minutes
        // for a party of twelve would turn the table over far too early.
        assertEquals(120, TurnTime.forParty(12, bands))
    }

    @Test
    fun `a restaurant with no bands configured gets the default`() {
        assertEquals(TurnTime.DEFAULT_MINUTES, TurnTime.forParty(4, emptyList()))
    }

    @Test
    fun `band boundaries are inclusive`() {
        assertEquals(90, TurnTime.forParty(1, bands))
        assertEquals(105, TurnTime.forParty(3, bands))
        assertEquals(120, TurnTime.forParty(5, bands))
        assertEquals(120, TurnTime.forParty(8, bands))
    }
}
