package com.reservario.ordering.application

import com.reservario.ordering.domain.BillAllocator
import com.reservario.ordering.domain.BillCalculator
import com.reservario.ordering.domain.BillShare
import com.reservario.ordering.domain.BilledLine
import com.reservario.ordering.domain.Discount
import com.reservario.ordering.domain.DiscountKind
import com.reservario.ordering.domain.LineStatus
import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.OrderLine
import com.reservario.ordering.domain.requireField
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.BillingRepository
import com.reservario.ordering.infrastructure.House
import com.reservario.ordering.infrastructure.HouseReplica
import com.reservario.ordering.infrastructure.OrderingEventPublisher
import com.reservario.ordering.infrastructure.ReceiptRow
import com.reservario.ordering.infrastructure.Session
import com.reservario.ordering.infrastructure.SessionRepository
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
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
    private val houses: HouseReplica,
    private val permissions: PermissionEvaluator,
    private val events: OrderingEventPublisher,
    private val transactions: TransactionTemplate,
    private val json: ObjectMapper,
    private val clock: Clock,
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
     * reach it. A table that is closed is only read.
     */
    fun billsFor(
        caller: AccessToken,
        sessionId: UUID,
    ): List<BillRow> =
        transactions.execute {
            sessions.lock(sessionId)
            val session = sessions.require(sessionId)
            permissions.require(caller, "order:create", session.restaurantId)
            if (session.status == "OPEN") broughtUpToDate(session) else priced(session, bills.billsOf(sessionId))
        }

    private fun broughtUpToDate(session: Session): List<BillRow> {
        val existing = bills.billsOf(session.id)
        val claimed =
            existing
                .flatMap { it.lines }
                .groupBy { it.orderLineId }
                .mapValues { (_, shares) -> shares.fold(BigDecimal.ZERO) { sum, share -> sum.add(share.quantityShare) } }
        val unclaimed =
            chargeableLines(session)
                .map { it.id to it.quantity.subtract(claimed[it.id] ?: BigDecimal.ZERO) }
                .filter { (_, left) -> left.signum() > 0 }

        if (existing.isEmpty() || unclaimed.isNotEmpty()) {
            val target =
                existing.filter { it.isOpen }.minByOrNull { it.billNo }
                    ?: openBill(session, (existing.maxOfOrNull { it.billNo } ?: 0) + 1)
            unclaimed.forEach { (lineId, left) ->
                val already = target.lines.firstOrNull { it.orderLineId == lineId }?.quantityShare ?: BigDecimal.ZERO
                bills.assign(target.id, lineId, already.add(left))
            }
        }
        return recalculate(session)
    }

    private fun openBill(
        session: Session,
        billNo: Int,
    ): BillRow {
        val bill = bills.requireBill(bills.createBill(session.id, billNo, session.currency))
        events.billOpened(session, bill)
        return bill
    }

    /**
     * Splits the table's bill, or puts it back together.
     *
     * Evenly means one bill per person, each carrying its share of every line; by item means
     * the table has said which line, or how much of it, goes where. Either way the bills
     * together must claim exactly what was ordered — the deferred constraint refuses anything
     * else.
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

            val before = bills.billsOf(sessionId)
            if (before.any { it.payments.isNotEmpty() || !it.isOpen }) {
                throw DomainError.Conflict("Račun je već delimično plaćen i ne može se ponovo deliti")
            }
            val discounts = before.flatMap { it.discounts }.filter { it.orderLineId == null }
            if (before.size > 1 && discounts.isNotEmpty()) {
                throw DomainError.Conflict("Uklonite popust sa podeljenih računa, pa ih ponovo podelite")
            }
            val lines = chargeableLines(session)
            if (lines.isEmpty()) throw DomainError.Conflict("Nema stavki za podelu")
            bills.clearBills(sessionId)

            when (mode) {
                "EVENLY" -> splitEvenly(session, lines, ways)
                "BY_ITEM" -> splitByItem(session, lines, assignments)
                "TOGETHER" -> onOneBill(session, lines)
                else -> throw DomainError.Invalid("mode", "Podela može biti EVENLY, BY_ITEM ili TOGETHER")
            }
            carryOver(session, discounts, caller)

            val result = recalculate(session)
            events.billSplit(session, mode, result.size)
            result
        }

    private fun onOneBill(
        session: Session,
        lines: List<OrderLine>,
    ) {
        val bill = bills.createBill(session.id, 1, session.currency)
        lines.forEach { bills.assign(bill, it.id, it.quantity) }
    }

    /**
     * A discount given to the whole table is still given once its bill is divided.
     *
     * A percentage comes off every bill. An amount is spread over them by what each one owes,
     * and adds up to what was promised.
     */
    private fun carryOver(
        session: Session,
        discounts: List<Discount>,
        caller: AccessToken,
    ) {
        if (discounts.isEmpty()) return
        val divided = recalculate(session)
        discounts.forEach { discount ->
            val values =
                when (discount.kind) {
                    DiscountKind.PERCENT -> divided.map { discount.value }
                    DiscountKind.AMOUNT -> Money.apportion(discount.value, divided.map { it.totals.total })
                }
            divided.zip(values).filter { (_, value) -> value.signum() > 0 }.forEach { (bill, value) ->
                val share = Discount(discount.kind, value, discount.reason)
                bills.addDiscount(session.restaurantId, bill.id, orderLineId = null, share, caller.subject)
            }
        }
    }

    private fun splitEvenly(
        session: Session,
        lines: List<OrderLine>,
        ways: Int,
    ) {
        if (ways < 2) throw DomainError.Invalid("ways", "Podela zahteva bar dva računa")
        requireReasonable("ways", ways)
        val billIds = (1..ways).map { bills.createBill(session.id, it, session.currency) }
        lines.forEach { line ->
            // Each bill takes an equal share of every line, so every guest pays the same and
            // the shares still add up to what was ordered.
            val shares = Money.divideQuantity(line.quantity, ways)
            billIds.forEachIndexed { index, billId ->
                if (shares[index].signum() > 0) bills.assign(billId, line.id, shares[index])
            }
        }
    }

    private fun splitByItem(
        session: Session,
        lines: List<OrderLine>,
        assignments: List<ItemAssignment>,
    ) {
        if (assignments.isEmpty()) throw DomainError.Invalid("assignments", "Nema rasporeda stavki")
        requireReasonable("assignments", assignments.distinctBy { it.billNo }.size)
        val known = lines.associateBy { it.id }
        assignments.forEach {
            if (it.orderLineId !in known) throw DomainError.NotFound("order line", it.orderLineId.toString())
            requireField(it.quantityShare.signum() > 0, "assignments", "Deo stavke mora biti veći od nule")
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
                .mapIndexed { index, asked -> asked to bills.createBill(session.id, index + 1, session.currency) }
                .toMap()
        assignments
            .groupBy { it.billNo to it.orderLineId }
            .forEach { (place, parts) ->
                val (billNo, lineId) = place
                bills.assign(billIds.getValue(billNo), lineId, parts.fold(BigDecimal.ZERO) { sum, part -> sum.add(part.quantityShare) })
            }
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
        discount: Discount,
    ): BillRow =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "discount:apply", session.restaurantId)
            discount.validate()

            val bill = requireDiscountable(session, billId, discount.orderLineId)
            if (discount.kind == DiscountKind.AMOUNT) requireWithin(session, bill, discount)
            bills.addDiscount(
                restaurantId = session.restaurantId,
                billId = if (discount.orderLineId == null) billId else null,
                orderLineId = discount.orderLineId,
                discount = discount,
                authorizedBy = caller.subject,
            )
            events.discount(session, billId, discount, change = "applied")
            requireNotOverpaid(recalculate(session)).first { it.id == billId }
        }

    /** Taking off more than there is would only look like a mistake somebody made on purpose. */
    private fun requireWithin(
        session: Session,
        bill: BillRow,
        discount: Discount,
    ) {
        val most = discount.orderLineId?.let { id -> session.allLines().first { it.id == id }.gross() } ?: bill.totals.total
        requireField(discount.value <= most, "value", "Popust je veći od iznosa na koji se odnosi")
    }

    /** A change that leaves a bill below what was already paid on it would owe the guest money. */
    private fun requireNotOverpaid(current: List<BillRow>): List<BillRow> {
        if (current.any { it.isOpen && it.paid() > it.totals.total }) {
            throw DomainError.Conflict("Na računu je već plaćeno više od toga")
        }
        return current
    }

    fun removeDiscount(
        caller: AccessToken,
        sessionId: UUID,
        discountId: UUID,
    ): List<BillRow> =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "discount:apply", session.restaurantId)
            val holding = bills.billsOf(sessionId).filter { bill -> bill.discounts.any { it.id == discountId } }
            if (holding.isEmpty()) throw DomainError.NotFound("discount", discountId.toString())
            if (holding.any { !it.isOpen }) throw DomainError.Conflict("Račun je već plaćen")

            bills.revokeDiscount(discountId, caller.subject, Instant.now(clock))
            events.discount(session, holding.first().id, holding.first().discounts.first { it.id == discountId }, change = "removed")
            recalculate(session)
        }

    /**
     * Takes money against a bill, settling it once the total is covered.
     *
     * A guest hands over a note, so what was given and what goes back are recorded. What is
     * charged is never more than what is owed, or the day's takings would not match the drawer.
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
            val session = sessions.requireOpen(bills.requireBill(billId).sessionId)
            permissions.require(caller, "payment:take", session.restaurantId)
            requireField(method in METHODS, "method", "Nepoznat način plaćanja: $method")
            requireField(amount.signum() > 0, "amount", "Iznos mora biti veći od nule")
            requireField(tendered == null || tendered >= amount, "tendered", "Gost je dao manje nego što se naplaćuje")
            requireField(reference.orEmpty().length <= MAX_REFERENCE, "reference", "Referenca je predugačka")

            // Brought up to date first: a round nobody has billed yet is owed too.
            val bill = broughtUpToDate(session).first { it.id == billId }
            if (!bill.isOpen) throw DomainError.Conflict("Račun je već plaćen")
            requireField(amount <= bill.outstanding(), "amount", "Ostalo je da se plati ${bill.outstanding().toPlainString()}")

            val change = tendered?.subtract(amount)?.let(Money::round)
            bills.recordPayment(billId, method, amount, tendered, change, reference, caller.subject)
            events.paymentTaken(session, billId, method, amount)
            if (amount.compareTo(bill.outstanding()) == 0) {
                bills.settle(billId, Instant.now(clock))
                events.billSettled(session, bill)
            }
            requirePriced(session, billId)
        }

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
            bills.lockBill(billId)
            val bill = bills.requireBill(billId)
            val session = sessions.require(bill.sessionId)
            permissions.require(caller, "receipt:issue", session.restaurantId)

            bills.findReceipt(billId)?.let { return@execute it }
            if (bill.status != "SETTLED") throw DomainError.Conflict("Račun još nije plaćen")

            val at = Instant.now(clock)
            val house = houses.house(session.restaurantId)
            // Numbering starts again each calendar year, in the restaurant's own year.
            val number = bills.nextReceiptNumber(session.restaurantId, at, house.timezone)
            val document = renderDocument(house, session, requirePriced(session, billId), number, at)
            bills.saveReceipt(billId, session.restaurantId, number, document, caller.subject, at)
            events.receipt(session, bill, number, reprintCount = 0)
            log.info("receipt {} issued for bill {}", number, billId)
            storedReceipt(billId)
        }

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
            events.receipt(session, bill, receipt.number, receipt.reprintCount + 1)
            // The stored document, unchanged. Only the count of reprints moves.
            receipt.copy(reprintCount = receipt.reprintCount + 1)
        }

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
            val outstanding = broughtUpToDate(session).filter { it.outstanding().signum() > 0 }
            if (outstanding.isNotEmpty()) {
                throw DomainError.Conflict("Na stolu ima neplaćenih računa (${outstanding.size})")
            }
            finish(sessionId)
        }

    private fun finish(sessionId: UUID): Session {
        sessions.close(sessionId, Instant.now(clock))
        val closed = sessions.require(sessionId)
        events.sessionChanged(closed, "closed")
        return closed
    }

    /** Closes the bill of a booking the host has finished, unless somebody still owes something on it. */
    fun closeIfPaid(
        restaurantId: UUID,
        reservationId: UUID,
    ) {
        transactions.executeWithoutResult {
            val found = sessions.findByReservation(restaurantId, reservationId)
            if (found?.status != "OPEN") return@executeWithoutResult
            val session = sessions.requireOpen(found.id)
            if (broughtUpToDate(session).none { it.outstanding().signum() > 0 }) finish(session.id)
        }
    }

    // ---- the house ---------------------------------------------------------

    fun serviceCharge(
        caller: AccessToken,
        restaurantId: UUID,
    ): BigDecimal {
        permissions.require(caller, "order:create", restaurantId)
        return bills.serviceChargePercent(restaurantId)
    }

    /** Applies to every bill still open, from the next time it is worked out. */
    fun setServiceCharge(
        caller: AccessToken,
        restaurantId: UUID,
        percent: BigDecimal,
    ): BigDecimal =
        transactions.execute {
            permissions.require(caller, "price:manage", restaurantId)
            requireField(
                percent.signum() >= 0 && percent <= HIGHEST_SERVICE_CHARGE,
                "serviceChargePercent",
                "Usluga može biti od 0 do ${HIGHEST_SERVICE_CHARGE.toPlainString()}%",
            )
            bills.saveServiceCharge(restaurantId, percent)
            percent
        }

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
    ): BillRow {
        val bill = bills.requireBill(billId)
        if (bill.sessionId != session.id) throw DomainError.NotFound("bill", billId.toString())
        if (!bill.isOpen) throw DomainError.Conflict("Račun je već plaćen")
        if (orderLineId != null && bill.lines.none { it.orderLineId == orderLineId }) {
            throw DomainError.NotFound("order line", orderLineId.toString())
        }
        return bill
    }

    private fun chargeableLines(session: Session): List<OrderLine> = session.allLines().filter { it.status != LineStatus.VOID }

    /** Works out every open bill again from its lines and its discounts. One that is paid is history. */
    private fun recalculate(session: Session): List<BillRow> {
        val rows = bills.billsOf(session.id)
        val allocated = allocate(session, rows)
        val serviceCharge = bills.serviceChargePercent(session.restaurantId)
        val current =
            rows.map { bill ->
                if (!bill.isOpen) return@map bill
                val onWholeBill = bill.discounts.filter { it.orderLineId == null }
                val totals = BillCalculator.totals(allocated[bill.id].orEmpty(), onWholeBill, serviceCharge)
                if (totals != bill.totals) bills.saveTotals(bill.id, totals)
                bill.copy(totals = totals)
            }
        return priced(session, current, allocated)
    }

    private fun allocate(
        session: Session,
        rows: List<BillRow>,
    ): Map<UUID, List<BilledLine>> =
        BillAllocator.allocate(
            lines = session.allLines(),
            shares = rows.flatMap { bill -> bill.lines.map { BillShare(bill.id, it.orderLineId, it.quantityShare) } },
            discounts = rows.flatMap { it.discounts }.distinctBy { it.id },
        )

    /** The bills with what each of their lines comes to written beside it. */
    private fun priced(
        session: Session,
        rows: List<BillRow>,
        allocated: Map<UUID, List<BilledLine>> = allocate(session, rows),
    ): List<BillRow> =
        rows.map { bill ->
            val gross = allocated[bill.id].orEmpty().associate { it.line.id to it.gross }
            bill.copy(lines = bill.lines.map { it.copy(gross = gross[it.orderLineId] ?: Money.ZERO) })
        }

    private fun requirePriced(
        session: Session,
        billId: UUID,
    ): BillRow = priced(session, bills.billsOf(session.id)).first { it.id == billId }

    private fun renderDocument(
        house: House,
        session: Session,
        bill: BillRow,
        number: String,
        at: Instant,
    ): String {
        val linesById = session.allLines().associateBy { it.id }
        val document =
            mapOf(
                "restaurant" to mapOf("name" to house.name, "address" to house.addressLine, "city" to house.city),
                "receiptNumber" to number,
                "issuedAt" to at.toString(),
                "tables" to session.tables.map { it.label },
                "guestCount" to session.guestCount,
                "timezone" to house.timezone.id,
                "currency" to bill.currency,
                "lines" to
                    bill.lines.mapNotNull { assignment ->
                        linesById[assignment.orderLineId]?.let { line ->
                            mapOf(
                                "name" to line.itemName,
                                "quantity" to assignment.quantityShare.stripTrailingZeros().toPlainString(),
                                "unitPrice" to line.unitWithModifiers().toPlainString(),
                                "taxPercent" to line.taxPercent.toPlainString(),
                                "lineTotal" to assignment.gross.toPlainString(),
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
                        mapOf(
                            "method" to it.method,
                            "amount" to it.amount.toPlainString(),
                            "tendered" to it.tendered?.toPlainString(),
                            "change" to it.changeGiven?.toPlainString(),
                        )
                    },
                "discounts" to
                    bill.discounts.map {
                        mapOf(
                            "kind" to it.kind.name,
                            "value" to it.value.toPlainString(),
                            "reason" to it.reason,
                            "item" to it.orderLineId?.let(linesById::get)?.itemName,
                        )
                    },
            )
        return json.writeValueAsString(document)
    }

    private companion object {
        const val MAX_BILLS = 50
        const val MAX_REFERENCE = 100
        val HIGHEST_SERVICE_CHARGE = BigDecimal("30")
        val METHODS = setOf("CASH", "CARD", "VOUCHER")
    }
}
