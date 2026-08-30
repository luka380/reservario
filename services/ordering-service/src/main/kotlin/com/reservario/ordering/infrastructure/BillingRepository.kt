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
)

data class PaymentRow(
    val id: UUID,
    val method: String,
    val amount: BigDecimal,
    val tendered: BigDecimal?,
    val changeGiven: BigDecimal?,
    val reference: String?,
    val createdAt: Instant,
)

data class BillRow(
    val id: UUID,
    val sessionId: UUID,
    val billNo: Int,
    val status: String,
    val totals: BillTotals,
    val lines: List<BillLineRow> = emptyList(),
    val payments: List<PaymentRow> = emptyList(),
) {
    fun paid(): BigDecimal = payments.fold(Money.ZERO) { running, payment -> running.add(payment.amount) }

    fun outstanding(): BigDecimal = totals.total.subtract(paid()).max(Money.ZERO)
}

@Repository
class BillingRepository(
    private val jdbc: JdbcClient,
) {
    fun createBill(
        sessionId: UUID,
        billNo: Int,
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql("INSERT INTO bill (id, session_id, bill_no) VALUES (:id, :session, :no)")
            .param("id", id)
            .param("session", sessionId)
            .param("no", billNo)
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
    ) {
        jdbc
            .sql(
                """
                UPDATE bill
                SET subtotal = :subtotal, discount_total = :discount, tax_total = :tax,
                    service_charge = :service, total = :total, version = version + 1
                WHERE id = :id
                """.trimIndent(),
            ).param("id", billId)
            .param("subtotal", totals.subtotal)
            .param("discount", totals.discountTotal)
            .param("tax", totals.taxTotal)
            .param("service", totals.serviceCharge)
            .param("total", totals.total)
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

    fun billsOf(sessionId: UUID): List<BillRow> {
        val lines =
            jdbc
                .sql(
                    """
                    SELECT bl.* FROM bill_line bl
                    JOIN bill b ON b.id = bl.bill_id
                    WHERE b.session_id = :session
                    """.trimIndent(),
                ).param("session", sessionId)
                .query { rs, _ ->
                    rs.getObject("bill_id", UUID::class.java) to
                        BillLineRow(rs.getObject("order_line_id", UUID::class.java), rs.getBigDecimal("quantity_share"))
                }.list()
                .groupBy({ it.first }, { it.second })

        val payments =
            jdbc
                .sql(
                    """
                    SELECT p.* FROM payment p
                    JOIN bill b ON b.id = p.bill_id
                    WHERE b.session_id = :session AND p.status = 'CAPTURED'
                    ORDER BY p.created_at
                    """.trimIndent(),
                ).param("session", sessionId)
                .query { rs, _ -> rs.getObject("bill_id", UUID::class.java) to mapPayment(rs) }
                .list()
                .groupBy({ it.first }, { it.second })

        return jdbc
            .sql("SELECT * FROM bill WHERE session_id = :session ORDER BY bill_no")
            .param("session", sessionId)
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
                    lines = lines[id].orEmpty(),
                    payments = payments[id].orEmpty(),
                )
            }.list()
    }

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
            ).param("id", Uuid7.generate())
            .param("restaurant", restaurantId)
            .param("bill", billId)
            .param("line", orderLineId)
            .param("kind", discount.kind.name)
            .param("value", discount.value)
            .param("reason", discount.reason)
            .param("by", authorizedBy)
            .update()
    }

    fun discountsFor(billId: UUID): List<Discount> =
        jdbc
            .sql(
                """
                SELECT * FROM discount
                WHERE bill_id = :bill
                   OR order_line_id IN (SELECT order_line_id FROM bill_line WHERE bill_id = :bill)
                """.trimIndent(),
            ).param("bill", billId)
            .query { rs, _ ->
                Discount(
                    kind = DiscountKind.valueOf(rs.getString("kind")),
                    value = rs.getBigDecimal("value"),
                    reason = rs.getString("reason"),
                    orderLineId = rs.getObject("order_line_id", UUID::class.java),
                )
            }.list()

    fun recordPayment(
        billId: UUID,
        method: String,
        amount: BigDecimal,
        tendered: BigDecimal?,
        change: BigDecimal?,
        reference: String?,
        receivedBy: UUID,
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO payment (id, bill_id, method, amount, tendered, change_given, reference, received_by)
                VALUES (:id, :bill, :method, :amount, :tendered, :change, :reference, :by)
                """.trimIndent(),
            ).param("id", id)
            .param("bill", billId)
            .param("method", method)
            .param("amount", amount)
            .param("tendered", tendered)
            .param("change", change)
            .param("reference", reference)
            .param("by", receivedBy)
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
        )
}

data class ReceiptRow(
    val id: UUID,
    val billId: UUID,
    val number: String,
    val issuedAt: Instant,
    val document: String,
    val reprintCount: Int,
)
