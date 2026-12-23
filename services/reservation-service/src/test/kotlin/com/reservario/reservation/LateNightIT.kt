package com.reservario.reservation

import com.reservario.platform.core.error.DomainError
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A service that goes on past midnight, including the night on which the clocks go back. */
@Tag("integration")
class LateNightIT {
    private val clock = SettableClock(Instant.parse("2027-10-20T10:00:00Z"))
    private val world = ReservationWorld("late_night_it", clock)
    private val saturday = LocalDate.of(2027, 10, 30)
    private lateinit var restaurant: TestRestaurant

    // Ten in the evening in summer time, and half past two in the morning in winter time.
    private val opensAt = Instant.parse("2027-10-30T20:00:00Z")
    private val lastSeating = Instant.parse("2027-10-31T01:30:00Z")

    @BeforeEach
    fun seed() {
        world.clean()
        restaurant = TestRestaurant(world.jdbc, date = saturday).also { it.seed() }
        restaurant.addWindow("Noćni program", opensAt, lastSeating, slotIntervalMinutes = 30)
    }

    private fun offered(): List<Instant> =
        world
            .search(restaurant)
            .offers
            .map { it.seatingAt }
            .distinct()

    @Test
    fun `half past midnight is still that evening`() {
        val halfPastMidnight = Instant.parse("2027-10-30T22:30:00Z")
        assertTrue(halfPastMidnight in offered())

        val booked = world.book(restaurant, units = listOf(restaurant.unit("T1")), at = halfPastMidnight)

        assertEquals(saturday, booked.businessDate)
        assertFailsWith<DomainError.SlotTaken> {
            world.book(restaurant, units = listOf(restaurant.unit("T1")), at = halfPastMidnight.minus(Duration.ofHours(1)))
        }
    }

    @Test
    fun `the hour that happens twice is offered twice, and a table is kept for as long as it takes`() {
        val firstTime = Instant.parse("2027-10-31T00:30:00Z") // 02:30 in summer time
        val secondTime = Instant.parse("2027-10-31T01:30:00Z") // 02:30 again
        assertTrue(offered().containsAll(listOf(firstTime, secondTime)))

        val booked = world.book(restaurant, units = listOf(restaurant.unit("T1")), at = firstTime)

        assertEquals(Duration.ofMinutes(90), Duration.between(booked.seatingAt, booked.endsAt))
        assertFailsWith<DomainError.SlotTaken> {
            world.book(restaurant, units = listOf(restaurant.unit("T1")), at = secondTime)
        }
    }
}
