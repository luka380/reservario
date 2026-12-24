package com.reservario.ordering.infrastructure

import com.reservario.ordering.domain.BillTotals
import com.reservario.ordering.domain.Discount
import com.reservario.ordering.domain.DiscountKind
import com.reservario.ordering.domain.Money
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class BillLineRow(
    val orderLineId: UUID,
    val quantityShare: BigDecimal,
    /** What this share of the line comes to and what is off it, or null until it has been worked out. */
    val gross: BigDecimal? = null,
    val discount: BigDecimal? = null,
)

data class PaymentRow(
    val id: UUID,
    val method: String,
    val amount: BigDecimal,
    val tendered: BigDecimal?,
    val changeGiven: BigDecimal?,
    val reference: String?,
    val createdAt: Instant,
    val refunded: BigDecimal = Money.ZERO,
    /** The part of [refunded] given back before the bill was settled, to be paid some other way. */
    val undone: BigDecimal = Money.ZERO,
) {
    /** What the house still has of it. */
    fun kept(): BigDecimal = amount.subtract(refunded)
}

data class BillRow(
    val id: UUID,
    val sessionId: UUID,
    val billNo: Int,
    val status: String,
    val totals: BillTotals,
    val currency: String = Money.DEFAULT_CURRENCY,
    val receiptIssued: Boolean = false,
    val lines: List<BillLineRow> = emptyList(),
    val payments: List<PaymentRow> = emptyList(),
    /** Those on the bill itself and those on a line that is on it. */
    val discounts: List<Discount> = emptyList(),
    /** The service charge its figures include, and what else they were worked out from. */
    val servicePercent: BigDecimal? = null,
    val pricedFrom: String? = null,
) {
    val isOpen: Boolean get() = status == "OPEN"

    fun paid(): BigDecimal = payments.fold(Money.ZERO) { running, payment -> running.add(payment.kept()) }

    /** A bill that is settled stays settled, even when the house has given the money back. */
    fun outstanding(): BigDecimal = if (isOpen) totals.total.subtract(paid()).max(Money.ZERO) else Money.ZERO
}

@Repository
class BillingRepository(
    private val jdbc: JdbcClient,
) {
    fun createBill(
        sessionId: UUID,
        billNo: Int,
        currency: String,
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql("INSERT INTO bill (id, session_id, bill_no, currency) VALUES (:id, :session, :no, :currency)")
            .param("id", id)
            .param("session", sessionId)
            .param("no", billNo)
            .param("currency", currency)
            .update()
        return id
    }

    fun clearBills(sessionId: UUID) {
        jdbc
            .sql(
                """
                DELETE FROM bill WHERE session_id = :session
                  AND status = 'OPEN'
                  AND NOT EXISTS (SELECT 1 FROM payment p WHERE p.bill_id = bill.id)
                """.trimIndent(),
            ).param("session", sessionId)
            .update()
    }

    fun assign(
        billId: UUID,
        orderLineId: UUID,
        share: BigDecimal,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO bill_line (bill_id, order_line_id, quantity_share)
                VALUES (:bill, :line, :share)
                ON CONFLICT (bill_id, order_line_id) DO UPDATE SET quantity_share = excluded.quantity_share
                """.trimIndent(),
            ).param("bill", billId)
            .param("line", orderLineId)
            .param("share", share)
            .update()
    }

    fun saveTotals(
        billId: UUID,
        totals: BillTotals,
        servicePercent: BigDecimal,
        pricedFrom: String,
    ) {
        jdbc
            .sql(
                """
                UPDATE bill
                SET subtotal = :subtotal, discount_total = :discount, tax_total = :tax,
                    service_charge = :service, total = :total, service_percent = :percent, priced_from = :from,
                    version = version + 1
                WHERE id = :id
                """.trimIndent(),
            ).param("id", billId)
            .param("percent", servicePercent)
            .param("from", pricedFrom)
            .param("subtotal", totals.subtotal)
            .param("discount", totals.discountTotal)
            .param("tax", totals.taxTotal)
            .param("service", totals.serviceCharge)
            .param("total", totals.total)
            .update()
    }

    fun saveLine(
        billId: UUID,
        line: BillLineRow,
    ) {
        jdbc
            .sql("UPDATE bill_line SET gross = :gross, discount = :discount WHERE bill_id = :bill AND order_line_id = :line")
            .param("bill", billId)
            .param("line", line.orderLineId)
            .param("gross", line.gross)
            .param("discount", line.discount)
            .update()
    }

    fun settle(
        billId: UUID,
        at: Instant,
    ) {
        jdbc
            .sql("UPDATE bill SET status = 'SETTLED', settled_at = :at, version = version + 1 WHERE id = :id")
            .param("id", billId)
            .param("at", Timestamp.from(at))
            .update()
    }

    /** Money was given back before anything was printed, so there is something to pay again. */
    fun reopen(billId: UUID) {
        jdbc
            .sql("UPDATE bill SET status = 'OPEN', settled_at = NULL, version = version + 1 WHERE id = :id")
            .param("id", billId)
            .update()
    }

    fun sessionOfPayment(paymentId: UUID): UUID? =
        jdbc
            .sql("SELECT b.session_id FROM payment p JOIN bill b ON b.id = p.bill_id WHERE p.id = :id")
            .param("id", paymentId)
            .query(UUID::class.java)
            .optional()
            .orElse(null)

    fun recordRefund(
        paymentId: UUID,
        amount: BigDecimal,
        reason: String,
        by: UUID,
        at: Instant,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO refund (id, payment_id, amount, reason, refunded_by, created_at)
                VALUES (:id, :payment, :amount, :reason, :by, :at)
                """.trimIndent(),
            ).param("id", Uuid7.generate())
            .param("payment", paymentId)
            .param("amount", amount)
            .param("reason", reason)
            .param("by", by)
            .param("at", Timestamp.from(at))
            .update()
    }

    fun billsOf(sessionId: UUID): List<BillRow> {
        val lines = linesOf(sessionId)
        val payments = paymentsOf(sessionId)
        val discounts = discountsOf(sessionId)

        return jdbc
            .sql(
                """
                SELECT b.*, EXISTS (SELECT 1 FROM receipt r WHERE r.bill_id = b.id) AS receipt_issued
                FROM bill b WHERE b.session_id = :session ORDER BY b.bill_no
                """.trimIndent(),
            ).param("session", sessionId)
            .query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                BillRow(
                    id = id,
                    sessionId = rs.getObject("session_id", UUID::class.java),
                    billNo = rs.getInt("bill_no"),
                    status = rs.getString("status"),
                    totals =
                        BillTotals(
                            subtotal = rs.getBigDecimal("subtotal"),
                            discountTotal = rs.getBigDecimal("discount_total"),
                            taxTotal = rs.getBigDecimal("tax_total"),
                            serviceCharge = rs.getBigDecimal("service_charge"),
                            total = rs.getBigDecimal("total"),
                        ),
                    currency = rs.getString("currency"),
                    receiptIssued = rs.getBoolean("receipt_issued"),
                    lines = lines[id].orEmpty(),
                    payments = payments[id].orEmpty(),
                    discounts = discounts[id].orEmpty(),
                    servicePercent = rs.getBigDecimal("service_percent"),
                    pricedFrom = rs.getString("priced_from"),
                )
            }.list()
    }

    private fun linesOf(sessionId: UUID): Map<UUID, List<BillLineRow>> =
        jdbc
            .sql(
                """
                SELECT bl.* FROM bill_line bl
                JOIN bill b ON b.id = bl.bill_id
                WHERE b.session_id = :session
                ORDER BY bl.order_line_id
                """.trimIndent(),
            ).param("session", sessionId)
            .query { rs, _ ->
                rs.getObject("bill_id", UUID::class.java) to
                    BillLineRow(
                        orderLineId = rs.getObject("order_line_id", UUID::class.java),
                        quantityShare = rs.getBigDecimal("quantity_share"),
                        gross = rs.getBigDecimal("gross"),
                        discount = rs.getBigDecimal("discount"),
                    )
            }.list()
            .groupBy({ it.first }, { it.second })

    private fun paymentsOf(sessionId: UUID): Map<UUID, List<PaymentRow>> =
        jdbc
            .sql(
                """
                SELECT p.*, coalesce((SELECT sum(r.amount) FROM refund r WHERE r.payment_id = p.id), 0) AS refunded,
                       coalesce((SELECT sum(r.amount) FROM refund r
                                 WHERE r.payment_id = p.id AND r.created_at <= coalesce(b.settled_at, r.created_at)), 0) AS undone
                FROM payment p
                JOIN bill b ON b.id = p.bill_id
                WHERE b.session_id = :session AND p.status = 'CAPTURED'
                ORDER BY p.created_at
                """.trimIndent(),
            ).param("session", sessionId)
            .query { rs, _ -> rs.getObject("bill_id", UUID::class.java) to mapPayment(rs) }
            .list()
            .groupBy({ it.first }, { it.second })

    fun findBill(billId: UUID): BillRow? =
        jdbc
            .sql("SELECT session_id FROM bill WHERE id = :id")
            .param("id", billId)
            .query(UUID::class.java)
            .optional()
            .orElse(null)
            ?.let { sessionId -> billsOf(sessionId).firstOrNull { it.id == billId } }

    fun requireBill(billId: UUID): BillRow = findBill(billId) ?: throw DomainError.NotFound("bill", billId.toString())

    fun addDiscount(
        restaurantId: UUID,
        billId: UUID?,
        orderLineId: UUID?,
        discount: Discount,
        authorizedBy: UUID,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO discount (id, restaurant_id, bill_id, order_line_id, kind, value, reason, authorized_by)
                VALUES (:id, :restaurant, :bill, :line, :kind, :value, :reason, :by)
                """.trimIndent(),
            ).param("id", discount.id)
            .param("restaurant", restaurantId)
            .param("bill", billId)
            .param("line", orderLineId)
            .param("kind", discount.kind.name)
            .param("value", discount.value)
            .param("reason", discount.reason)
            .param("by", authorizedBy)
            .update()
    }

    private fun discountsOf(sessionId: UUID): Map<UUID, List<Discount>> =
        jdbc
            .sql(
                """
                SELECT DISTINCT b.id AS on_bill, d.id, d.kind, d.value, d.reason, d.order_line_id, d.authorized_by
                FROM bill b
                LEFT JOIN bill_line bl ON bl.bill_id = b.id
                JOIN discount d ON d.bill_id = b.id OR d.order_line_id = bl.order_line_id
                WHERE b.session_id = :session AND d.status = 'ACTIVE'
                ORDER BY d.id
                """.trimIndent(),
            ).param("session", sessionId)
            .query { rs, _ ->
                rs.getObject("on_bill", UUID::class.java) to
                    Discount(
                        id = rs.getObject("id", UUID::class.java),
                        kind = DiscountKind.valueOf(rs.getString("kind")),
                        value = rs.getBigDecimal("value"),
                        reason = rs.getString("reason"),
                        orderLineId = rs.getObject("order_line_id", UUID::class.java),
                        authorizedBy = rs.getObject("authorized_by", UUID::class.java),
                    )
            }.list()
            .groupBy({ it.first }, { it.second })

    fun revokeDiscount(
        id: UUID,
        by: UUID,
        at: Instant,
    ) {
        jdbc
            .sql("UPDATE discount SET status = 'REVOKED', revoked_by = :by, revoked_at = :at WHERE id = :id AND status = 'ACTIVE'")
            .param("id", id)
            .param("by", by)
            .param("at", Timestamp.from(at))
            .update()
    }

    fun serviceChargePercent(restaurantId: UUID): BigDecimal =
        jdbc
            .sql("SELECT service_charge_percent FROM billing_settings WHERE restaurant_id = :restaurant")
            .param("restaurant", restaurantId)
            .query(BigDecimal::class.java)
            .optional()
            .orElse(BigDecimal.ZERO)

    fun saveServiceCharge(
        restaurantId: UUID,
        percent: BigDecimal,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO billing_settings (restaurant_id, service_charge_percent) VALUES (:restaurant, :percent)
                ON CONFLICT (restaurant_id) DO UPDATE SET service_charge_percent = excluded.service_charge_percent
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("percent", percent)
            .update()
    }

    /** Makes two tills printing one bill's receipt take turns. */
    fun lockBill(billId: UUID) {
        jdbc
            .sql("SELECT id FROM bill WHERE id = :id FOR UPDATE")
            .param("id", billId)
            .query(UUID::class.java)
            .optional()
    }

    fun recordPayment(
        billId: UUID,
        method: String,
        amount: BigDecimal,
        tendered: BigDecimal?,
        change: BigDecimal?,
        reference: String?,
        receivedBy: UUID,
        at: Instant,
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO payment (id, bill_id, method, amount, tendered, change_given, reference, received_by, created_at)
                VALUES (:id, :bill, :method, :amount, :tendered, :change, :reference, :by, :at)
                """.trimIndent(),
            ).param("id", id)
            .param("bill", billId)
            .param("method", method)
            .param("amount", amount)
            .param("tendered", tendered)
            .param("change", change)
            .param("reference", reference)
            .param("by", receivedBy)
            .param("at", Timestamp.from(at))
            .update()
        return id
    }

    /**
     * The next receipt number, with no gaps.
     *
     * The row is locked for the rest of the transaction, so two tills settling at once queue
     * rather than collide. A database sequence would be faster and would leave holes whenever
     * a transaction rolled back, which fiscal rules do not accept.
     */
    fun nextReceiptNumber(
        restaurantId: UUID,
        at: Instant,
        zone: ZoneId,
    ): String {
        val year = at.atZone(zone).year
        jdbc
            .sql(
                """
                INSERT INTO document_sequence (restaurant_id, doc_type, year, next_value)
                VALUES (:restaurant, 'RECEIPT', :year, 1)
                ON CONFLICT (restaurant_id, doc_type, year) DO NOTHING
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("year", year)
            .update()

        val next =
            jdbc
                .sql(
                    """
                    SELECT next_value FROM document_sequence
                    WHERE restaurant_id = :restaurant AND doc_type = 'RECEIPT' AND year = :year
                    FOR UPDATE
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .param("year", year)
                .query(Long::class.java)
                .single()

        jdbc
            .sql(
                """
                UPDATE document_sequence SET next_value = next_value + 1
                WHERE restaurant_id = :restaurant AND doc_type = 'RECEIPT' AND year = :year
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("year", year)
            .update()

        return "%d-%06d".format(year, next)
    }

    fun saveReceipt(
        billId: UUID,
        restaurantId: UUID,
        number: String,
        document: String,
        issuedBy: UUID,
        at: Instant,
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO receipt (id, bill_id, restaurant_id, receipt_number, issued_at, issued_by, document)
                VALUES (:id, :bill, :restaurant, :number, :at, :by, CAST(:document AS jsonb))
                """.trimIndent(),
            ).param("id", id)
            .param("bill", billId)
            .param("restaurant", restaurantId)
            .param("number", number)
            .param("at", Timestamp.from(at))
            .param("by", issuedBy)
            .param("document", document)
            .update()
        return id
    }

    fun findReceipt(billId: UUID): ReceiptRow? =
        jdbc
            .sql("SELECT * FROM receipt WHERE bill_id = :bill")
            .param("bill", billId)
            .query { rs, _ ->
                ReceiptRow(
                    id = rs.getObject("id", UUID::class.java),
                    billId = rs.getObject("bill_id", UUID::class.java),
                    number = rs.getString("receipt_number"),
                    issuedAt = rs.getTimestamp("issued_at").toInstant(),
                    document = rs.getString("document"),
                    reprintCount = rs.getInt("reprint_count"),
                )
            }.optional()
            .orElse(null)

    fun receiptsIssued(
        restaurantId: UUID,
        period: ReportPeriod,
    ): List<ReceiptSummary> =
        jdbc
            .sql(
                """
                SELECT r.bill_id, b.session_id, r.receipt_number, r.issued_at, b.total, b.currency,
                       ARRAY(SELECT u.table_label FROM table_session_unit u WHERE u.session_id = b.session_id ORDER BY u.table_label) AS tables,
                       coalesce((SELECT sum(f.amount) FROM refund f JOIN payment p ON p.id = f.payment_id
                                 WHERE p.bill_id = b.id), 0) AS refunded
                FROM receipt r JOIN bill b ON b.id = r.bill_id
                WHERE r.restaurant_id = :restaurant AND r.issued_at >= :start AND r.issued_at < :end
                ORDER BY r.issued_at DESC
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("start", Timestamp.from(period.start))
            .param("end", Timestamp.from(period.end))
            .query { rs, _ ->
                ReceiptSummary(
                    billId = rs.getObject("bill_id", UUID::class.java),
                    sessionId = rs.getObject("session_id", UUID::class.java),
                    number = rs.getString("receipt_number"),
                    issuedAt = rs.getTimestamp("issued_at").toInstant(),
                    tables = (rs.getArray("tables").array as Array<*>).map { it.toString() },
                    total = rs.getBigDecimal("total"),
                    refunded = rs.getBigDecimal("refunded"),
                    currency = rs.getString("currency"),
                )
            }.list()

    fun countReprint(billId: UUID) {
        jdbc
            .sql("UPDATE receipt SET reprint_count = reprint_count + 1 WHERE bill_id = :bill")
            .param("bill", billId)
            .update()
    }

    private fun mapPayment(rs: java.sql.ResultSet) =
        PaymentRow(
            id = rs.getObject("id", UUID::class.java),
            method = rs.getString("method"),
            amount = rs.getBigDecimal("amount"),
            tendered = rs.getBigDecimal("tendered"),
            changeGiven = rs.getBigDecimal("change_given"),
            reference = rs.getString("reference"),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            refunded = rs.getBigDecimal("refunded"),
            undone = rs.getBigDecimal("undone"),
        )
}

data class ReceiptSummary(
    val billId: UUID,
    val sessionId: UUID,
    val number: String,
    val issuedAt: Instant,
    val tables: List<String>,
    val total: BigDecimal,
    val refunded: BigDecimal,
    val currency: String,
)

data class ReceiptRow(
    val id: UUID,
    val billId: UUID,
    val number: String,
    val issuedAt: Instant,
    val document: String,
    val reprintCount: Int,
)
