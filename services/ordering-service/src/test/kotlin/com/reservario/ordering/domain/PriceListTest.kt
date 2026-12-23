package com.reservario.ordering.domain

import com.reservario.platform.core.error.DomainError
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PriceListTest {
    private val wednesday = LocalDate.of(2027, 3, 10)

    private fun list(
        name: String = "Cenovnik",
        priority: Int = 0,
        days: Int? = null,
        from: String? = null,
        to: String? = null,
    ) = PriceList(
        UUID.randomUUID(),
        name,
        priority,
        weekdayMask = days,
        startsAt = from?.let(LocalTime::parse),
        endsAt = to?.let(LocalTime::parse),
    )

    @Test
    fun `a list with no limits is always in force`() {
        assertTrue(list().isInForce(wednesday.atTime(3, 0)))
        assertFalse(list().copy(status = "ARCHIVED").isInForce(wednesday.atTime(3, 0)))
    }

    @Test
    fun `hours begin on the minute and end before it`() {
        val lunch = list(from = "12:00", to = "16:00")

        assertFalse(lunch.isInForce(wednesday.atTime(11, 59)))
        assertTrue(lunch.isInForce(wednesday.atTime(12, 0)))
        assertFalse(lunch.isInForce(wednesday.atTime(16, 0)))
    }

    /** Monday is bit one, so Wednesday is 4. */
    @Test
    fun `after midnight it is still the evening before`() {
        val late = list(days = 4, from = "22:00", to = "02:00")

        assertTrue(late.isInForce(wednesday.atTime(23, 0)))
        assertTrue(late.isInForce(wednesday.plusDays(1).atTime(1, 0)))
        assertFalse(late.isInForce(wednesday.atTime(1, 0)), "that was Tuesday's evening")
        assertFalse(late.isInForce(wednesday.plusDays(1).atTime(23, 0)))
    }

    @Test
    fun `dates include the last day`() {
        val season = list().copy(activeFrom = wednesday, activeTo = wednesday.plusDays(1))

        assertFalse(season.isInForce(wednesday.minusDays(1).atTime(23, 59)))
        assertTrue(season.isInForce(wednesday.plusDays(1).atTime(23, 59)))
        assertFalse(season.isInForce(wednesday.plusDays(2).atStartOfDay()))
    }

    @Test
    fun `the higher priority comes first`() {
        val usual = list("Redovne")
        val happy = list("Srećni sat", priority = 5)

        assertEquals(listOf(happy, usual), PriceList.inForce(listOf(usual, happy), wednesday.atTime(12, 0)))
    }

    @Test
    fun `the next change is the nearest of its hours, or midnight`() {
        val lunch = list(from = "12:00", to = "16:00")

        assertEquals(wednesday.atTime(12, 0), lunch.nextBoundary(wednesday.atTime(9, 0)))
        assertEquals(wednesday.atTime(16, 0), lunch.nextBoundary(wednesday.atTime(12, 0)))
        assertEquals(wednesday.plusDays(1).atStartOfDay(), lunch.nextBoundary(wednesday.atTime(17, 0)))
    }

    @Test
    fun `half an interval, no days or no name is refused`() {
        listOf(list(from = "12:00"), list(from = "12:00", to = "12:00"), list(days = 0), list(name = " ")).forEach {
            assertFailsWith<DomainError.Invalid> { it.validate() }
        }
    }
}
