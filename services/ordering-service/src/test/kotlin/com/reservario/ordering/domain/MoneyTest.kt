package com.reservario.ordering.domain

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MoneyTest {
    @Test
    fun `tax is extracted from a price that already contains it`() {
        // A 600 RSD dish on a menu with PDV 20% contains 100 RSD of tax, not 120.
        assertEquals(Money.of("100.00"), Money.taxWithin(Money.of("600.00"), BigDecimal("20")))
    }

    @Test
    fun `a zero rate contains no tax`() {
        assertEquals(Money.ZERO, Money.taxWithin(Money.of("600.00"), BigDecimal.ZERO))
    }

    @Test
    fun `the reduced rate is extracted correctly`() {
        // 10% inside 110.00 is 10.00.
        assertEquals(Money.of("10.00"), Money.taxWithin(Money.of("110.00"), BigDecimal("10")))
    }

    @Test
    fun `an even split adds back up to the original`() {
        val parts = Money.divide(Money.of("100.00"), 3)

        assertEquals(3, parts.size)
        assertEquals(Money.of("100.00"), parts.fold(BigDecimal.ZERO, BigDecimal::add))
    }

    @Test
    fun `the odd minor unit goes somewhere rather than being lost`() {
        val parts = Money.divide(Money.of("100.00"), 3)

        assertEquals(listOf(Money.of("33.34"), Money.of("33.33"), Money.of("33.33")), parts)
    }

    @Test
    fun `splitting the same amount twice gives the same answer`() {
        assertEquals(Money.divide(Money.of("4860.05"), 7), Money.divide(Money.of("4860.05"), 7))
    }

    @Test
    fun `a split that divides evenly has no remainder to place`() {
        assertEquals(listOf(Money.of("50.00"), Money.of("50.00")), Money.divide(Money.of("100.00"), 2))
    }

    @Test
    fun `apportioning across weights sums back to the amount`() {
        val weights = listOf(Money.of("300.00"), Money.of("450.00"), Money.of("250.01"))

        val parts = Money.apportion(Money.of("100.00"), weights)

        assertEquals(Money.of("100.00"), parts.fold(BigDecimal.ZERO, BigDecimal::add))
        assertEquals(3, parts.size)
    }

    @Test
    fun `apportioning follows the weights`() {
        val parts = Money.apportion(Money.of("100.00"), listOf(Money.of("750.00"), Money.of("250.00")))

        assertEquals(listOf(Money.of("75.00"), Money.of("25.00")), parts)
    }

    @Test
    fun `apportioning nothing across nothing does not divide by zero`() {
        assertTrue(Money.apportion(Money.of("10.00"), listOf(Money.ZERO, Money.ZERO)).all { it.signum() == 0 })
    }

    @Test
    fun `minor units round-trip`() {
        assertEquals(486_000L, Money.toMinor(Money.of("4860.00")))
        assertEquals(Money.of("4860.00"), Money.ofMinor(486_000L))
    }
}
