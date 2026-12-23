package com.reservario.ordering

import com.reservario.ordering.application.BillingAppService
import com.reservario.ordering.application.ItemAssignment
import com.reservario.ordering.application.NewLine
import com.reservario.ordering.application.OrderAppService
import com.reservario.ordering.domain.DiscountKind
import com.reservario.ordering.domain.LineStatus
import com.reservario.ordering.domain.Money
import com.reservario.ordering.infrastructure.BillingRepository
import com.reservario.ordering.infrastructure.MenuRepository
import com.reservario.ordering.infrastructure.OrderingEventPublisher
import com.reservario.ordering.infrastructure.OrderingEvents
import com.reservario.ordering.infrastructure.Session
import com.reservario.ordering.infrastructure.SessionRepository
import com.reservario.ordering.infrastructure.SessionTable
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.platform.security.RestaurantScope
import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.math.BigDecimal
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@Tag("integration")
class PosIT {
    private val dataSource = Containers.migrated("pos_it", "classpath:db/shared", "classpath:db/migration")
    private val jdbc = JdbcClient.create(dataSource)
    private val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    private val clock = Clock.systemUTC()
    private val json = jacksonObjectMapper()

    private val catalog =
        PermissionCatalog { role ->
            when (role) {
                "MANAGER" -> {
                    setOf("*")
                }

                "SERVER" -> {
                    setOf("order:create", "order:modify", "payment:take", "receipt:issue", "bill:split")
                }

                else -> {
                    emptySet()
                }
            }
        }
    private val permissions = PermissionEvaluator(catalog)

    private val sessions = SessionRepository(jdbc)
    private val menuRepository = MenuRepository(jdbc)
    private val billing = BillingRepository(jdbc)
    private val events = OrderingEventPublisher(OrderingEvents(OutboxRepository(jdbc), clock))

    private val orders = OrderAppService(sessions, menuRepository, permissions, events, transactions, clock)
    private val bills =
        BillingAppService(billing, sessions, permissions, events, transactions, json, clock, "Europe/Belgrade")

    private lateinit var menu: TestMenu
    private lateinit var sessionId: UUID

    private fun token(role: String) =
        AccessToken(
            subject = UUID.randomUUID(),
            sessionId = UUID.randomUUID(),
            displayName = if (role == "MANAGER") "Jelena Ilić" else "Marko Petrović",
            scopes = listOf(RestaurantScope(menu.restaurantId, setOf(role))),
            permVersion = 1,
        )

    private val server get() = token("SERVER")
    private val manager get() = token("MANAGER")

    @BeforeEach
    fun seed() {
        TestMenu.truncate(jdbc)
        menu = TestMenu(jdbc).also { it.seed() }
        sessionId =
            orders
                .open(
                    restaurantId = menu.restaurantId,
                    reservationId = null,
                    tables = listOf(SessionTable(UUID.randomUUID(), "T12")),
                    guestCount = 3,
                    openedBy = UUID.randomUUID(),
                ).id
    }

    private fun order(
        item: String,
        quantity: String = "1",
        modifiers: List<UUID> = emptyList(),
        caller: AccessToken = server,
    ) = orders.addLines(
        caller,
        sessionId,
        listOf(NewLine(menu.item(item), BigDecimal(quantity), modifierOptionIds = modifiers)),
    )

    // ---- ordering ----------------------------------------------------------

    /**
     * The order a server takes *after* opening the till still has to be paid for.
     *
     * Lines were assigned to a bill only at the moment the first bill was created. A server
     * who opened the till and then took the order — which is the normal way round — got a
     * bill of zero that never caught up, and the table would have settled for nothing.
     */
    @Test
    fun `a line ordered after the bill was first opened still reaches it`() {
        // Opening the bill first is what makes this fail: it creates bill 1 while empty.
        assertEquals(
            Money.ZERO,
            bills
                .billsFor(server, sessionId)
                .single()
                .totals.total,
        )

        order("Šopska salata")

        val bill = bills.billsFor(server, sessionId).single()
        assertEquals(1, bill.lines.size, "the line must be claimed by the open bill")
        assertTrue(bill.totals.total > Money.ZERO, "and it must be charged for")
    }

    @Test
    fun `every ordered line ends up on exactly one bill`() {
        order("Šopska salata")
        bills.billsFor(server, sessionId)
        order("Pljeskavica", modifiers = listOf(menu.option("Kajmak")))
        order("Vino 0.75")

        val claimed = bills.billsFor(server, sessionId).flatMap { it.lines }.map { it.orderLineId }

        assertEquals(3, claimed.size)
        assertEquals(claimed.toSet().size, claimed.size, "no line may be claimed twice")
    }

    @Test
    fun `an order line records the price at the moment of ordering`() {
        val session = order("Pljeskavica")

        val line = session.allLines().single()
        assertEquals(Money.of("600.00"), line.unitPrice)
        assertEquals(BigDecimal("20.00"), line.taxPercent)
    }

    @Test
    fun `raising the price afterwards does not change what was ordered`() {
        order("Pljeskavica")

        menu.changePrice("Pljeskavica", "750.00")

        assertEquals(
            Money.of("600.00"),
            orders
                .get(sessionId)
                .allLines()
                .single()
                .unitPrice,
        )
        assertEquals(
            Money.of("600.00"),
            bills
                .billsFor(server, sessionId)
                .single()
                .totals.total,
        )
    }

    @Test
    fun `a new order after the price change pays the new price`() {
        order("Pljeskavica")
        menu.changePrice("Pljeskavica", "750.00")

        order("Pljeskavica")

        val prices =
            orders
                .get(sessionId)
                .allLines()
                .map { it.unitPrice }
                .sorted()
        assertEquals(listOf(Money.of("600.00"), Money.of("750.00")), prices)
    }

    @Test
    fun `an item taken off the menu cannot be ordered`() {
        menu.setAvailability("Pljeskavica", false)

        val failure = assertFailsWith<DomainError.Conflict> { order("Pljeskavica") }

        assertTrue(failure.message.contains("nije dostupno"))
    }

    @Test
    fun `modifiers are charged and recorded on the line`() {
        val session = order("Pljeskavica", modifiers = listOf(menu.option("Kajmak")))

        val line = session.allLines().single()
        assertEquals(listOf("Kajmak"), line.modifiers.map { it.name })
        assertEquals(Money.of("680.00"), line.gross())
    }

    @Test
    fun `a required choice must be made`() {
        menu.addRequiredGroup("Pljeskavica")

        val failure = assertFailsWith<DomainError.Invalid> { order("Pljeskavica") }

        assertTrue(failure.message.contains("Izaberite"))
    }

    @Test
    fun `more modifiers than the group allows are refused`() {
        // "Prilog" allows exactly one side; asking for both is a mistake the kitchen should
        // never have to resolve.
        menu.addRequiredGroup("Pljeskavica")

        val failure =
            assertFailsWith<DomainError.Invalid> {
                orders.addLines(
                    server,
                    sessionId,
                    listOf(
                        NewLine(
                            menu.item("Pljeskavica"),
                            BigDecimal.ONE,
                            modifierOptionIds = listOf(menu.option("Pomfrit"), menu.option("Salata")),
                        ),
                    ),
                )
            }

        assertTrue(failure.message.contains("najviše"), failure.message)
    }

    @Test
    fun `asking for the same extra twice counts once`() {
        // A modifier is a flag, not a quantity: "extra kajmak, extra kajmak" is still kajmak.
        val session =
            orders.addLines(
                server,
                sessionId,
                listOf(
                    NewLine(
                        menu.item("Pljeskavica"),
                        BigDecimal.ONE,
                        modifierOptionIds = listOf(menu.option("Kajmak"), menu.option("Kajmak")),
                    ),
                ),
            )

        assertEquals(
            1,
            session
                .allLines()
                .single()
                .modifiers.size,
        )
    }

    @Test
    fun `a course can be fired to the kitchen`() {
        order("Pljeskavica")

        val session = orders.fireCourse(server, sessionId, 1)

        assertEquals(LineStatus.FIRED, session.allLines().single().status)
    }

    // ---- voids -------------------------------------------------------------

    @Test
    fun `a server cannot void a line`() {
        val session = order("Pljeskavica")
        val lineId = session.allLines().single().id

        val failure =
            assertFailsWith<DomainError.PermissionDenied> { orders.voidLine(server, sessionId, lineId, "Greška") }

        assertTrue(failure.message.contains("order:void"))
    }

    @Test
    fun `a manager can void a line, and it stays on the record`() {
        val session = order("Pljeskavica")
        val lineId = session.allLines().single().id

        val voided = orders.voidLine(manager, sessionId, lineId, "Vraćeno u kuhinju")

        val line = voided.allLines().single()
        assertEquals(LineStatus.VOID, line.status)
        assertEquals("Vraćeno u kuhinju", line.voidReason)
        assertEquals(
            Money.ZERO,
            bills
                .billsFor(server, sessionId)
                .single()
                .totals.total,
        )
    }

    @Test
    fun `voiding without a reason is refused`() {
        val lineId = order("Pljeskavica").allLines().single().id

        assertFailsWith<DomainError.Invalid> { orders.voidLine(manager, sessionId, lineId, "  ") }
    }

    // ---- bills and splits --------------------------------------------------

    @Test
    fun `an unsplit table has one bill for everything`() {
        order("Pljeskavica")
        order("Šopska salata")

        val bill = bills.billsFor(server, sessionId).single()

        assertEquals(Money.of("930.00"), bill.totals.total)
        assertEquals(2, bill.lines.size)
    }

    @Test
    fun `an even three-way split adds back up to the whole bill`() {
        order("Pljeskavica")
        order("Šopska salata")
        val whole =
            bills
                .billsFor(server, sessionId)
                .single()
                .totals.total

        val split = bills.split(server, sessionId, "EVENLY", 3, emptyList())

        assertEquals(3, split.size)
        assertEquals(whole, split.fold(Money.ZERO) { running, bill -> running.add(bill.totals.total) })
    }

    @Test
    fun `a split by item puts each line where the table asked`() {
        val first = order("Pljeskavica").allLines().last().id
        val second = order("Šopska salata").allLines().last().id

        val split =
            bills.split(
                server,
                sessionId,
                "BY_ITEM",
                0,
                listOf(
                    ItemAssignment(1, first, BigDecimal.ONE),
                    ItemAssignment(2, second, BigDecimal.ONE),
                ),
            )

        assertEquals(2, split.size)
        assertEquals(Money.of("600.00"), split.first { it.billNo == 1 }.totals.total)
        assertEquals(Money.of("330.00"), split.first { it.billNo == 2 }.totals.total)
    }

    @Test
    fun `a split that leaves an item unpaid for is refused`() {
        val first = order("Pljeskavica").allLines().last().id
        order("Šopska salata")

        val failure =
            assertFailsWith<DomainError.Invalid> {
                bills.split(server, sessionId, "BY_ITEM", 0, listOf(ItemAssignment(1, first, BigDecimal.ONE)))
            }

        assertTrue(failure.message.contains("raspoređeno"))
    }

    @Test
    fun `a shared bottle can go half on each bill`() {
        val bottle = order("Vino 0.75").allLines().single().id

        val split =
            bills.split(
                server,
                sessionId,
                "BY_ITEM",
                0,
                listOf(
                    ItemAssignment(1, bottle, BigDecimal("0.5")),
                    ItemAssignment(2, bottle, BigDecimal("0.5")),
                ),
            )

        assertEquals(Money.of("1200.00"), split.first { it.billNo == 1 }.totals.total)
        assertEquals(Money.of("1200.00"), split.first { it.billNo == 2 }.totals.total)
    }

    @Test
    fun `a table cannot be re-split once somebody has paid`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()
        bills.takePayment(server, bill.id, "CASH", bill.totals.total, null, null)

        assertFailsWith<DomainError.Conflict> { bills.split(server, sessionId, "EVENLY", 2, emptyList()) }
    }

    // ---- discounts and payment ---------------------------------------------

    @Test
    fun `a server cannot give a discount`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()

        assertFailsWith<DomainError.PermissionDenied> {
            bills.applyDiscount(server, sessionId, bill.id, null, DiscountKind.PERCENT, BigDecimal("10"), "Stalni gost")
        }
    }

    @Test
    fun `a manager's discount reduces the bill and its tax`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()

        val discounted =
            bills.applyDiscount(manager, sessionId, bill.id, null, DiscountKind.PERCENT, BigDecimal("50"), "Pola cene")

        assertEquals(Money.of("300.00"), discounted.totals.total)
        assertEquals(Money.of("50.00"), discounted.totals.taxTotal)
        assertEquals(discounted.totals.total, discounted.totals.subtotal.add(discounted.totals.taxTotal))
    }

    /** Someone with the same role at a different restaurant. */
    private fun outsider(role: String) =
        AccessToken(
            subject = UUID.randomUUID(),
            sessionId = UUID.randomUUID(),
            displayName = "Neko drugi",
            scopes = listOf(RestaurantScope(UUID.randomUUID(), setOf(role))),
            permVersion = 1,
        )

    @Test
    fun `staff of another restaurant cannot read a table's bills`() {
        order("Pljeskavica")

        assertFailsWith<DomainError.PermissionDenied> { bills.billsFor(outsider("SERVER"), sessionId) }
    }

    @Test
    fun `staff of another restaurant cannot read a receipt`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()
        bills.takePayment(server, bill.id, "CASH", bill.totals.total, null, null)
        bills.issueReceipt(server, bill.id)

        assertFailsWith<DomainError.PermissionDenied> { bills.receipt(outsider("SERVER"), bill.id) }
        assertEquals(bill.id, bills.receipt(server, bill.id).billId)
    }

    @Test
    fun `a discount cannot reach a bill or a line on another table`() {
        order("Pljeskavica")
        val mine = bills.billsFor(server, sessionId).single()
        val otherSession =
            orders
                .open(menu.restaurantId, null, listOf(SessionTable(UUID.randomUUID(), "T13")), 2, UUID.randomUUID())
                .id
        orders.addLines(server, otherSession, listOf(NewLine(menu.item("Pljeskavica"), BigDecimal.ONE)))
        val theirs = bills.billsFor(server, otherSession).single()
        val ten = BigDecimal("10")

        assertFailsWith<DomainError.NotFound> {
            bills.applyDiscount(manager, sessionId, theirs.id, null, DiscountKind.PERCENT, ten, "Pogrešan račun")
        }
        assertFailsWith<DomainError.NotFound> {
            val line = theirs.lines.single().orderLineId
            bills.applyDiscount(manager, sessionId, mine.id, line, DiscountKind.PERCENT, ten, "Pogrešna stavka")
        }
        assertEquals(
            theirs.totals.total,
            bills
                .billsFor(server, otherSession)
                .single()
                .totals.total,
        )
    }

    @Test
    fun `a bill that is already paid cannot be discounted`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()
        bills.takePayment(server, bill.id, "CASH", bill.totals.total, null, null)

        assertFailsWith<DomainError.Conflict> {
            bills.applyDiscount(manager, sessionId, bill.id, null, DiscountKind.PERCENT, BigDecimal("10"), "Kasno")
        }
    }

    @Test
    fun `cash overpayment records the change`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()

        val paid = bills.takePayment(server, bill.id, "CASH", Money.of("600.00"), Money.of("1000.00"), null)

        assertEquals(Money.of("400.00"), paid.payments.single().changeGiven)
        assertEquals("SETTLED", paid.status)
    }

    @Test
    fun `a partly paid bill stays open`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()

        val paid = bills.takePayment(server, bill.id, "CARD", Money.of("200.00"), null, "auth-123")

        assertEquals("OPEN", paid.status)
        assertEquals(Money.of("400.00"), paid.outstanding())
    }

    @Test
    fun `paying an already settled bill is refused`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()
        bills.takePayment(server, bill.id, "CASH", bill.totals.total, null, null)

        assertFailsWith<DomainError.Conflict> {
            bills.takePayment(server, bill.id, "CASH", Money.of("100.00"), null, null)
        }
    }

    // ---- receipts ----------------------------------------------------------

    @Test
    fun `a receipt cannot be issued before the bill is paid`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()

        assertFailsWith<DomainError.Conflict> { bills.issueReceipt(server, bill.id) }
    }

    @Test
    fun `a settled bill produces a numbered receipt`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()
        bills.takePayment(server, bill.id, "CASH", bill.totals.total, null, null)

        val receipt = bills.issueReceipt(server, bill.id)

        assertTrue(receipt.number.endsWith("-000001"), "first receipt of the year: ${receipt.number}")
        val document = json.readTree(receipt.document)
        assertEquals("600.00", document.path("total").asString())
        assertEquals(
            "Pljeskavica",
            document
                .path("lines")
                .first()
                .path("name")
                .asString(),
        )
    }

    @Test
    fun `a reprint reproduces the receipt exactly`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()
        bills.takePayment(server, bill.id, "CASH", bill.totals.total, null, null)
        val original = bills.issueReceipt(server, bill.id)

        // Prices change, code changes; the receipt the guest was handed does not.
        menu.changePrice("Pljeskavica", "5000.00")
        val reprint = bills.reprint(manager, bill.id)

        assertEquals(original.document, reprint.document)
        assertEquals(original.number, reprint.number)
        assertEquals(1, reprint.reprintCount)
    }

    @Test
    fun `issuing twice returns the same receipt rather than a second number`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()
        bills.takePayment(server, bill.id, "CASH", bill.totals.total, null, null)

        val first = bills.issueReceipt(server, bill.id)
        val second = bills.issueReceipt(server, bill.id)

        assertEquals(first.number, second.number)
    }

    @Test
    fun `receipt numbers have no gaps when several tills settle at once`() {
        val tills = 12
        val billIds =
            (1..tills).map {
                val id =
                    orders
                        .open(
                            restaurantId = menu.restaurantId,
                            reservationId = null,
                            tables = listOf(SessionTable(UUID.randomUUID(), "T$it")),
                            guestCount = 2,
                            openedBy = UUID.randomUUID(),
                        ).id
                orders.addLines(server, id, listOf(NewLine(menu.item("Pljeskavica"), BigDecimal.ONE)))
                val bill = bills.billsFor(server, id).single()
                bills.takePayment(server, bill.id, "CASH", bill.totals.total, null, null)
                bill.id
            }

        val numbers = ConcurrentLinkedQueue<String>()
        val failures = ConcurrentLinkedQueue<Throwable>()
        val start = CountDownLatch(1)
        val done = CountDownLatch(tills)
        billIds.forEach { billId ->
            Thread {
                try {
                    start.await()
                    numbers += bills.issueReceipt(server, billId).number
                } catch (e: Throwable) {
                    failures += e
                } finally {
                    done.countDown()
                }
            }.start()
        }
        start.countDown()
        assertTrue(done.await(60, TimeUnit.SECONDS), "tills did not finish")

        assertTrue(failures.isEmpty(), "unexpected failures: ${failures.map { it.toString() }.take(2)}")
        val sequence = numbers.map { it.substringAfterLast('-').toInt() }.sorted()
        assertEquals((1..tills).toList(), sequence, "numbers must run 1..$tills with no gaps or repeats")
    }

    @Test
    fun `a table cannot be closed while a bill is unpaid`() {
        order("Pljeskavica")
        bills.billsFor(server, sessionId)

        assertFailsWith<DomainError.Conflict> { bills.closeSession(server, sessionId) }
    }

    @Test
    fun `a table closes once everything is paid`() {
        order("Pljeskavica")
        val bill = bills.billsFor(server, sessionId).single()
        bills.takePayment(server, bill.id, "CASH", bill.totals.total, null, null)

        assertEquals("CLOSED", bills.closeSession(server, sessionId).status)
    }

    /** A table opened by mistake has a bill for nothing, which can never be settled by paying it. */
    @Test
    fun `a table that ordered nothing can still be closed`() {
        bills.billsFor(server, sessionId)

        assertEquals("CLOSED", bills.closeSession(server, sessionId).status)
    }

    @Test
    fun `a table cannot be closed on an order nobody has billed yet`() {
        order("Pljeskavica")

        assertFailsWith<DomainError.Conflict> { bills.closeSession(server, sessionId) }
    }

    /**
     * One more coffee after the card has gone through.
     *
     * It used to join the bill that was already settled, where no payment could reach it, and
     * the table closed without anybody being charged for it.
     */
    @Test
    fun `a round ordered after paying goes on a bill of its own`() {
        order("Pljeskavica")
        val first = bills.billsFor(server, sessionId).single()
        bills.takePayment(server, first.id, "CASH", first.totals.total, null, null)

        order("Šopska salata")
        val second = bills.billsFor(server, sessionId).single { it.id != first.id }

        assertEquals("OPEN", second.status)
        assertTrue(second.outstanding() > Money.ZERO, "the new round must be payable")
        assertFailsWith<DomainError.Conflict> { bills.closeSession(server, sessionId) }

        bills.takePayment(server, second.id, "CASH", second.totals.total, null, null)
        assertEquals("CLOSED", bills.closeSession(server, sessionId).status)
    }

    // ---- limits and other restaurants ---------------------------------------

    @Test
    fun `a bill cannot be split more ways than a party could be`() {
        val line = order("Pljeskavica", quantity = "60").allLines().single().id

        assertFailsWith<DomainError.Invalid> { bills.split(server, sessionId, "EVENLY", 51, emptyList()) }
        assertFailsWith<DomainError.Invalid> {
            val each = (1..51).map { ItemAssignment(it, line, if (it == 51) BigDecimal("10") else BigDecimal.ONE) }
            bills.split(server, sessionId, "BY_ITEM", 0, each)
        }

        assertEquals(1, bills.billsFor(server, sessionId).size, "a refused split leaves the bill as it was")
    }

    /** Kajmak costs 80 at this restaurant; a line must not be able to carry a neighbour's price. */
    @Test
    fun `an extra from another item or another restaurant is refused`() {
        val neighbour = TestMenu(jdbc).also { it.seed() }

        assertFailsWith<DomainError.Invalid> { order("Pljeskavica", modifiers = listOf(neighbour.option("Kajmak"))) }
        assertFailsWith<DomainError.Invalid> { order("Vino 0.75", modifiers = listOf(menu.option("Kajmak"))) }
        assertFailsWith<DomainError.Invalid> { order("Pljeskavica", modifiers = listOf(UUID.randomUUID())) }

        assertTrue(orders.get(sessionId).allLines().isEmpty())
    }

    /**
     * Opening a till on a reservation returns the session it already has.
     *
     * Looked up by the reservation alone, that handed another restaurant's table and its whole
     * order to anybody who sent the id, and let them take the reservation's one session first.
     */
    @Test
    fun `a reservation's session is only found at its own restaurant`() {
        val reservationId = UUID.randomUUID()
        val table = listOf(SessionTable(UUID.randomUUID(), "T1"))
        val elsewhere = orders.open(UUID.randomUUID(), reservationId, table, 2, UUID.randomUUID())

        val here = orders.open(menu.restaurantId, reservationId, table, 2, UUID.randomUUID())

        assertEquals(menu.restaurantId, here.restaurantId)
        assertTrue(here.id != elsewhere.id)
        assertEquals(here.id, orders.open(menu.restaurantId, reservationId, table, 2, UUID.randomUUID()).id)
    }

    /** The floor asks for this list on every live event, so its cost must not follow the crowd. */
    @Test
    fun `listing open tables takes the same number of queries however many there are`() {
        order("Pljeskavica", modifiers = listOf(menu.option("Kajmak")))
        val counting = CountingDataSource(dataSource)
        val counted = SessionRepository(JdbcClient.create(counting))
        val before = counting.countStatements { counted.openSessions(menu.restaurantId) }

        repeat(5) { index ->
            val table = listOf(SessionTable(UUID.randomUUID(), "T$index"), SessionTable(UUID.randomUUID(), "U$index"))
            val id = orders.open(menu.restaurantId, null, table, 2, UUID.randomUUID()).id
            orders.addLines(server, id, listOf(NewLine(menu.item("Šopska salata"), BigDecimal(index + 1))))
        }
        lateinit var listed: List<Session>
        val after = counting.countStatements { listed = counted.openSessions(menu.restaurantId) }

        assertEquals(before, after)
        assertEquals(6, listed.size)
        listed.forEach { assertEquals(orders.get(it.id), it, "a session reads the same from the list as on its own") }
    }
}
