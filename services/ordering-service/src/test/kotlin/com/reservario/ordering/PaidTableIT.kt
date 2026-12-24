package com.reservario.ordering

import com.reservario.ordering.application.ItemAssignment
import com.reservario.ordering.application.NewLine
import com.reservario.ordering.domain.Discount
import com.reservario.ordering.domain.DiscountKind
import com.reservario.ordering.domain.LineStatus
import com.reservario.ordering.domain.Money
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.platform.core.error.DomainError
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.math.BigDecimal
import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Whatever happened at the table, what a guest is shown is what they pay, and then everybody can go home. */
@Tag("integration")
class PaidTableIT {
    private val till = Till("paid_table_it")
    private val bills = till.bills
    private lateinit var table: UUID

    private val waiter get() = till.token("SERVER")
    private val manager get() = till.token("MANAGER")

    @BeforeEach
    fun seed() {
        till.reset()
        table = till.open()
    }

    private fun shown(): List<BillRow> = bills.billsFor(waiter, table)

    private fun List<BillRow>.together(): BigDecimal = fold(Money.ZERO) { sum, bill -> sum.add(bill.totals.total) }

    private fun serviceCharge(percent: String) = bills.setServiceCharge(manager, till.menu.restaurantId, BigDecimal(percent))

    private fun order(
        item: String,
        quantity: String = "1",
    ) = till.orders.addLines(waiter, table, listOf(NewLine(till.menu.item(item), BigDecimal(quantity))))

    private fun pay(
        bill: BillRow,
        amount: BigDecimal = bill.outstanding(),
    ) = bills.takePayment(waiter, bill.id, "CARD", amount, null, null)

    @Test
    fun `a paid table with a service charge closes and gets its receipt`() {
        serviceCharge("10")
        order("Pljeskavica")
        val bill = pay(shown().single())

        assertEquals("SETTLED", shown().single().status)
        assertEquals("660.00", till.document(bill.id)["total"])
        assertEquals("CLOSED", bills.closeSession(waiter, table).status)
    }

    @Test
    fun `paying one part of a divided bill does not move the others`() {
        listOf("12.5" to 7, "15" to 7, "10" to 3).forEach { (percent, ways) ->
            table = till.open()
            serviceCharge(percent)
            till.menu.changePrice("Pljeskavica", "232.99")
            order("Pljeskavica")
            val whole = shown().together()
            val parts = bills.split(waiter, table, "EVENLY", ways, emptyList())

            assertEquals(whole, parts.together())
            val taken = parts.reversed().map { pay(it).payments.single().amount }.reversed()

            assertEquals(parts.map { it.totals.total }, taken)
            assertEquals("CLOSED", bills.closeSession(waiter, table).status)
        }
    }

    @Test
    fun `ten euros are not ten dinars`() {
        order("Pljeskavica")
        val bill = shown().single()

        assertFailsWith<DomainError.Invalid> {
            bills.takePayment(waiter, bill.id, "CASH", Money.of("10"), null, null, currency = "EUR")
        }
        assertEquals(bill.totals.total, shown().single().outstanding())

        val payment = bills.takePayment(waiter, bill.id, "CASH", Money.of("10"), null, null, currency = "RSD").payments.single()
        assertFailsWith<DomainError.Invalid> { bills.refund(manager, payment.id, null, "Greška", currency = "EUR") }
    }

    @Test
    fun `a discount down to what has been paid settles the bill`() {
        order("Pljeskavica")
        pay(shown().single(), Money.of("500.00"))

        val bill = bills.applyDiscount(manager, table, shown().single().id, Discount(DiscountKind.AMOUNT, Money.of("100"), "Hladno"))

        assertEquals("SETTLED", bill.status)
    }

    @Test
    fun `a new service charge is not added to what a table has begun to pay`() {
        serviceCharge("10")
        order("Pljeskavica", "2")
        val parts = bills.split(waiter, table, "EVENLY", 2, emptyList())
        pay(parts.first())

        serviceCharge("0")

        assertEquals(parts.map { it.totals.total }, shown().map { it.totals.total })
    }

    @Test
    fun `a dish shared with somebody who has paid is not discounted under them`() {
        order("Vino 0.75")
        val (first, second) = bills.split(waiter, table, "EVENLY", 2, emptyList())
        pay(first)
        val wine = Discount(DiscountKind.PERCENT, BigDecimal.TEN, "Zapušač", first.lines.single().orderLineId)

        val refused = runCatching { bills.applyDiscount(manager, table, second.id, wine) }.exceptionOrNull()

        assertTrue(refused is DomainError.Conflict, "$refused")
    }

    @Test
    fun `a voided dish is not on the bill or the receipt`() {
        order("Vino 0.75")
        order("Pljeskavica")
        shown()
        val wine =
            till.sessions
                .require(table)
                .allLines()
                .first { it.itemName == "Vino 0.75" }
        till.orders.voidLine(manager, table, wine.id, "Pogrešan sto")

        val bill = pay(shown().single())

        assertEquals(1, bill.lines.size)
        assertEquals(1, till.document(bill.id).list("lines").size)
    }

    @Test
    fun `money given back before the receipt is not on it`() {
        order("Pljeskavica")
        val wrong = pay(shown().single()).payments.single()
        bills.refund(manager, wrong.id, null, "Pogrešna kartica")
        val bill = pay(shown().single())

        val payments = till.document(bill.id).list("payments")

        assertEquals(listOf("600.00"), payments.map { it["amount"] })
    }

    /** Tables made up at random. A failure names the seed, and the same seed is the same evening. */
    @Test
    fun `every evening adds up`() {
        repeat(EVENINGS) { number ->
            seed()
            runCatching { Evening(Random(number)).play() }.onFailure { throw AssertionError("evening $number: ${it.message}", it) }
        }
    }

    private inner class Evening(
        private val random: Random,
    ) {
        private val menu = listOf("Pljeskavica", "Šopska salata", "Vino 0.75")

        fun play() {
            serviceCharge(listOf("0", "7.5", "10", "12.5", "15").random(random))
            menu.forEach { till.menu.changePrice(it, money(1, 300_000)) }
            repeat(random.nextInt(1, 6)) { orderSomething() }
            if (random.nextBoolean()) discountSomething()
            divide()
            repeat(random.nextInt(4, 30)) { something() }
            while (shown().any { it.outstanding().signum() > 0 }) payAll()
            goHome()
        }

        private fun money(
            from: Long,
            to: Long,
        ) = Money.ofMinor(random.nextLong(from, to)).toPlainString()

        private fun orderSomething() = order(menu.random(random), listOf("1", "2", "3", "0.5", "1.75").random(random))

        private fun divide() {
            val whole = shown().together()
            val ways = random.nextInt(1, 21)
            val lines = till.sessions.require(table).allLines()
            val parts =
                when {
                    ways == 1 -> bills.split(waiter, table, "TOGETHER", 1, emptyList())
                    random.nextBoolean() -> bills.split(waiter, table, "EVENLY", ways, emptyList())
                    else -> bills.split(waiter, table, "BY_ITEM", 0, lines.map { ItemAssignment(random.nextInt(ways), it.id, it.quantity) })
                }
            assertEquals(whole, parts.together(), "the parts and the whole")
        }

        private fun something() {
            when (random.nextInt(10)) {
                0 -> orderSomething()
                1 -> discountSomething()
                2 -> stopDiscount()
                3 -> voidSomething()
                4 -> giveBack()
                else -> payment()
            }
            shown().forEach(::addsUp)
        }

        private fun addsUp(bill: BillRow) {
            val totals = bill.totals
            val lines = bill.lines.fold(Money.ZERO) { sum, line -> sum.add(assertNotNull(line.gross)) }
            assertEquals(totals.total, lines.subtract(totals.discountTotal).add(totals.serviceCharge), "the lines of $bill")
            assertEquals(totals.total, totals.subtotal.add(totals.taxTotal).add(totals.serviceCharge), "the tax of $bill")
            assertTrue(listOf(totals.total, totals.serviceCharge, totals.discountTotal, totals.taxTotal).all { it.signum() >= 0 }, "$bill")
            assertTrue(bill.paid() <= totals.total, "overpaid: $bill")
        }

        /** What a house may refuse is not what is being tested here, only what is left after it. */
        private fun attempt(action: () -> Unit) {
            try {
                action()
            } catch (_: DomainError) {
                shown()
            }
        }

        private fun discountSomething() {
            val bill = shown().filter { it.isOpen && it.lines.isNotEmpty() }.randomOrNull(random) ?: return
            val line = if (random.nextInt(3) == 0) bill.lines.random(random).orderLineId else null
            val discount =
                if (random.nextBoolean()) {
                    Discount(DiscountKind.PERCENT, BigDecimal(listOf("3.5", "10", "33", "100").random(random)), "Stalni gost", line)
                } else {
                    Discount(DiscountKind.AMOUNT, BigDecimal(money(1, 20_000)), "Čekali su", line)
                }
            attempt { bills.applyDiscount(manager, table, bill.id, discount) }
        }

        private fun stopDiscount() {
            val discount = shown().flatMap { it.discounts }.randomOrNull(random) ?: return
            attempt { bills.removeDiscount(manager, table, discount.id) }
        }

        private fun voidSomething() {
            val line =
                till.sessions
                    .require(table)
                    .allLines()
                    .filter { it.status != LineStatus.VOID }
                    .randomOrNull(random) ?: return
            attempt { till.orders.voidLine(manager, table, line.id, "Vraćeno") }
        }

        private fun giveBack() {
            val payment = shown().flatMap { it.payments }.filter { it.kept().signum() > 0 }.randomOrNull(random) ?: return
            val before = figures()
            val amount = Money.ofMinor(random.nextLong(1, Money.toMinor(payment.kept()) + 1))
            bills.refund(manager, payment.id, amount, "Pogrešna kartica")
            assertEquals(before, figures(), "a refund moved a bill")
        }

        private fun payment() {
            val bill = shown().filter { it.outstanding().signum() > 0 }.randomOrNull(random) ?: return
            val before = figures()
            val part = Money.ofMinor(random.nextLong(1, Money.toMinor(bill.outstanding()) + 1))
            pay(bill, if (random.nextInt(3) == 0) part else bill.outstanding())
            assertEquals(before, figures(), "a payment moved a bill")
        }

        private fun payAll() =
            shown()
                .filter {
                    it.outstanding().signum() > 0
                }.shuffled(random)
                .forEach { bill -> assertEquals(bill.totals.total, pay(bill).paid()) }

        private fun figures() = shown().map { it.id to it.totals.total }

        private fun goHome() {
            val last = shown()
            assertEquals("CLOSED", bills.closeSession(waiter, table).status)
            last.filter { it.totals.total.signum() > 0 }.forEach { bill ->
                val receipt = till.document(bill.id)
                val paid = receipt.list("payments").sumOf { BigDecimal(it["amount"].toString()) }
                assertEquals(bill.totals.total.toPlainString(), receipt["total"], "receipt of $bill")
                assertEquals(bill.totals.total, paid, "payments on the receipt of $bill")
            }
        }
    }

    /** The receipt as it was handed over. */
    private fun Till.document(billId: UUID): Map<*, *> = json.readValue(receipts.issue(waiter, billId).document, Map::class.java)

    private fun Map<*, *>.list(name: String): List<Map<*, *>> = (this[name] as List<*>).map { it as Map<*, *> }

    private companion object {
        const val EVENINGS = 30
    }
}
