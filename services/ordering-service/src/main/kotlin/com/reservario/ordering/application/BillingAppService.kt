package com.reservario.ordering.application

import com.fasterxml.jackson.databind.ObjectMapper
import com.reservario.ordering.domain.BillCalculator
import com.reservario.ordering.domain.Discount
import com.reservario.ordering.domain.DiscountKind
import com.reservario.ordering.domain.LineStatus
import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.OrderLine
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.BillingRepository
import com.reservario.ordering.infrastructure.OrderingEventPublisher
import com.reservario.ordering.infrastructure.ReceiptRow
import com.reservario.ordering.infrastructure.Session
import com.reservario.ordering.infrastructure.SessionRepository
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class ItemAssignment(
    val billNo: Int,
    val orderLineId: UUID,
    val quantityShare: BigDecimal,
)

@Service
class BillingAppService(
    private val bills: BillingRepository,
    private val sessions: SessionRepository,
    private val permissions: PermissionEvaluator,
    private val events: OrderingEventPublisher,
    private val transactions: TransactionTemplate,
    private val json: ObjectMapper,
    private val clock: Clock,
    @Value("\${reservario.billing.timezone:Europe/Belgrade}") private val timezone: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * The bills for a table: creating the default one, and claiming anything not yet on a bill.
     *
     * The second half is the part that matters. Lines used to be assigned only at the moment
     * the first bill was created, so a till opened before the order was taken — which is the
     * normal way round — produced a bill of zero that never caught up. The server would have
     * charged nothing for the whole table.
     *
     * An unassigned line goes to the lowest-numbered bill still open. After a split that is a
     * guess, but it is a visible one the server can move, and it beats the alternative: a
     * round of drinks that silently belongs to nobody and leaves the table settling for less
     * than it ordered.
     *
     * When every bill is already settled the line starts a new one. Adding it to a settled
     * bill would change what a receipt says was paid, and leave the line where no payment can
     * reach it.
     */
    fun billsFor(
        caller: AccessToken,
        sessionId: UUID,
    ): List<BillRow> =
        transactions.execute {
            val session = sessions.require(sessionId)
            permissions.require(caller, "order:create", session.restaurantId)
            val existing = bills.billsOf(sessionId)
            val claimed = existing.flatMap { bill -> bill.lines.map { it.orderLineId } }.toSet()
            val unclaimed = chargeableLines(session).filter { it.id !in claimed }

            if (existing.isEmpty() || unclaimed.isNotEmpty()) {
                val target =
                    existing.filter { it.status == "OPEN" }.minByOrNull { it.billNo }?.id
                        ?: bills.createBill(sessionId, (existing.maxOfOrNull { it.billNo } ?: 0) + 1)
                unclaimed.forEach { bills.assign(target, it.id, it.quantity) }
            }

            recalculate(session)
        }!!

    /**
     * Splits the table's bill.
     *
     * Evenly means one bill per person, each carrying its share of every line; by item means
     * the table has said which line goes where. Either way the bills together must claim
     * exactly what was ordered — the deferred constraint refuses anything else.
     */
    fun split(
        caller: AccessToken,
        sessionId: UUID,
        mode: String,
        ways: Int,
        assignments: List<ItemAssignment>,
    ): List<BillRow> =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "bill:split", session.restaurantId)

            if (bills.billsOf(sessionId).any { it.payments.isNotEmpty() }) {
                throw DomainError.Conflict("Račun je već delimično plaćen i ne može se ponovo deliti")
            }
            bills.clearBills(sessionId)
            val lines = chargeableLines(session)
            if (lines.isEmpty()) throw DomainError.Conflict("Nema stavki za podelu")

            when (mode) {
                "EVENLY" -> splitEvenly(sessionId, lines, ways)
                "BY_ITEM" -> splitByItem(sessionId, lines, assignments)
                else -> throw DomainError.Invalid("mode", "Podela može biti EVENLY ili BY_ITEM")
            }

            val result = recalculate(session)
            events.billSplit(session, mode, result.size)
            result
        }!!

    private fun splitEvenly(
        sessionId: UUID,
        lines: List<OrderLine>,
        ways: Int,
    ) {
        if (ways < 2) throw DomainError.Invalid("ways", "Podela zahteva bar dva računa")
        requireReasonable("ways", ways)
        val billIds = (1..ways).map { bills.createBill(sessionId, it) }
        lines.forEach { line ->
            // Each bill takes an equal share of every line, so every guest pays the same and
            // the shares still add up to what was ordered.
            val shares = Money.divide(line.quantity, ways)
            billIds.forEachIndexed { index, billId ->
                if (shares[index].signum() > 0) bills.assign(billId, line.id, shares[index])
            }
        }
    }

    private fun splitByItem(
        sessionId: UUID,
        lines: List<OrderLine>,
        assignments: List<ItemAssignment>,
    ) {
        if (assignments.isEmpty()) throw DomainError.Invalid("assignments", "Nema rasporeda stavki")
        requireReasonable("assignments", assignments.distinctBy { it.billNo }.size)
        val known = lines.associateBy { it.id }
        assignments.forEach {
            if (it.orderLineId !in known) throw DomainError.NotFound("order line", it.orderLineId.toString())
        }

        val claimed =
            assignments.groupBy { it.orderLineId }.mapValues { (_, all) ->
                all.fold(Money.ZERO) { running, assignment -> running.add(assignment.quantityShare) }
            }
        known.values.forEach { line ->
            val allocated = claimed[line.id] ?: Money.ZERO
            if (allocated.compareTo(line.quantity) != 0) {
                throw DomainError.Invalid(
                    "assignments",
                    "Stavka ${line.itemName}: raspoređeno $allocated od ${line.quantity}",
                )
            }
        }

        val billIds =
            assignments
                .map { it.billNo }
                .distinct()
                .sorted()
                .associateWith { bills.createBill(sessionId, it) }
        assignments.forEach { bills.assign(billIds.getValue(it.billNo), it.orderLineId, it.quantityShare) }
    }

    /** Every bill of a split is written, line by line, in one transaction. */
    private fun requireReasonable(
        field: String,
        count: Int,
    ) {
        if (count > MAX_BILLS) throw DomainError.Invalid(field, "Račun može da se podeli na najviše $MAX_BILLS delova")
    }

    fun applyDiscount(
        caller: AccessToken,
        sessionId: UUID,
        billId: UUID,
        orderLineId: UUID?,
        kind: DiscountKind,
        value: BigDecimal,
        reason: String,
    ): BillRow =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "discount:apply", session.restaurantId)
            if (reason.isBlank()) throw DomainError.Invalid("reason", "Popust zahteva razlog")
            if (value.signum() <= 0) throw DomainError.Invalid("value", "Popust mora biti veći od nule")

            requireDiscountable(session, billId, orderLineId)
            bills.addDiscount(
                restaurantId = session.restaurantId,
                billId = if (orderLineId == null) billId else null,
                orderLineId = orderLineId,
                discount = Discount(kind, value, reason, orderLineId),
                authorizedBy = caller.subject,
            )
            events.discountApplied(session.restaurantId, billId, kind.name, value.toPlainString(), reason)
            recalculate(session).first { it.id == billId }
        }!!

    /**
     * Takes money against a bill, settling it once the total is covered.
     *
     * Overpayment is normal at a table — a guest hands over a note — so the change is recorded
     * rather than the payment refused.
     */
    fun takePayment(
        caller: AccessToken,
        billId: UUID,
        method: String,
        amount: BigDecimal,
        tendered: BigDecimal?,
        reference: String?,
    ): BillRow =
        transactions.execute {
            val bill = bills.requireBill(billId)
            val session = sessions.require(bill.sessionId)
            permissions.require(caller, "payment:take", session.restaurantId)
            if (bill.status == "SETTLED") throw DomainError.Conflict("Račun je već plaćen")
            if (amount.signum() <= 0) throw DomainError.Invalid("amount", "Iznos mora biti veći od nule")
            if (method !in METHODS) throw DomainError.Invalid("method", "Nepoznat način plaćanja: $method")

            val change =
                tendered?.takeIf { it > amount }?.subtract(amount)?.let(Money::round) ?: Money.ZERO
            bills.recordPayment(billId, method, amount, tendered, change, reference, caller.subject)

            val refreshed = recalculate(session).first { it.id == billId }
            if (refreshed.outstanding().signum() == 0) {
                bills.settle(billId, Instant.now(clock))
            }
            events.paymentTaken(session.restaurantId, billId, method, amount)
            bills.requireBill(billId)
        }!!

    /**
     * Issues the receipt.
     *
     * The rendered document is stored, not the ingredients for rendering one: a reprint has to
     * reproduce what the guest was handed, and a price change or a code change later must not
     * be able to alter it.
     */
    fun issueReceipt(
        caller: AccessToken,
        billId: UUID,
    ): ReceiptRow =
        transactions.execute {
            val bill = bills.requireBill(billId)
            val session = sessions.require(bill.sessionId)
            permissions.require(caller, "receipt:issue", session.restaurantId)

            bills.findReceipt(billId)?.let { return@execute it }
            if (bill.status != "SETTLED") throw DomainError.Conflict("Račun još nije plaćen")

            val at = Instant.now(clock)
            val number = bills.nextReceiptNumber(session.restaurantId, at, ZoneId.of(timezone))
            val document = renderDocument(session, bill, number, at)
            bills.saveReceipt(billId, session.restaurantId, number, document, caller.subject, at)
            events.receiptIssued(session.restaurantId, billId, number, bill.totals.total)
            log.info("receipt {} issued for bill {}", number, billId)
            bills.findReceipt(billId)!!
        }!!

    fun receipt(
        caller: AccessToken,
        billId: UUID,
    ): ReceiptRow {
        val session = sessions.require(bills.requireBill(billId).sessionId)
        permissions.require(caller, "receipt:issue", session.restaurantId)
        return storedReceipt(billId)
    }

    private fun storedReceipt(billId: UUID): ReceiptRow =
        bills.findReceipt(billId) ?: throw DomainError.NotFound("receipt", billId.toString())

    fun reprint(
        caller: AccessToken,
        billId: UUID,
    ): ReceiptRow =
        transactions.execute {
            val bill = bills.requireBill(billId)
            val session = sessions.require(bill.sessionId)
            permissions.require(caller, "receipt:reprint", session.restaurantId)
            val receipt = storedReceipt(billId)
            bills.countReprint(billId)
            // The stored document, unchanged. Only the count of reprints moves.
            receipt.copy(reprintCount = receipt.reprintCount + 1)
        }!!

    /**
     * Closes the table, once nobody at it owes anything.
     *
     * Asks what is owed rather than whether each bill is settled: a table that ordered nothing
     * has an open bill for zero, and there is no payment that would ever settle it. The bills
     * are brought up to date first, so an order nobody has billed yet counts as owed.
     */
    fun closeSession(
        caller: AccessToken,
        sessionId: UUID,
    ): Session =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "payment:take", session.restaurantId)
            val outstanding = billsFor(caller, sessionId).filter { it.outstanding().signum() > 0 }
            if (outstanding.isNotEmpty()) {
                throw DomainError.Conflict("Sto ima ${outstanding.size} neplaćen(ih) račun(a)")
            }
            sessions.close(sessionId, Instant.now(clock))
            val closed = sessions.require(sessionId)
            events.sessionChanged(closed, "closed")
            closed
        }!!

    // ---- internals ---------------------------------------------------------

    /**
     * The bill and the line have to be this table's own, and still unpaid.
     *
     * A discount on another table's line would quietly lower that table's bill, and one on a
     * settled bill would leave the total below what the receipt says was paid.
     */
    private fun requireDiscountable(
        session: Session,
        billId: UUID,
        orderLineId: UUID?,
    ) {
        val bill = bills.requireBill(billId)
        if (bill.sessionId != session.id) throw DomainError.NotFound("bill", billId.toString())
        if (bill.status == "SETTLED") throw DomainError.Conflict("Račun je već plaćen")
        if (orderLineId != null && bill.lines.none { it.orderLineId == orderLineId }) {
            throw DomainError.NotFound("order line", orderLineId.toString())
        }
    }

    private fun chargeableLines(session: Session): List<OrderLine> = session.allLines().filter { it.status != LineStatus.VOID }

    /** Recomputes every bill on the table from its lines and its discounts. */
    private fun recalculate(session: Session): List<BillRow> {
        val linesById = session.allLines().associateBy { it.id }
        return bills.billsOf(session.id).map { bill ->
            val lines =
                bill.lines.mapNotNull { assignment ->
                    linesById[assignment.orderLineId]?.let { it to assignment.quantityShare }
                }
            val totals = BillCalculator.totals(lines, bills.discountsFor(bill.id))
            bills.saveTotals(bill.id, totals)
            bill.copy(totals = totals)
        }
    }

    private fun renderDocument(
        session: Session,
        bill: BillRow,
        number: String,
        at: Instant,
    ): String {
        val linesById = session.allLines().associateBy { it.id }
        val document =
            mapOf(
                "receiptNumber" to number,
                "issuedAt" to at.toString(),
                "tables" to session.tables.map { it.label },
                "guestCount" to session.guestCount,
                "currency" to "RSD",
                "lines" to
                    bill.lines.mapNotNull { assignment ->
                        linesById[assignment.orderLineId]?.let { line ->
                            mapOf(
                                "name" to line.itemName,
                                "quantity" to assignment.quantityShare.toPlainString(),
                                "unitPrice" to line.unitWithModifiers().toPlainString(),
                                "taxPercent" to line.taxPercent.toPlainString(),
                                "lineTotal" to line.gross(assignment.quantityShare).toPlainString(),
                                "modifiers" to line.modifiers.map { it.name },
                            )
                        }
                    },
                "subtotal" to bill.totals.subtotal.toPlainString(),
                "discountTotal" to bill.totals.discountTotal.toPlainString(),
                "taxTotal" to bill.totals.taxTotal.toPlainString(),
                "serviceCharge" to bill.totals.serviceCharge.toPlainString(),
                "total" to bill.totals.total.toPlainString(),
                "payments" to
                    bill.payments.map {
                        mapOf("method" to it.method, "amount" to it.amount.toPlainString())
                    },
            )
        return json.writeValueAsString(document)
    }

    private companion object {
        const val MAX_BILLS = 50
        val METHODS = setOf("CASH", "CARD", "VOUCHER")
    }
}
