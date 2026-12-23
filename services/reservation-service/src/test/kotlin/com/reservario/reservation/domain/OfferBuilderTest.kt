package com.reservario.reservation.domain

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OfferBuilderTest {
    private val mainHall = UUID.randomUUID()
    private val terrace = UUID.randomUUID()

    private fun unit(
        tableLabel: String,
        seats: Int,
        seatsMin: Int = 1,
        unitLabel: String = "whole",
        area: UUID = mainHall,
        areaName: String = "Sala",
        combinable: Boolean = true,
    ) = BookableUnit(
        unitId = UUID.randomUUID(),
        tableId = UUID.randomUUID(),
        tableLabel = tableLabel,
        unitLabel = unitLabel,
        areaId = area,
        areaName = areaName,
        seats = seats,
        tableSeatsMin = seatsMin,
        combinable = combinable,
    )

    @Test
    fun `a couple is offered the smallest table that fits`() {
        val twoTop = unit("T1", seats = 2)
        val fourTop = unit("T2", seats = 4)
        val eightTop = unit("T3", seats = 8)

        val offers = OfferBuilder.offersFor(2, listOf(eightTop, fourTop, twoTop), emptyList())

        assertEquals("T1", offers.first().label, "a party of two must not take the eight-top")
        assertEquals(listOf("T1", "T2", "T3"), offers.map { it.label })
    }

    @Test
    fun `a table too small is never offered`() {
        val offers = OfferBuilder.offersFor(6, listOf(unit("T1", seats = 2), unit("T2", seats = 4)), emptyList())

        assertTrue(offers.isEmpty())
    }

    @Test
    fun `a table with a minimum party size is not offered to a smaller party`() {
        val bigRound = unit("T10", seats = 10, seatsMin = 6)

        assertTrue(OfferBuilder.offersFor(2, listOf(bigRound), emptyList()).isEmpty())
        assertEquals(1, OfferBuilder.offersFor(6, listOf(bigRound), emptyList()).size)
    }

    @Test
    fun `a party of nine is offered a pre-approved merge`() {
        val t5 = unit("T5", seats = 4)
        val t6 = unit("T6", seats = 4)
        val combination =
            BookableCombination(
                id = UUID.randomUUID(),
                label = "T5+T6",
                unitIds = listOf(t5.unitId, t6.unitId),
                seatsMin = 5,
                seatsMax = 10,
                autoAssignable = true,
            )

        val offers = OfferBuilder.offersFor(9, listOf(t5, t6), listOf(combination))

        assertEquals(1, offers.size)
        assertEquals("T5+T6", offers.single().label)
        assertTrue(offers.single().requiresMerge)
        assertEquals(2, offers.single().unitIds.size)
    }

    @Test
    fun `a single table is preferred over a merge that would also fit`() {
        val sixTop = unit("T9", seats = 6)
        val t5 = unit("T5", seats = 4)
        val t6 = unit("T6", seats = 4)
        val combination =
            BookableCombination(UUID.randomUUID(), "T5+T6", listOf(t5.unitId, t6.unitId), 5, 10, true)

        val offers = OfferBuilder.offersFor(6, listOf(sixTop, t5, t6), listOf(combination))

        assertEquals("T9", offers.first().label, "moving two tables together is work; avoid it when one fits")
        assertTrue(offers.any { it.requiresMerge })
    }

    @Test
    fun `a merge whose tables are already taken is not offered`() {
        val t5 = unit("T5", seats = 4)
        val t6 = unit("T6", seats = 4)
        val combination =
            BookableCombination(UUID.randomUUID(), "T5+T6", listOf(t5.unitId, t6.unitId), 5, 10, true)

        // T6 is busy, so only T5 is in the available list.
        val offers = OfferBuilder.offersFor(9, listOf(t5), listOf(combination))

        assertTrue(offers.isEmpty())
    }

    @Test
    fun `a combination the manager excluded from auto-assignment is not offered`() {
        val t5 = unit("T5", seats = 4)
        val t6 = unit("T6", seats = 4)
        val manualOnly =
            BookableCombination(UUID.randomUUID(), "T5+T6", listOf(t5.unitId, t6.unitId), 5, 10, autoAssignable = false)

        assertTrue(OfferBuilder.offersFor(9, listOf(t5, t6), listOf(manualOnly)).isEmpty())
    }

    @Test
    fun `half of a divided table is labelled so a guest knows what they are getting`() {
        val half = unit("T20", seats = 6, unitLabel = "A")

        val offers = OfferBuilder.offersFor(4, listOf(half), emptyList())

        assertEquals("T20/A", offers.single().label)
    }

    @Test
    fun `a preferred area floats to the top without hiding the rest`() {
        val inside = unit("T1", seats = 4, area = mainHall, areaName = "Sala")
        val outside = unit("T8", seats = 4, area = terrace, areaName = "Bašta")

        val offers = OfferBuilder.offersFor(4, listOf(inside, outside), emptyList(), preferredAreaId = terrace)

        assertEquals("T8", offers.first().label)
        assertEquals(2, offers.size, "a table in the wrong room still beats no table")
    }

    @Test
    fun `the number of offers is capped`() {
        val many = (1..50).map { unit("T$it", seats = 4) }

        assertTrue(OfferBuilder.offersFor(2, many, emptyList()).size <= 20)
    }

    @Test
    fun `staff can put tables together when nothing else is big enough`() {
        val room =
            listOf(
                unit("T1", seats = 2),
                unit("T2", seats = 4),
                unit("T3", seats = 6),
                unit("T4", seats = 8),
                unit("B1", seats = 6, area = terrace, areaName = "Bašta"),
                unit("B2", seats = 8, area = terrace, areaName = "Bašta", combinable = false),
            )

        val offers = OfferBuilder.offersFor(10, room, emptyList(), forStaff = true)

        assertEquals(listOf("T1+T4"), offers.map { it.label }, "two tables of one room, and no more seats than needed")
        assertTrue(offers.single().requiresMerge)
        assertEquals(listOf("T2+T3+T4"), OfferBuilder.offersFor(17, room, emptyList(), forStaff = true).map { it.label })
        assertTrue(OfferBuilder.offersFor(21, room, emptyList(), forStaff = true).isEmpty())
        assertTrue(OfferBuilder.offersFor(10, room, emptyList()).isEmpty(), "a guest is offered only what a manager approved")
    }

    @Test
    fun `staff are offered the joins kept for them`() {
        val tables = listOf(unit("T5", seats = 4), unit("T6", seats = 4))
        val byHand = BookableCombination(UUID.randomUUID(), "T5+T6", tables.map { it.unitId }, 5, 9, autoAssignable = false)

        assertEquals(listOf("T5+T6"), OfferBuilder.offersFor(9, tables, listOf(byHand), forStaff = true).map { it.label })
    }
}
