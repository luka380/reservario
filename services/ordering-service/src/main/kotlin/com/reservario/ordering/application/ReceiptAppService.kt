package com.reservario.ordering.application

import com.reservario.ordering.domain.Money
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.BillingRepository
import com.reservario.ordering.infrastructure.House
import com.reservario.ordering.infrastructure.HouseReplica
import com.reservario.ordering.infrastructure.OrderingEventPublisher
import com.reservario.ordering.infrastructure.PaymentRow
import com.reservario.ordering.infrastructure.ReportPeriod
import com.reservario.ordering.infrastructure.ReceiptRow
import com.reservario.ordering.infrastructure.ReceiptSummary
import com.reservario.ordering.infrastructure.Session
import com.reservario.ordering.infrastructure.SessionRepository
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** What the guest is handed, and what the house keeps of it. */
@Service
class ReceiptAppService(
    private val bills: BillingRepository,
    private val sessions: SessionRepository,
    private val pricing: BillPricing,
    private val houses: HouseReplica,
    private val permissions: PermissionEvaluator,
    private val events: OrderingEventPublisher,
    private val transactions: TransactionTemplate,
    private val json: ObjectMapper,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Issues the receipt.
     *
     * The rendered document is stored, not the ingredients for rendering one: a reprint has to
     * reproduce what the guest was handed, and a price change or a code change later must not
     * be able to alter it.
     */
    fun issue(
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
            val document = renderDocument(house, session, pricing.require(session, billId), number, at)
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

    fun issuedOn(
        caller: AccessToken,
        restaurantId: UUID,
        date: LocalDate,
    ): List<ReceiptSummary> {
        permissions.require(caller, "receipt:issue", restaurantId)
        return bills.receiptsIssued(restaurantId, ReportPeriod(date, date, houses.house(restaurantId).timezone))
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
     * The payments that settled the bill, which add up to its total.
     *
     * One that was given back and taken again another way was a mistake, and is left out.
     */
    private fun paidWith(bill: BillRow): List<PaymentRow> =
        bill.payments.filter { it.undone < it.amount }.map {
            if (it.undone.signum() == 0) it else it.copy(amount = it.amount.subtract(it.undone), tendered = null, changeGiven = null)
        }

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
                                "lineTotal" to (assignment.gross ?: Money.ZERO).toPlainString(),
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
                    paidWith(bill).map {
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
}
