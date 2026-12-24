package com.reservario.platform.core.time

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RestaurantClockTest {
    private val belgrade = RestaurantClock(ZoneId.of("Europe/Belgrade"))

    @Test
    fun `resolves a local opening time to an instant`() {
        val at = belgrade.at(LocalDate.of(2026, 9, 12), LocalTime.of(19, 0))

        assertEquals(Instant.parse("2026-09-12T17:00:00Z"), at) // CEST, UTC+2
    }

    @Test
    fun `a day that loses an hour to DST is 23 hours long`() {
        assertEquals(Duration.ofHours(23), belgrade.dayLength(LocalDate.of(2026, 3, 29)))
    }

    @Test
    fun `a day that gains an hour to DST is 25 hours long`() {
        assertEquals(Duration.ofHours(25), belgrade.dayLength(LocalDate.of(2026, 10, 25)))
    }

    @Test
    fun `a service window closing after midnight belongs to the opening business date`() {
        val window =
            belgrade.window(
                date = LocalDate.of(2026, 9, 12),
                opensAt = LocalTime.of(18, 0),
                closesAt = LocalTime.of(2, 0),
                crossesMidnight = true,
            )

        assertEquals(Instant.parse("2026-09-12T16:00:00Z"), window.start)
        assertEquals(Instant.parse("2026-09-13T00:00:00Z"), window.endExclusive)
    }

    @Test
    fun `the date of an instant uses the restaurant timezone not the jvm default`() {
        assertEquals(LocalDate.of(2026, 9, 12), belgrade.dateOf(Instant.parse("2026-09-12T21:30:00Z")))
    }

    @Test
    fun `an instant just after local midnight is on the next date`() {
        // 00:30 Belgrade on 13 September is 22:30 UTC on the 12th.
        assertEquals(LocalDate.of(2026, 9, 13), belgrade.dateOf(Instant.parse("2026-09-12T22:30:00Z")))
    }

    private fun open(
        opensAt: String,
        closesAt: String,
    ) = DayHours(Instant.parse(opensAt), Instant.parse(closesAt))

    private fun evening(
        instant: String,
        vararg hours: Pair<LocalDate, DayHours>,
    ) = belgrade.businessDateOf(Instant.parse(instant)) { mapOf(*hours)[it] ?: DayHours() }

    @Test
    fun `what is paid after midnight belongs to the evening, whether or not the kitchen has closed`() {
        val saturday = LocalDate.of(2026, 9, 12)
        val untilEleven = saturday to open("2026-09-12T10:00:00Z", "2026-09-12T21:00:00Z")

        assertEquals(saturday, evening("2026-09-12T22:20:00Z", untilEleven), "00:20")
        assertEquals(saturday, evening("2026-09-13T02:59:59Z"), "04:59, whatever the hours were")
        assertEquals(saturday.plusDays(1), evening("2026-09-13T03:00:00Z", untilEleven), "05:00")
    }

    @Test
    fun `a night that goes on past five is one night, and an early breakfast is a new day`() {
        val saturday = LocalDate.of(2026, 9, 12)
        val untilSeven = saturday to open("2026-09-12T20:00:00Z", "2026-09-13T05:00:00Z")
        val fromFour = saturday.plusDays(1) to open("2026-09-13T02:00:00Z", "2026-09-13T12:00:00Z")

        assertEquals(saturday, evening("2026-09-13T04:59:00Z", untilSeven))
        assertEquals(saturday.plusDays(1), evening("2026-09-13T05:00:00Z", untilSeven))
        assertEquals(saturday.plusDays(1), evening("2026-09-13T02:00:00Z", fromFour))
        assertEquals(saturday, evening("2026-09-13T02:00:00Z", untilSeven, fromFour), "they overlap, and last night is not over")
    }

    @Test
    fun `there is no last night before the first day a restaurant publishes`() {
        val opening = LocalDate.of(2026, 9, 13)
        val halfPastMidnight = Instant.parse("2026-09-12T22:30:00Z")

        assertEquals(opening, belgrade.businessDateOf(halfPastMidnight) { date -> DayHours().takeIf { date >= opening } })
    }

    @Test
    fun `the nights on which the clocks change are one evening each`() {
        val spring = LocalDate.of(2026, 3, 28)
        val autumn = LocalDate.of(2026, 10, 24)

        assertEquals(Instant.parse("2026-03-29T03:00:00Z"), belgrade.startOfBusiness(spring.plusDays(1)) { DayHours() })
        assertEquals(spring, evening("2026-03-29T02:59:00Z"))
        // Half past two happens twice, and both are still Saturday.
        assertEquals(autumn, evening("2026-10-25T00:30:00Z"))
        assertEquals(autumn, evening("2026-10-25T01:30:00Z"))
        assertEquals(autumn.plusDays(1), evening("2026-10-25T04:00:00Z"))
    }

    @Test
    fun `generates fixed slots up to the last seating`() {
        val date = LocalDate.of(2026, 9, 12)
        val window = belgrade.window(date, LocalTime.of(18, 0), LocalTime.of(23, 0), crossesMidnight = false)

        val slots = belgrade.slots(window, intervalMinutes = 30, lastSeating = belgrade.at(date, LocalTime.of(21, 30)))

        assertEquals(8, slots.size)
        assertEquals(Instant.parse("2026-09-12T16:00:00Z"), slots.first())
        assertEquals(Instant.parse("2026-09-12T19:30:00Z"), slots.last())
    }

    @Test
    fun `generates flexible five minute slots`() {
        val date = LocalDate.of(2026, 9, 12)
        val window = belgrade.window(date, LocalTime.of(18, 0), LocalTime.of(19, 0), crossesMidnight = false)

        val slots = belgrade.slots(window, intervalMinutes = 5, lastSeating = belgrade.at(date, LocalTime.of(18, 55)))

        assertEquals(12, slots.size)
    }

    @Test
    fun `rejects a non-positive slot interval`() {
        val window = belgrade.window(LocalDate.of(2026, 9, 12), LocalTime.of(18, 0), LocalTime.of(23, 0), false)

        assertFailsWith<IllegalArgumentException> {
            belgrade.slots(window, intervalMinutes = 0, lastSeating = window.endExclusive)
        }
    }

    @Test
    fun `ranges that touch do not overlap`() {
        val a = InstantRange(Instant.parse("2026-09-12T17:00:00Z"), Instant.parse("2026-09-12T18:45:00Z"))
        val b = InstantRange(Instant.parse("2026-09-12T18:45:00Z"), Instant.parse("2026-09-12T20:30:00Z"))

        assertFalse(a.overlaps(b))
        assertFalse(b.overlaps(a))
    }

    @Test
    fun `ranges that share a minute do overlap`() {
        val a = InstantRange(Instant.parse("2026-09-12T17:00:00Z"), Instant.parse("2026-09-12T18:45:00Z"))
        val b = InstantRange(Instant.parse("2026-09-12T18:44:00Z"), Instant.parse("2026-09-12T20:30:00Z"))

        assertTrue(a.overlaps(b))
        assertTrue(b.overlaps(a))
    }

    @Test
    fun `a range must move forward`() {
        assertFailsWith<IllegalArgumentException> {
            InstantRange(Instant.parse("2026-09-12T20:00:00Z"), Instant.parse("2026-09-12T19:00:00Z"))
        }
    }
}
