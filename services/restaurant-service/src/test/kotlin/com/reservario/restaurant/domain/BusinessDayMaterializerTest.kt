package com.reservario.restaurant.domain

import com.reservario.platform.core.time.RestaurantClock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BusinessDayMaterializerTest {
    private val belgrade = RestaurantClock(ZoneId.of("Europe/Belgrade"))
    private val materializer = BusinessDayMaterializer(belgrade)

    private val date = LocalDate.of(2026, 9, 12)

    private fun window(
        name: String = "Večera",
        opens: LocalTime = LocalTime.of(18, 0),
        closes: LocalTime = LocalTime.of(23, 0),
        crossesMidnight: Boolean = false,
        lastSeatingOffset: Int = 60,
        order: Int = 0,
    ) = WindowSpec(
        id = UUID.randomUUID(),
        name = name,
        opensAt = opens,
        closesAt = closes,
        crossesMidnight = crossesMidnight,
        lastSeatingMinutesBeforeClose = lastSeatingOffset,
        displayOrder = order,
    )

    private fun rule(
        closed: Boolean = false,
        windows: List<WindowSpec> = listOf(window()),
    ) = RuleSpec(
        id = UUID.randomUUID(),
        planId = UUID.randomUUID(),
        planName = "Redovni",
        planPriority = 0,
        recurrence = Recurrence.DAILY,
        isClosed = closed,
        windows = windows,
    )

    @Test
    fun `resolves opening hours to absolute instants`() {
        val day = materializer.materialize(date, rule())

        val resolved = day.windows.single()
        assertEquals(DayStatus.OPEN, day.status)
        assertEquals(Instant.parse("2026-09-12T16:00:00Z"), resolved.opensAt) // 18:00 CEST
        assertEquals(Instant.parse("2026-09-12T21:00:00Z"), resolved.closesAt)
    }

    @Test
    fun `the last seating precedes closing by the configured offset`() {
        val day = materializer.materialize(date, rule())

        val resolved = day.windows.single()
        assertEquals(Duration.ofMinutes(60), Duration.between(resolved.lastSeatingAt, resolved.closesAt))
    }

    @Test
    fun `a window closing after midnight belongs to the opening date`() {
        val day = materializer.materialize(date, rule(windows = listOf(window(closes = LocalTime.of(2, 0), crossesMidnight = true))))

        val resolved = day.windows.single()
        assertEquals(Instant.parse("2026-09-13T00:00:00Z"), resolved.closesAt) // 02:00 CEST next morning
        assertTrue(resolved.closesAt.isAfter(resolved.opensAt))
    }

    @Test
    fun `a day on the spring-forward boundary still resolves correctly`() {
        // 29 March 2026: Belgrade jumps 02:00 to 03:00, so the day is 23 hours long.
        val dstDay = LocalDate.of(2026, 3, 29)

        val day = materializer.materialize(dstDay, rule())

        val resolved = day.windows.single()
        assertEquals(Instant.parse("2026-03-29T16:00:00Z"), resolved.opensAt) // 18:00 CEST, UTC+2
        assertEquals(Duration.ofHours(5), Duration.between(resolved.opensAt, resolved.closesAt))
    }

    @Test
    fun `a closed rule produces a closed day with no windows`() {
        val day = materializer.materialize(date, rule(closed = true))

        assertEquals(DayStatus.CLOSED, day.status)
        assertTrue(day.windows.isEmpty())
    }

    @Test
    fun `a date no rule covers is closed`() {
        val day = materializer.materialize(date, null)

        assertEquals(DayStatus.CLOSED, day.status)
        assertNull(day.resolvedRuleId)
        assertTrue(day.windows.isEmpty())
    }

    @Test
    fun `an open rule with no windows is still a closed day`() {
        val day = materializer.materialize(date, rule(windows = emptyList()))

        // Nobody could book it, so calling it open would only mislead.
        assertEquals(DayStatus.CLOSED, day.status)
    }

    @Test
    fun `windows come back in display order`() {
        val lunch = window(name = "Ručak", opens = LocalTime.of(12, 0), closes = LocalTime.of(16, 0), order = 0)
        val dinner = window(name = "Večera", order = 1)

        val day = materializer.materialize(date, rule(windows = listOf(dinner, lunch)))

        assertEquals(listOf("Ručak", "Večera"), day.windows.map { it.name })
    }

    @Test
    fun `a last seating offset longer than the service is clamped to opening`() {
        val day = materializer.materialize(date, rule(windows = listOf(window(lastSeatingOffset = 600))))

        val resolved = day.windows.single()
        assertEquals(resolved.opensAt, resolved.lastSeatingAt)
        assertTrue(!resolved.lastSeatingAt.isBefore(resolved.opensAt), "the window must stay valid")
    }

    @Test
    fun `the resolution records which plan and recurrence won`() {
        val day = materializer.materialize(date, rule())

        assertTrue(day.resolvedFrom.contains("Redovni"))
        assertTrue(day.resolvedFrom.contains("DAILY"))
    }

    @Test
    fun `a restaurant in another timezone resolves to different instants`() {
        val reykjavik = BusinessDayMaterializer(RestaurantClock(ZoneId.of("Atlantic/Reykjavik")))

        val day = reykjavik.materialize(date, rule())

        // Iceland keeps UTC all year, so 18:00 local is 18:00Z.
        assertEquals(Instant.parse("2026-09-12T18:00:00Z"), day.windows.single().opensAt)
    }
}
