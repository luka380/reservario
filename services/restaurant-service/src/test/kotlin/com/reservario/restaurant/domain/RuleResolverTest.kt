package com.reservario.restaurant.domain

import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleResolverTest {
    private val regularPlan = UUID.randomUUID()
    private val holidayPlan = UUID.randomUUID()

    private val monday = LocalDate.of(2026, 9, 7)
    private val tuesday = LocalDate.of(2026, 9, 8)
    private val sunday = LocalDate.of(2026, 9, 13)
    private val newYearsEve = LocalDate.of(2026, 12, 31)

    private fun rule(
        id: UUID = UUID.randomUUID(),
        plan: UUID = regularPlan,
        planName: String = "Redovni",
        planPriority: Int = 0,
        planActiveFrom: LocalDate? = null,
        planActiveTo: LocalDate? = null,
        recurrence: Recurrence,
        weekdayMask: Int? = null,
        specificDate: LocalDate? = null,
        rangeFrom: LocalDate? = null,
        rangeTo: LocalDate? = null,
        priority: Int = 0,
        closed: Boolean = false,
    ) = RuleSpec(
        id = id,
        planId = plan,
        planName = planName,
        planPriority = planPriority,
        planActiveFrom = planActiveFrom,
        planActiveTo = planActiveTo,
        recurrence = recurrence,
        weekdayMask = weekdayMask,
        specificDate = specificDate,
        rangeFrom = rangeFrom,
        rangeTo = rangeTo,
        priority = priority,
        isClosed = closed,
        windows = listOf(WindowSpec(UUID.randomUUID(), "Večera", LocalTime.of(18, 0), LocalTime.of(23, 0))),
    )

    private val everyDay = rule(recurrence = Recurrence.DAILY)
    private val weekdaysOnly = rule(recurrence = Recurrence.WEEKLY, weekdayMask = 0b0011111) // Mon–Fri

    @Test
    fun `a daily rule applies to any date`() {
        assertEquals(everyDay.id, RuleResolver.resolve(sunday, listOf(everyDay))?.id)
    }

    @Test
    fun `a weekly rule applies only on its weekdays`() {
        assertEquals(weekdaysOnly.id, RuleResolver.resolve(monday, listOf(weekdaysOnly))?.id)
        assertNull(RuleResolver.resolve(sunday, listOf(weekdaysOnly)))
    }

    @Test
    fun `a weekly rule beats a daily one because it is more specific`() {
        assertEquals(weekdaysOnly.id, RuleResolver.resolve(monday, listOf(everyDay, weekdaysOnly))?.id)
    }

    @Test
    fun `a specific date beats the weekly pattern on that date only`() {
        val newYear = rule(recurrence = Recurrence.DATE, specificDate = newYearsEve)

        assertEquals(newYear.id, RuleResolver.resolve(newYearsEve, listOf(everyDay, weekdaysOnly, newYear))?.id)
        // 30 December is untouched by it.
        assertEquals(weekdaysOnly.id, RuleResolver.resolve(newYearsEve.minusDays(1), listOf(everyDay, weekdaysOnly, newYear))?.id)
    }

    @Test
    fun `a date range beats the weekly pattern inside it and not outside`() {
        val summer =
            rule(
                recurrence = Recurrence.DATE_RANGE,
                rangeFrom = LocalDate.of(2026, 7, 1),
                rangeTo = LocalDate.of(2026, 8, 31),
            )

        assertEquals(summer.id, RuleResolver.resolve(LocalDate.of(2026, 7, 15), listOf(weekdaysOnly, summer))?.id)
        assertEquals(weekdaysOnly.id, RuleResolver.resolve(monday, listOf(weekdaysOnly, summer))?.id)
    }

    @Test
    fun `a specific date beats a date range`() {
        val summer =
            rule(
                recurrence = Recurrence.DATE_RANGE,
                rangeFrom = LocalDate.of(2026, 7, 1),
                rangeTo = LocalDate.of(2026, 8, 31),
            )
        val closedForRepairs = rule(recurrence = Recurrence.DATE, specificDate = LocalDate.of(2026, 7, 15), closed = true)

        val winner = RuleResolver.resolve(LocalDate.of(2026, 7, 15), listOf(summer, closedForRepairs))

        assertEquals(closedForRepairs.id, winner?.id)
        assertTrue(winner!!.isClosed)
    }

    @Test
    fun `a higher-priority plan beats a more specific rule in a lower one`() {
        val takeover =
            rule(
                plan = holidayPlan,
                planName = "Privatna zabava",
                planPriority = 10,
                recurrence = Recurrence.DAILY,
                closed = true,
            )

        val winner = RuleResolver.resolve(newYearsEve, listOf(rule(recurrence = Recurrence.DATE, specificDate = newYearsEve), takeover))

        assertEquals(takeover.id, winner?.id, "plan priority is the outer ordering, above rule specificity")
    }

    @Test
    fun `rule priority breaks ties within one plan`() {
        val quiet = rule(recurrence = Recurrence.WEEKLY, weekdayMask = 0b0011111, priority = 1)
        val busy = rule(recurrence = Recurrence.WEEKLY, weekdayMask = 0b0011111, priority = 5)

        assertEquals(busy.id, RuleResolver.resolve(monday, listOf(quiet, busy))?.id)
    }

    @Test
    fun `two equally ranked rules always resolve the same way`() {
        val a = rule(id = UUID.fromString("00000000-0000-0000-0000-00000000000a"), recurrence = Recurrence.DAILY)
        val b = rule(id = UUID.fromString("00000000-0000-0000-0000-00000000000b"), recurrence = Recurrence.DAILY)

        // Order of the input must not change the answer, or next Tuesday would be unexplainable.
        assertEquals(RuleResolver.resolve(tuesday, listOf(a, b))?.id, RuleResolver.resolve(tuesday, listOf(b, a))?.id)
        assertEquals(a.id, RuleResolver.resolve(tuesday, listOf(b, a))?.id)
    }

    @Test
    fun `a plan that has not started yet does not apply`() {
        val future = rule(recurrence = Recurrence.DAILY, planActiveFrom = LocalDate.of(2027, 1, 1))

        assertNull(RuleResolver.resolve(monday, listOf(future)))
    }

    @Test
    fun `a plan that has ended does not apply`() {
        val past = rule(recurrence = Recurrence.DAILY, planActiveTo = LocalDate.of(2026, 1, 1))

        assertNull(RuleResolver.resolve(monday, listOf(past)))
    }

    @Test
    fun `a plan applies on the boundaries of its window`() {
        val bounded =
            rule(recurrence = Recurrence.DAILY, planActiveFrom = monday, planActiveTo = tuesday)

        assertEquals(bounded.id, RuleResolver.resolve(monday, listOf(bounded))?.id)
        assertEquals(bounded.id, RuleResolver.resolve(tuesday, listOf(bounded))?.id)
        assertNull(RuleResolver.resolve(tuesday.plusDays(1), listOf(bounded)))
    }

    @Test
    fun `a date nobody scheduled is closed rather than open`() {
        assertNull(RuleResolver.resolve(sunday, listOf(weekdaysOnly)))
    }

    @Test
    fun `candidates explain the decision strongest first`() {
        val newYear = rule(recurrence = Recurrence.DATE, specificDate = newYearsEve)

        val candidates = RuleResolver.candidates(newYearsEve, listOf(everyDay, newYear))

        assertEquals(2, candidates.size)
        assertEquals(newYear.id, candidates.first().id)
    }
}
