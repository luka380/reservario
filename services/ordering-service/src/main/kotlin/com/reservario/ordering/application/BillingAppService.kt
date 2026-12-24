package com.reservario.ordering.application

import com.reservario.ordering.domain.Discount
import com.reservario.ordering.domain.DiscountKind
import com.reservario.ordering.domain.LineStatus
import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.OrderLine
import com.reservario.ordering.domain.discountsOfTheWhole
import com.reservario.ordering.domain.requireField
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.BillingRepository
import com.reservario.ordering.infrastructure.OrderingEventPublisher
import com.reservario.ordering.infrastructure.Session
import com.reservario.ordering.infrastructure.SessionRepository
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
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
    private val pricing: BillPricing,
    private val permissions: PermissionEvaluator,
    private val events: OrderingEventPublisher,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    /**
     * The bills for a table, with everything that was ordered on one of them.
     *
     * Whatever is not on a bill yet goes to the first one still open, or to a new one when all are
     * settled: a settled bill is what somebody paid, and does not change. The bills of a closed
     * table are only read.
     */
    fun billsFor(
        caller: AccessToken,
        sessionId: UUID,
    ): List<BillRow> =
        transactions.execute {
            sessions.lock(sessionId)
            val session = sessions.require(sessionId)
            permissions.require(caller, "order:create", session.restaurantId)
            if (session.status == "OPEN") broughtUpToDate(session) else pricing.priced(session, bills.billsOf(sessionId))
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
        return pricing.recalculate(session)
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
            val discounts =
                discountsOfTheWhole(before.map { bill -> bill.discounts.filter { it.orderLineId == null } })
                    ?: throw DomainError.Conflict("Samo neki od računa imaju popust. Uklonite ga, pa ponovo podelite račun.")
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

            val result = pricing.recalculate(session, afresh = true)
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
        val divided = pricing.recalculate(session)
        discounts.forEach { discount ->
            val values =
                when (discount.kind) {
                    DiscountKind.PERCENT -> divided.map { discount.value }
                    DiscountKind.AMOUNT -> Money.apportion(discount.value, divided.map { it.totals.total })
                }
            divided.zip(values).filter { (_, value) -> value.signum() > 0 }.forEach { (bill, value) ->
                val share = discount.copy(id = Uuid7.generate(), value = value)
                bills.addDiscount(session.restaurantId, bill.id, orderLineId = null, share, discount.authorizedBy ?: caller.subject)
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
            val current = requireNotOverpaid(pricing.recalculate(session)).first { it.id == billId }
            if (current.payments.isEmpty() || current.outstanding().signum() > 0) return@execute current
            // There is nothing left to pay, and no payment to come that would settle it.
            settle(session, current)
            pricing.require(session, billId)
        }

    private fun settle(
        session: Session,
        bill: BillRow,
    ) {
        bills.settle(bill.id, Instant.now(clock))
        events.billSettled(session, bill)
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
            pricing.recalculate(session)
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
        currency: String? = null,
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
            requireCurrency(bill, currency)
            requireField(amount <= bill.outstanding(), "amount", "Ostalo je da se plati ${bill.outstanding().toPlainString()}")

            val change = tendered?.subtract(amount)?.let(Money::round)
            bills.recordPayment(billId, method, amount, tendered, change, reference, caller.subject, Instant.now(clock))
            events.paymentTaken(session, billId, method, amount)
            if (amount.compareTo(bill.outstanding()) == 0) {
                settle(session, bill)
            }
            pricing.require(session, billId)
        }

    /** Ten euros are not ten dinars. Nothing said means the bill's own. */
    private fun requireCurrency(
        bill: BillRow,
        currency: String?,
    ) = requireField(currency == null || currency == bill.currency, "currency", "Račun je u valuti ${bill.currency}, a ne $currency")

    /**
     * Gives money back. All that is left of the payment, unless less is asked for.
     *
     * Until a receipt is printed this undoes a mistake, so the bill is open again and can be paid
     * the right way. Afterwards the receipt says what it says: the bill stays settled and the
     * money given back stands beside it.
     */
    fun refund(
        caller: AccessToken,
        paymentId: UUID,
        asked: BigDecimal?,
        reason: String,
        currency: String? = null,
    ): BillRow =
        transactions.execute {
            val sessionId = bills.sessionOfPayment(paymentId) ?: throw DomainError.NotFound("payment", paymentId.toString())
            sessions.lock(sessionId)
            val session = sessions.require(sessionId)
            permissions.require(caller, "payment:refund", session.restaurantId)
            requireField(reason.isNotBlank(), "reason", "Povraćaj zahteva razlog")
            requireField(reason.length <= MAX_REASON, "reason", "Razlog je predugačak")

            val bill = bills.billsOf(sessionId).first { row -> row.payments.any { it.id == paymentId } }
            val payment = bill.payments.first { it.id == paymentId }
            requireCurrency(bill, currency)
            if (payment.kept().signum() == 0) throw DomainError.Conflict("Ova uplata je već vraćena")
            val amount = asked ?: payment.kept()
            requireField(amount.signum() > 0, "amount", "Iznos mora biti veći od nule")
            requireField(amount <= payment.kept(), "amount", "Može da se vrati najviše ${payment.kept().toPlainString()}")

            bills.recordRefund(paymentId, amount, reason.trim(), caller.subject, Instant.now(clock))
            if (!bill.isOpen && !bill.receiptIssued && session.status == "OPEN") bills.reopen(bill.id)
            events.paymentRefunded(session, bill.id, payment.method, amount, reason.trim())
            pricing.require(session, bill.id)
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

    /** Applies from the next time a bill is worked out, unless somebody at the table has begun to pay. */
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
        requireNobodyHasPaid(session, orderLineId)
        return bill
    }

    /** Whoever has paid for their part of a dish would be owed a part of the discount. */
    private fun requireNobodyHasPaid(
        session: Session,
        orderLineId: UUID?,
    ) {
        if (orderLineId == null) return
        val paid = bills.billsOf(session.id).any { bill -> !bill.isOpen && bill.lines.any { it.orderLineId == orderLineId } }
        if (paid) throw DomainError.Conflict("Deo ove stavke je već plaćen. Dajte popust na ceo račun.")
    }

    private fun chargeableLines(session: Session): List<OrderLine> = session.allLines().filter { it.status != LineStatus.VOID }

    private companion object {
        const val MAX_BILLS = 50
        const val MAX_REFERENCE = 100
        const val MAX_REASON = 200
        val HIGHEST_SERVICE_CHARGE = BigDecimal("30")
        val METHODS = setOf("CASH", "CARD", "VOUCHER")
    }
}
