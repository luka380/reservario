package com.reservario.ordering.domain

import java.math.BigDecimal
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BillCalculatorTest {
    private val pdv20 = BigDecimal("20")
    private val pdv10 = BigDecimal("10")

    private fun line(
        name: String = "Pljeskavica",
        price: String = "600.00",
        quantity: String = "1",
        tax: BigDecimal = pdv20,
        status: LineStatus = LineStatus.ORDERED,
        modifiers: List<LineModifier> = emptyList(),
        id: UUID = UUID.randomUUID(),
    ) = OrderLine(
        id = id,
        menuItemId = UUID.randomUUID(),
        itemName = name,
        unitPrice = Money.of(price),
        taxPercent = tax,
        quantity = BigDecimal(quantity),
        status = status,
        modifiers = modifiers,
    )

    private fun whole(vararg lines: OrderLine) = lines.map { BilledLine(it, it.quantity, it.gross()) }

    private val first = UUID.randomUUID()
    private val second = UUID.randomUUID()
    private val third = UUID.randomUUID()

    private fun share(
        bill: UUID,
        line: OrderLine,
        quantity: String,
    ) = BillShare(bill, line.id, BigDecimal(quantity))

    @Test
    fun `a single item totals to its menu price`() {
        val totals = BillCalculator.totals(whole(line()))

        assertEquals(Money.of("600.00"), totals.total)
        assertEquals(Money.of("100.00"), totals.taxTotal, "PDV is inside the price, not on top")
        assertEquals(Money.of("500.00"), totals.subtotal)
    }

    @Test
    fun `subtotal and tax always add up to the total`() {
        val totals = BillCalculator.totals(whole(line(price = "600.00"), line(price = "330.00", tax = pdv10)))

        assertEquals(totals.total, totals.subtotal.add(totals.taxTotal))
    }

    @Test
    fun `quantity multiplies the line`() {
        val totals = BillCalculator.totals(whole(line(price = "600.00", quantity = "3")))

        assertEquals(Money.of("1800.00"), totals.total)
    }

    @Test
    fun `modifiers are charged with the item`() {
        val withCheese =
            line(
                price = "600.00",
                modifiers = listOf(LineModifier(UUID.randomUUID(), "Kajmak", Money.of("80.00"))),
            )

        assertEquals(Money.of("680.00"), BillCalculator.totals(whole(withCheese)).total)
    }

    @Test
    fun `a voided line is charged for nothing but is still on the bill`() {
        val voided = line(price = "600.00", status = LineStatus.VOID)

        val totals = BillCalculator.totals(whole(line(price = "600.00"), voided))

        assertEquals(Money.of("600.00"), totals.total)
    }

    @Test
    fun `different tax rates are each extracted at their own rate`() {
        // 600.00 at 20% contains 100.00; 330.00 at 10% contains 30.00.
        val totals = BillCalculator.totals(whole(line(price = "600.00"), line(price = "330.00", tax = pdv10)))

        assertEquals(Money.of("930.00"), totals.total)
        assertEquals(Money.of("130.00"), totals.taxTotal)
    }

    @Test
    fun `a percentage discount reduces the total`() {
        val totals =
            BillCalculator.totals(
                whole(line(price = "1000.00")),
                discounts = listOf(Discount(DiscountKind.PERCENT, BigDecimal("10"), "Stalni gost")),
            )

        assertEquals(Money.of("100.00"), totals.discountTotal)
        assertEquals(Money.of("900.00"), totals.total)
    }

    @Test
    fun `tax is recomputed on what is actually charged, not scaled`() {
        val totals =
            BillCalculator.totals(
                whole(line(price = "1200.00")),
                discounts = listOf(Discount(DiscountKind.PERCENT, BigDecimal("50"), "Pola cene")),
            )

        // 600.00 is charged, and 100.00 of that is PDV — the tax on what the guest pays.
        assertEquals(Money.of("600.00"), totals.total)
        assertEquals(Money.of("100.00"), totals.taxTotal)
        assertEquals(totals.total, totals.subtotal.add(totals.taxTotal))
    }

    @Test
    fun `a discount on one line leaves the others alone`() {
        val discounted = line(price = "600.00")
        val other = line(price = "600.00")

        val totals =
            BillCalculator.totals(
                BillAllocator
                    .allocate(
                        lines = listOf(discounted, other),
                        shares = listOf(share(first, discounted, "1"), share(first, other, "1")),
                        discounts = listOf(Discount(DiscountKind.AMOUNT, Money.of("100.00"), "Greška u kuhinji", discounted.id)),
                    ).getValue(first),
            )

        assertEquals(Money.of("1100.00"), totals.total)
        assertEquals(Money.of("100.00"), totals.discountTotal)
    }

    @Test
    fun `a discount can never exceed the bill`() {
        val totals =
            BillCalculator.totals(
                whole(line(price = "600.00")),
                discounts = listOf(Discount(DiscountKind.AMOUNT, Money.of("5000.00"), "Prevelik popust")),
            )

        assertEquals(Money.ZERO, totals.total)
        assertTrue(totals.total.signum() >= 0, "a bill can be free but never negative")
    }

    @Test
    fun `a service charge is added on top of what is charged`() {
        val totals =
            BillCalculator.totals(whole(line(price = "1000.00")), serviceChargePercent = BigDecimal("10"))

        assertEquals(Money.of("100.00"), totals.serviceCharge)
        assertEquals(Money.of("1100.00"), totals.total)
    }

    @Test
    fun `a share of a line is charged proportionally`() {
        val bottle = line(name = "Vino", price = "2400.00", quantity = "1")

        val halves = BillAllocator.allocate(listOf(bottle), listOf(share(first, bottle, "0.5"), share(second, bottle, "0.5")), emptyList())

        assertEquals(Money.of("1200.00"), BillCalculator.totals(halves.getValue(first)).total, "half a shared bottle")
        assertEquals(Money.of("1200.00"), BillCalculator.totals(halves.getValue(second)).total)
    }

    @Test
    fun `three thirds of a dish cost what the dish costs`() {
        val dish = line(price = "100.00")
        val shares = listOf(share(first, dish, "0.333334"), share(second, dish, "0.333333"), share(third, dish, "0.333333"))

        val gross =
            BillAllocator
                .allocate(listOf(dish), shares, emptyList())
                .values
                .flatten()
                .map { it.gross }

        assertEquals(Money.of("100.00"), gross.reduce(BigDecimal::add))
    }

    @Test
    fun `an amount off a line that is on two bills is taken off once`() {
        val dish = line(price = "600.00")
        val off = Discount(DiscountKind.AMOUNT, Money.of("100.00"), "Hladno", dish.id)

        val divided = BillAllocator.allocate(listOf(dish), listOf(share(first, dish, "0.5"), share(second, dish, "0.5")), listOf(off))

        assertEquals(listOf(Money.of("50.00"), Money.of("50.00")), divided.values.map { it.single().discount })
    }

    @Test
    fun `what no bill has claimed yet is not charged to the ones that have`() {
        val beers = line(price = "200.00", quantity = "3")

        val claimed = BillAllocator.allocate(listOf(beers), listOf(share(first, beers, "2")), emptyList())

        assertEquals(Money.of("400.00"), claimed.getValue(first).single().gross)
    }

    @Test
    fun `an empty bill is free rather than an error`() {
        val totals = BillCalculator.totals(emptyList())

        assertEquals(Money.ZERO, totals.total)
        assertEquals(Money.ZERO, totals.taxTotal)
    }

    @Test
    fun `a divided table owes what it owed whole, whatever is taken off or added`() {
        val agreements = listOf("0", "3.5", "10", "33", "100").flatMap { off -> listOf("0", "7", "12.5").map { off to it } }
        listOf("0.01", "99.99", "3080.00", "1234.57").forEach { price ->
            agreements.forEach { (off, service) -> (2..7).forEach { ways -> dividesExactly(price, ways, off, service) } }
        }
    }

    private fun dividesExactly(
        price: String,
        ways: Int,
        percentOff: String,
        service: String,
    ) {
        val discounts =
            listOf(BigDecimal(percentOff)).filter { it.signum() > 0 }.map { Discount(DiscountKind.PERCENT, it, "Stalni gosti") }
        val dish = line(price = price)
        val whole = BillCalculator.totals(whole(dish), discounts, BigDecimal(service))
        val parts = Money.divide(dish.gross(), ways).map { BillContents(listOf(BilledLine(dish, BigDecimal.ONE, it)), discounts) }

        val totals = BillCalculator.totals(parts, BigDecimal(service)).map { it.total }

        val asked = "$price in $ways, less $percentOff%, plus $service%: $totals"
        assertEquals(whole.total, totals.reduce(BigDecimal::add), asked)
        assertTrue(totals.max().subtract(totals.min()) <= BigDecimal("0.01"), asked)
    }
}
