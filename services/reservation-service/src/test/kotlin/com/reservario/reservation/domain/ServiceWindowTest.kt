package com.reservario.reservation.domain

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServiceWindowTest {
    private val opens = Instant.parse("2026-09-12T16:00:00Z")
    private val dinner =
        ServiceWindow(
            opensAt = opens,
            lastSeatingAt = opens.plus(Duration.ofHours(2)),
            slotMode = "FIXED",
            slotIntervalMinutes = 30,
            maxCoversPerInterval = 10,
        )

    private fun at(minutes: Long) = opens.plus(Duration.ofMinutes(minutes))

    @Test
    fun `fixed sittings start on the grid and stop at the last seating`() {
        assertEquals(listOf(0L, 30L, 60L, 90L, 120L).map(::at), dinner.times())
        assertTrue(dinner.offers(at(90)))
        assertFalse(dinner.offers(at(95)))
        assertFalse(dinner.offers(at(150)))
        assertFalse(dinner.offers(at(-30)))
    }

    @Test
    fun `a flexible service takes any time`() {
        assertTrue(dinner.copy(slotMode = "FLEXIBLE").offers(at(95)))
    }

    @Test
    fun `pace is counted within one interval`() {
        val arrivals = listOf(Arrival(at(30), 6), Arrival(at(45), 2), Arrival(at(60), 9))

        assertTrue(dinner.hasRoomFor(2, at(30), arrivals))
        assertFalse(dinner.hasRoomFor(3, at(30), arrivals))
        assertFalse(dinner.hasRoomFor(3, at(59), arrivals), "arriving late in the interval is still that interval")
        assertTrue(dinner.hasRoomFor(1, at(60), arrivals))
        assertTrue(dinner.copy(maxCoversPerInterval = null).hasRoomFor(100, at(30), arrivals))
    }

    @Test
    fun `a service without rooms named uses all of them`() {
        val terrace = UUID.randomUUID()

        assertTrue(dinner.uses(terrace))
        assertTrue(dinner.copy(areaIds = setOf(terrace)).uses(terrace))
        assertFalse(dinner.copy(areaIds = setOf(terrace)).uses(null))
    }
}
