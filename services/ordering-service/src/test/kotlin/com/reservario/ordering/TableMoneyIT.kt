package com.reservario.ordering

import com.reservario.ordering.application.NewLine
import com.reservario.ordering.application.NoteChange
import com.reservario.ordering.domain.Discount
import com.reservario.ordering.domain.DiscountKind
import com.reservario.ordering.domain.Money
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.DayTakings
import com.reservario.ordering.infrastructure.House
import com.reservario.platform.core.error.DomainError
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Discounts, corrections, part payments and splits, where a mistake costs the house or the guest. */
@Tag("integration")
class TableMoneyIT {
    private val till = Till("table_money_it")
    private val orders = till.orders
    private val bills = till.bills
    private lateinit var table: UUID

    private val waiter get() = till.token("SERVER")
    private val manager get() = till.token("MANAGER")

    @BeforeEach
    fun seed() {
        till.reset()
        table = till.open()
    }

    private fun order(
        item: String,
        quantity: String = "1",
    ): UUID =
        orders
            .addLines(waiter, table, listOf(NewLine(till.menu.item(item), BigDecimal(quantity))))
            .allLines()
            .last()
            .id

    private fun bill(): BillRow = bills.billsFor(waiter, table).single()

    private fun percent(
        value: String,
        line: UUID? = null,
    ) = Discount(DiscountKind.PERCENT, BigDecimal(value), "Stalni gost", line)

    private fun amount(
        value: String,
        line: UUID? = null,
    ) = Discount(DiscountKind.AMOUNT, BigDecimal(value), "Čekali su dugo", line)

    private fun List<BillRow>.together(): BigDecimal = fold(Money.ZERO) { sum, bill -> sum.add(bill.totals.total) }

    // ---- splitting ---------------------------------------------------------

    @Test
    fun `however many ways a table is split, the bills come to what it owes`() {
        order("Šopska salata")
        order("Vino 0.75")
        order("Pljeskavica")
        val owed = bill().totals.total

        listOf(3, 6, 7, 11, 50).forEach { ways ->
            assertEquals(owed, bills.split(waiter, table, "EVENLY", ways, emptyList()).together(), "$ways ways")
        }
    }

    @Test
    fun `an even split asks nobody for much more than anybody else`() {
        order("Pljeskavica")

        val totals = bills.split(waiter, table, "EVENLY", 7, emptyList()).map { it.totals.total }

        assertTrue(totals.max().subtract(totals.min()) <= BigDecimal("0.01"), "$totals")
    }

    /** Three equal shares came to 1,236.40, 1,227.40 and 1,216.20. */
    @Test
    fun `shares of a whole dinner differ by a cent at most, whatever is on it`() {
        till.jdbc.sql("UPDATE menu_item_price SET amount = amount + 0.37").update()
        listOf("Šopska salata", "Vino 0.75", "Pljeskavica", "Šopska salata", "Pljeskavica").forEach { order(it) }
        bills.setServiceCharge(manager, till.menu.restaurantId, BigDecimal("7.5"))
        bills.applyDiscount(
            manager,
            table,
            bill().id,
            percent(
                "15",
                orders
                    .get(table)
                    .allLines()
                    .first()
                    .id,
            ),
        )
        val owed = bill().totals.total

        (2..12).forEach { ways ->
            val totals = bills.split(waiter, table, "EVENLY", ways, emptyList()).map { it.totals.total }
            assertTrue(totals.max().subtract(totals.min()) <= BigDecimal("0.01"), "$ways ways: $totals")
            assertTrue(totals.reduce(BigDecimal::add).subtract(owed).abs() <= BigDecimal("0.01").multiply(BigDecimal(ways)), "$ways ways")
        }
    }

    @Test
    fun `a split can be undone`() {
        order("Pljeskavica")
        order("Vino 0.75")
        val owed = bill().totals.total
        bills.split(waiter, table, "EVENLY", 3, emptyList())

        val whole = bills.split(waiter, table, "TOGETHER", 0, emptyList())

        assertEquals(owed, whole.single().totals.total)
    }

    @Test
    fun `a discount given before the bill is divided is still given after`() {
        order("Pljeskavica")
        order("Vino 0.75")
        val boss = manager
        bills.applyDiscount(boss, table, bill().id, amount("100.00"))
        bills.applyDiscount(boss, table, bill().id, percent("10"))
        val owed = bill().totals.total

        val divided = bills.split(waiter, table, "EVENLY", 3, emptyList())

        assertEquals(owed, divided.together())
        assertEquals(
            Money.of("100.00"),
            divided
                .flatMap { it.discounts }
                .filter { it.kind == DiscountKind.AMOUNT }
                .map { it.value }
                .reduce(BigDecimal::add),
        )
        assertEquals(setOf(boss.subject), divided.flatMap { it.discounts }.map { it.authorizedBy }.toSet(), "the waiter only divided it")

        val again = bills.split(waiter, table, "EVENLY", 2, emptyList())
        assertEquals(owed, again.together())
        val one = bills.split(waiter, table, "TOGETHER", 0, emptyList()).single()
        assertEquals(owed, one.totals.total)
        assertEquals(setOf("100.00", "10.00"), one.discounts.map { it.value.toPlainString() }.toSet())
    }

    @Test
    fun `a discount only some of the bills have is not spread over the others`() {
        order("Pljeskavica")
        val first = bills.split(waiter, table, "EVENLY", 2, emptyList()).first()
        bills.applyDiscount(manager, table, first.id, percent("10"))

        // Whose would it be on one bill? Nobody could say, so it asks.
        assertFailsWith<DomainError.Conflict> { bills.split(waiter, table, "TOGETHER", 0, emptyList()) }
    }

    // ---- discounts ---------------------------------------------------------

    @Test
    fun `a discount on one dish follows it when the bill is split`() {
        val wine = order("Vino 0.75")
        order("Pljeskavica")
        bills.applyDiscount(manager, table, bill().id, amount("400.00", wine))
        val owed = bill().totals.total

        val divided = bills.split(waiter, table, "EVENLY", 2, emptyList())

        assertEquals(Money.of("2600.00"), owed)
        assertEquals(owed, divided.together())
    }

    @Test
    fun `a discount given by mistake is taken back, and both are on the record`() {
        order("Pljeskavica")
        val discount = bills.applyDiscount(manager, table, bill().id, percent("50")).discounts.single()

        assertFailsWith<DomainError.PermissionDenied> { bills.removeDiscount(waiter, table, discount.id) }
        val after = bills.removeDiscount(manager, table, discount.id).single()

        assertEquals(Money.of("600.00"), after.totals.total)
        assertTrue(after.discounts.isEmpty())
        assertTrue(till.published().containsAll(listOf("discount.applied", "discount.removed")))
        assertFailsWith<DomainError.NotFound> { bills.removeDiscount(manager, table, discount.id) }
    }

    @Test
    fun `a discount cannot be for more than there is, or for no reason`() {
        val dish = order("Pljeskavica")
        order("Vino 0.75")
        val bill = bill().id

        assertFailsWith<DomainError.Invalid> { bills.applyDiscount(manager, table, bill, amount("3000.01")) }
        assertFailsWith<DomainError.Invalid> { bills.applyDiscount(manager, table, bill, amount("600.01", dish)) }
        assertFailsWith<DomainError.Invalid> { bills.applyDiscount(manager, table, bill, percent("100.5")) }
        assertFailsWith<DomainError.Invalid> { bills.applyDiscount(manager, table, bill, percent("-5")) }
        assertFailsWith<DomainError.Invalid> {
            bills.applyDiscount(manager, table, bill, Discount(DiscountKind.PERCENT, BigDecimal.TEN, " "))
        }
        assertEquals(Money.of("3000.00"), bill().totals.total)
    }

    @Test
    fun `a discount cannot take a bill below what has been paid on it`() {
        order("Pljeskavica")
        bills.takePayment(waiter, bill().id, "CARD", BigDecimal("400.00"), null, null)

        assertFailsWith<DomainError.Conflict> { bills.applyDiscount(manager, table, bill().id, percent("50")) }

        assertEquals(Money.of("600.00"), bill().totals.total)
    }

    // ---- payment -----------------------------------------------------------

    @Test
    fun `nobody is charged more than they owe`() {
        order("Pljeskavica")

        assertFailsWith<DomainError.Invalid> {
            bills.takePayment(waiter, bill().id, "CARD", BigDecimal("600.01"), null, null)
        }
        assertFailsWith<DomainError.Invalid> {
            bills.takePayment(waiter, bill().id, "CASH", BigDecimal("600.00"), BigDecimal("500.00"), null)
        }
        assertEquals(Money.of("600.00"), bill().outstanding())
    }

    @Test
    fun `two halves settle a bill, by whatever they are paid`() {
        order("Pljeskavica")
        bills.takePayment(waiter, bill().id, "CARD", BigDecimal("300.00"), null, "auth-1")
        val settled = bills.takePayment(waiter, bill().id, "CASH", BigDecimal("300.00"), BigDecimal("500.00"), null)

        assertEquals("SETTLED", settled.status)
        assertEquals(Money.of("200.00"), settled.payments.last().changeGiven)
        assertTrue("bill.settled" in till.published())
    }

    /** Two waiters, one card terminal each, the same bill. */
    @Test
    fun `a bill paid at two tills at once is paid once`() {
        order("Pljeskavica")
        val bill = bill().id

        val results = atOnce(8) { bills.takePayment(waiter, bill, "CARD", BigDecimal("600.00"), null, null) }

        assertEquals(1, results.count { it.isSuccess })
        assertTrue(results.mapNotNull { it.exceptionOrNull() }.all { it is DomainError.Conflict }, "$results")
        assertEquals(Money.of("600.00"), bills.billsFor(waiter, table).single().paid())
    }

    @Test
    fun `a round ordered from several tills at once is all billed, once`() {
        atOnce(8) {
            order("Pljeskavica")
            bills.billsFor(waiter, table)
        }.forEach { it.getOrThrow() }

        assertEquals(Money.of("4800.00"), bill().totals.total)
    }

    @Test
    fun `one bill printed at several tills has one receipt number`() {
        order("Pljeskavica")
        val bill = bill()
        bills.takePayment(waiter, bill.id, "CARD", bill.totals.total, null, null)

        val numbers = atOnce(8) { till.receipts.issue(waiter, bill.id).number }.map { it.getOrThrow() }

        assertEquals(1, numbers.toSet().size)
    }

    @Test
    fun `a hundred tills print a hundred receipts with no number missing`() {
        val paid =
            (1..100).map { index ->
                val id = till.open("T$index")
                orders.addLines(waiter, id, listOf(NewLine(till.menu.item("Pljeskavica"), BigDecimal.ONE)))
                val bill = bills.billsFor(waiter, id).single()
                bills.takePayment(waiter, bill.id, "CARD", bill.totals.total, null, null)
                bill.id
            }

        val next = AtomicInteger()
        val numbers = atOnce(100) { till.receipts.issue(waiter, paid[next.getAndIncrement()]).number }.map { it.getOrThrow() }

        assertEquals((1..100).toList(), numbers.map { it.substringAfterLast('-').toInt() }.sorted())
    }

    // ---- corrections -------------------------------------------------------

    @Test
    fun `changing how many were ordered changes the bill`() {
        val beer = order("Pljeskavica", "3")
        assertEquals(Money.of("1800.00"), bill().totals.total)

        orders.updateLine(waiter, table, beer, BigDecimal("2"))
        assertEquals(Money.of("1200.00"), bill().totals.total)

        orders.updateLine(waiter, table, beer, BigDecimal("5"))
        assertEquals(Money.of("3000.00"), bill().totals.total)
        assertTrue("order.line.changed" in till.published())
    }

    @Test
    fun `a note can be left alone, changed and cleared`() {
        val dish = order("Pljeskavica")

        fun note() =
            orders
                .get(table)
                .allLines()
                .single()
                .note

        orders.updateLine(waiter, table, dish, null, NoteChange.To("bez luka"))
        orders.updateLine(waiter, table, dish, BigDecimal("2"))
        assertEquals("bez luka", note())

        orders.updateLine(waiter, table, dish, null, NoteChange.To(null))
        assertNull(note())
    }

    @Test
    fun `a dish the kitchen is already making is not quietly changed`() {
        val dish = order("Pljeskavica")
        orders.fireCourse(waiter, table, 1)

        assertFailsWith<DomainError.Conflict> { orders.updateLine(waiter, table, dish, BigDecimal("2")) }
        assertFailsWith<DomainError.Invalid> { order("Pljeskavica", "0") }
        assertFailsWith<DomainError.Invalid> { order("Pljeskavica", "1000") }
    }

    @Test
    fun `what somebody has paid towards is not voided or changed under them`() {
        val dish = order("Pljeskavica", "2")
        bills.takePayment(waiter, bill().id, "CARD", BigDecimal("600.00"), null, null)

        assertFailsWith<DomainError.Conflict> { orders.voidLine(manager, table, dish, "Vraćeno") }
        assertFailsWith<DomainError.Conflict> { orders.updateLine(waiter, table, dish, BigDecimal.ONE) }
    }

    // ---- tables ------------------------------------------------------------

    @Test
    fun `the floor sees who is waiting to pay`() {
        assertTrue(orders.setBillRequested(waiter, table, true).billRequested)
        assertTrue(
            till.sessions
                .openSessions(till.menu.restaurantId)
                .single()
                .billRequested,
        )
        assertFalse(orders.setBillRequested(waiter, table, false).billRequested)
        assertFailsWith<DomainError.PermissionDenied> { orders.setBillRequested(till.token("HOST"), table, true) }
    }

    // ---- giving money back -------------------------------------------------

    @Test
    fun `a payment taken the wrong way is given back and taken again`() {
        order("Pljeskavica")
        val wrong = bills.takePayment(waiter, bill().id, "CASH", BigDecimal("600.00"), null, null)
        assertEquals("SETTLED", wrong.status)
        val payment = wrong.payments.single().id

        assertFailsWith<DomainError.PermissionDenied> { bills.refund(waiter, payment, null, "Pogrešno") }
        assertFailsWith<DomainError.Invalid> { bills.refund(manager, payment, null, " ") }
        assertFailsWith<DomainError.Invalid> { bills.refund(manager, payment, BigDecimal("600.01"), "Pogrešno") }
        val back = bills.refund(manager, payment, null, "Pogrešan način")

        assertEquals("OPEN", back.status)
        assertEquals(Money.of("600.00"), back.outstanding())
        assertFailsWith<DomainError.Conflict> { bills.refund(manager, payment, null, "Još jednom") }
        assertEquals("SETTLED", bills.takePayment(waiter, back.id, "CARD", BigDecimal("600.00"), null, null).status)
        assertTrue("payment.refunded" in till.published())
    }

    @Test
    fun `money given back after the receipt leaves the receipt alone and the day's takings lower`() {
        order("Pljeskavica")
        val paid = bills.takePayment(waiter, bill().id, "CARD", BigDecimal("600.00"), null, null)
        val receipt = till.receipts.issue(waiter, paid.id)
        bills.closeSession(waiter, table)

        val after = bills.refund(manager, paid.payments.single().id, BigDecimal("150.00"), "Hladno jelo")

        assertEquals("SETTLED", after.status)
        assertEquals(Money.ZERO, after.outstanding())
        assertEquals(receipt.document, till.receipts.receipt(waiter, paid.id).document)
        val today = LocalDate.now(ZoneId.of("Europe/Belgrade"))
        val takings = till.reports.takings(manager, till.menu.restaurantId, today, today)
        assertEquals(Money.of("450.00"), takings.days.single().revenue)
        val listed = till.receipts.issuedOn(waiter, till.menu.restaurantId, today).single()
        assertEquals(receipt.number to Money.of("150.00"), listed.number to listed.refunded)
        assertEquals(listOf("T12"), listed.tables)
        assertFailsWith<DomainError.PermissionDenied> { till.receipts.issuedOn(till.token("HOST"), till.menu.restaurantId, today) }
    }

    @Test
    fun `two managers cannot give the same money back`() {
        order("Pljeskavica")
        val payment =
            bills
                .takePayment(waiter, bill().id, "CASH", BigDecimal("300.00"), null, null)
                .payments
                .single()
                .id

        val results = atOnce(4) { bills.refund(manager, payment, null, "Greška") }

        assertEquals(1, results.count { it.isSuccess }, "$results")
    }

    // ---- the house ---------------------------------------------------------

    @Test
    fun `a service charge is added to bills still open and left off those already paid`() {
        order("Pljeskavica")
        val paid = bill()
        bills.takePayment(waiter, paid.id, "CARD", paid.totals.total, null, null)

        assertFailsWith<DomainError.PermissionDenied> { bills.setServiceCharge(waiter, till.menu.restaurantId, BigDecimal.TEN) }
        assertFailsWith<DomainError.Invalid> { bills.setServiceCharge(manager, till.menu.restaurantId, BigDecimal("31")) }
        bills.setServiceCharge(manager, till.menu.restaurantId, BigDecimal.TEN)
        order("Pljeskavica")

        val totals = bills.billsFor(waiter, table).associate { it.status to it.totals.total }
        assertEquals(mapOf("SETTLED" to Money.of("600.00"), "OPEN" to Money.of("660.00")), totals)
    }

    @Test
    fun `a receipt says whose it is, in their money and their time`() {
        till.houses.save(
            House(
                till.menu.restaurantId,
                "Trattoria Trst",
                ZoneId.of("Europe/Rome"),
                "EUR",
                "Via Roma 1",
                "Trst",
                taxNumber = "IT01234567890",
            ),
        )
        table = till.open("T1")
        order("Pljeskavica")
        val bill = bill()
        bills.takePayment(waiter, bill.id, "CASH", bill.totals.total, BigDecimal("1000.00"), null)

        val document = till.json.readTree(till.receipts.issue(waiter, bill.id).document)

        assertEquals("Trattoria Trst", document.path("restaurant").path("name").asString())
        assertEquals("IT01234567890", document.path("restaurant").path("taxNumber").asString())
        assertEquals("EUR", document.path("currency").asString())
        assertEquals("Europe/Rome", document.path("timezone").asString())
        assertEquals(
            "400.00",
            document
                .path("payments")
                .first()
                .path("change")
                .asString(),
        )
    }

    @Test
    fun `the owner sees what was taken, how and for what`() {
        order("Pljeskavica", "2")
        order("Vino 0.75")
        val bill = bill()
        bills.takePayment(waiter, bill.id, "CARD", BigDecimal("600.00"), null, null)
        bills.takePayment(waiter, bill.id, "CASH", BigDecimal("3000.00"), null, null)
        val today = LocalDate.now(ZoneId.of("Europe/Belgrade"))

        till.open("T13", guests = 5) // They have not paid yet, so they are not in it.

        val takings = till.reports.takings(manager, till.menu.restaurantId, today.minusDays(6), today)

        assertEquals(7, takings.days.size, "a quiet day is still a day")
        assertEquals(DayTakings(today, 1, 3, Money.of("3600.00")), takings.days.last())
        assertEquals(listOf("CASH" to Money.of("3000.00"), "CARD" to Money.of("600.00")), takings.methods.map { it.method to it.amount })
        assertEquals("Pljeskavica", takings.bestSellers.first().itemName)
        assertEquals(Money.of("1200.00"), takings.bestSellers.first().amount)
        assertFailsWith<DomainError.PermissionDenied> { till.reports.takings(waiter, till.menu.restaurantId, today, today) }
        assertFailsWith<DomainError.Invalid> { till.reports.takings(manager, till.menu.restaurantId, today, today.minusDays(1)) }
        assertFailsWith<DomainError.Invalid> { till.reports.takings(manager, till.menu.restaurantId, today.minusDays(92), today) }
    }

    /** Runs [action] on many threads that all start together. */
    private fun <T> atOnce(
        times: Int,
        action: () -> T,
    ): List<Result<T>> {
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(times.coerceAtMost(MAX_THREADS))
        try {
            val running =
                (1..times).map {
                    pool.submit<Result<T>> {
                        start.await()
                        runCatching(action)
                    }
                }
            start.countDown()
            return running.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private companion object {
        /** Below what the test database takes in connections. */
        const val MAX_THREADS = 50
    }
}
