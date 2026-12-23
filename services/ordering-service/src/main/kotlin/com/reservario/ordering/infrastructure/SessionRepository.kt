package com.reservario.ordering.infrastructure

import com.reservario.ordering.domain.LineModifier
import com.reservario.ordering.domain.LineStatus
import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.OrderLine
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.core.sql.SqlArrays
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class SessionTable(
    val unitId: UUID,
    val label: String,
)

data class SessionOrder(
    val id: UUID,
    val orderNo: Int,
    val serverName: String,
    val status: String,
    val lines: List<OrderLine> = emptyList(),
)

data class Session(
    val id: UUID,
    val restaurantId: UUID,
    val reservationId: UUID?,
    val guestCount: Int,
    val status: String,
    val openedAt: Instant,
    val closedAt: Instant?,
    val version: Int,
    val currency: String = Money.DEFAULT_CURRENCY,
    /** The guests have asked to pay. */
    val billRequested: Boolean = false,
    val tables: List<SessionTable> = emptyList(),
    val orders: List<SessionOrder> = emptyList(),
) {
    fun allLines(): List<OrderLine> = orders.flatMap { it.lines }
}

@Repository
class SessionRepository(
    private val jdbc: JdbcClient,
) {
    fun open(
        session: Session,
        openedBy: UUID,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO table_session (id, restaurant_id, reservation_id, guest_count, opened_by, status)
                VALUES (:id, :restaurant, :reservation, :guests, :by, 'OPEN')
                """.trimIndent(),
            ).param("id", session.id)
            .param("restaurant", session.restaurantId)
            .param("reservation", session.reservationId)
            .param("guests", session.guestCount)
            .param("by", openedBy)
            .update()
        replaceTables(session.id, session.tables)
    }

    fun replaceTables(
        sessionId: UUID,
        tables: List<SessionTable>,
    ) {
        jdbc.sql("DELETE FROM table_session_unit WHERE session_id = :id").param("id", sessionId).update()
        tables.forEach { table ->
            jdbc
                .sql(
                    """
                    INSERT INTO table_session_unit (session_id, table_unit_id, table_label)
                    VALUES (:session, :unit, :label)
                    """.trimIndent(),
                ).param("session", sessionId)
                .param("unit", table.unitId)
                .param("label", table.label)
                .update()
        }
    }

    fun findByReservation(
        restaurantId: UUID,
        reservationId: UUID,
    ): Session? =
        jdbc
            .sql("$SESSIONS WHERE s.restaurant_id = :restaurant AND s.reservation_id = :id")
            .param("restaurant", restaurantId)
            .param("id", reservationId)
            .query(::mapSession)
            .optional()
            .orElse(null)
            ?.let { hydrate(listOf(it)).single() }

    fun find(id: UUID): Session? =
        jdbc
            .sql("$SESSIONS WHERE s.id = :id")
            .param("id", id)
            .query(::mapSession)
            .optional()
            .orElse(null)
            ?.let { hydrate(listOf(it)).single() }

    fun require(id: UUID): Session = find(id) ?: throw DomainError.NotFound("session", id.toString())

    /**
     * The table, for changing it.
     *
     * Holds the row until the transaction ends. Two people at two tills otherwise each work out
     * the same bill from what was there before the other one touched it.
     */
    fun requireOpen(id: UUID): Session {
        lock(id)
        val session = require(id)
        if (session.status != "OPEN") throw DomainError.Conflict("Sto je već zatvoren")
        return session
    }

    fun lock(id: UUID) {
        jdbc
            .sql("SELECT id FROM table_session WHERE id = :id FOR UPDATE")
            .param("id", id)
            .query(UUID::class.java)
            .optional()
    }

    /** Makes seatings at one restaurant take turns, so that a table is not opened twice at once. */
    fun lockFloor(restaurantId: UUID) {
        jdbc
            .sql("SELECT pg_advisory_xact_lock(hashtextextended(:restaurant, 0))")
            .param("restaurant", restaurantId.toString())
            .query { _, _ -> true }
            .list()
    }

    /** Which of [unitIds] somebody is already sitting at, by label. */
    fun takenBy(
        restaurantId: UUID,
        unitIds: List<UUID>,
        exceptSession: UUID? = null,
    ): List<String> =
        jdbc
            .sql(
                """
                SELECT DISTINCT u.table_label FROM table_session_unit u
                JOIN table_session s ON s.id = u.session_id
                WHERE s.restaurant_id = :restaurant AND s.status = 'OPEN'
                  AND u.table_unit_id = ANY(CAST(:units AS uuid[]))
                  AND s.id IS DISTINCT FROM CAST(:except AS uuid)
                ORDER BY u.table_label
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("units", SqlArrays.uuids(unitIds))
            .param("except", exceptSession)
            .query(String::class.java)
            .list()
            .filterNotNull()

    fun setBillRequested(
        id: UUID,
        at: Instant?,
    ) {
        jdbc
            .sql("UPDATE table_session SET bill_requested_at = :at, version = version + 1 WHERE id = :id")
            .param("id", id)
            .param("at", at?.let(Timestamp::from))
            .update()
    }

    fun openSessions(restaurantId: UUID): List<Session> =
        jdbc
            .sql("$SESSIONS WHERE s.restaurant_id = :restaurant AND s.status = 'OPEN' ORDER BY s.opened_at")
            .param("restaurant", restaurantId)
            .query(::mapSession)
            .list()
            .let(::hydrate)

    fun close(
        id: UUID,
        at: Instant,
    ) {
        jdbc
            .sql(
                """
                UPDATE table_session SET status = 'CLOSED', closed_at = :at, version = version + 1
                WHERE id = :id AND status = 'OPEN'
                """.trimIndent(),
            ).param("id", id)
            .param("at", Timestamp.from(at))
            .update()
        jdbc
            .sql("UPDATE pos_order SET status = 'CLOSED', closed_at = :at WHERE session_id = :id AND status = 'OPEN'")
            .param("id", id)
            .param("at", Timestamp.from(at))
            .update()
    }

    /** The order a server adds to, opened on their first line of the sitting. */
    fun currentOrder(
        sessionId: UUID,
        serverUserId: UUID,
        serverName: String,
    ): UUID {
        val existing =
            jdbc
                .sql(
                    """
                    SELECT id FROM pos_order
                    WHERE session_id = :session AND server_user_id = :server AND status = 'OPEN'
                    ORDER BY order_no DESC LIMIT 1
                    """.trimIndent(),
                ).param("session", sessionId)
                .param("server", serverUserId)
                .query(UUID::class.java)
                .optional()
                .orElse(null)
        if (existing != null) return existing

        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO pos_order (id, session_id, order_no, server_user_id, server_name)
                SELECT :id, :session, coalesce(max(order_no), 0) + 1, :server, :name
                FROM pos_order WHERE session_id = :session
                """.trimIndent(),
            ).param("id", id)
            .param("session", sessionId)
            .param("server", serverUserId)
            .param("name", serverName)
            .update()
        return id
    }

    fun addLine(
        orderId: UUID,
        line: OrderLine,
        createdBy: UUID,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO order_line (id, order_id, menu_item_id, item_name, unit_price, tax_percent,
                                        quantity, course_no, status, note, created_by)
                VALUES (:id, :order, :item, :name, :price, :tax, :quantity, :course, :status, :note, :by)
                """.trimIndent(),
            ).param("id", line.id)
            .param("order", orderId)
            .param("item", line.menuItemId)
            .param("name", line.itemName)
            .param("price", line.unitPrice)
            .param("tax", line.taxPercent)
            .param("quantity", line.quantity)
            .param("course", line.courseNo)
            .param("status", line.status.name)
            .param("note", line.note)
            .param("by", createdBy)
            .update()

        line.modifiers.forEach { modifier ->
            jdbc
                .sql(
                    """
                    INSERT INTO order_line_modifier (id, order_line_id, modifier_option_id, name, price_delta)
                    VALUES (:id, :line, :option, :name, :delta)
                    """.trimIndent(),
                ).param("id", Uuid7.generate())
                .param("line", line.id)
                .param("option", modifier.optionId)
                .param("name", modifier.name)
                .param("delta", modifier.priceDelta)
                .update()
        }
    }

    fun updateLine(
        lineId: UUID,
        quantity: BigDecimal,
        note: String?,
    ) {
        jdbc
            .sql("UPDATE order_line SET quantity = :quantity, note = :note WHERE id = :id AND status <> 'VOID'")
            .param("id", lineId)
            .param("quantity", quantity)
            .param("note", note)
            .update()
    }

    /** Voiding never removes the line: the kitchen made it, and the record should say so. */
    fun voidLine(
        lineId: UUID,
        reason: String,
        by: UUID,
        at: Instant,
    ): Int =
        jdbc
            .sql(
                """
                UPDATE order_line
                SET status = 'VOID', void_reason = :reason, voided_by = :by, voided_at = :at
                WHERE id = :id AND status <> 'VOID'
                """.trimIndent(),
            ).param("id", lineId)
            .param("reason", reason)
            .param("by", by)
            .param("at", Timestamp.from(at))
            .update()

    fun setLineStatus(
        lineId: UUID,
        status: LineStatus,
    ): Int =
        jdbc
            .sql("UPDATE order_line SET status = :status WHERE id = :id AND status <> 'VOID'")
            .param("id", lineId)
            .param("status", status.name)
            .update()

    fun fireCourse(
        sessionId: UUID,
        courseNo: Int,
    ): Int =
        jdbc
            .sql(
                """
                UPDATE order_line SET status = 'FIRED'
                WHERE status = 'ORDERED' AND course_no = :course
                  AND order_id IN (SELECT id FROM pos_order WHERE session_id = :session)
                """.trimIndent(),
            ).param("session", sessionId)
            .param("course", courseNo)
            .update()

    /**
     * Fills sessions out with their tables and the orders placed at them.
     *
     * All of them at once, so the floor's list costs the same handful of queries on a quiet
     * afternoon and on a Saturday night.
     */
    private fun hydrate(sessions: List<Session>): List<Session> {
        if (sessions.isEmpty()) return emptyList()
        val ids = SqlArrays.uuids(sessions.map { it.id })
        val tables = tablesOf(ids)
        val orders = ordersOf(ids)
        return sessions.map { it.copy(tables = tables[it.id].orEmpty(), orders = orders[it.id].orEmpty()) }
    }

    private fun tablesOf(sessionIds: String): Map<UUID, List<SessionTable>> =
        jdbc
            .sql(
                """
                SELECT * FROM table_session_unit
                WHERE session_id = ANY(CAST(:ids AS uuid[]))
                ORDER BY table_label
                """.trimIndent(),
            ).param("ids", sessionIds)
            .query { rs, _ ->
                rs.getObject("session_id", UUID::class.java) to
                    SessionTable(rs.getObject("table_unit_id", UUID::class.java), rs.getString("table_label"))
            }.list()
            .groupBy({ it.first }, { it.second })

    private fun modifiersOf(sessionIds: String): Map<UUID, List<LineModifier>> =
        jdbc
            .sql(
                """
                SELECT m.* FROM order_line_modifier m
                JOIN order_line l ON l.id = m.order_line_id
                JOIN pos_order o ON o.id = l.order_id
                WHERE o.session_id = ANY(CAST(:ids AS uuid[]))
                """.trimIndent(),
            ).param("ids", sessionIds)
            .query { rs, _ ->
                rs.getObject("order_line_id", UUID::class.java) to
                    LineModifier(
                        optionId = rs.getObject("modifier_option_id", UUID::class.java),
                        name = rs.getString("name"),
                        priceDelta = rs.getBigDecimal("price_delta"),
                    )
            }.list()
            .groupBy({ it.first }, { it.second })

    private fun linesOf(sessionIds: String): Map<UUID, List<OrderLine>> {
        val modifiers = modifiersOf(sessionIds)
        return jdbc
            .sql(
                """
                SELECT l.* FROM order_line l
                JOIN pos_order o ON o.id = l.order_id
                WHERE o.session_id = ANY(CAST(:ids AS uuid[]))
                ORDER BY l.course_no, l.created_at
                """.trimIndent(),
            ).param("ids", sessionIds)
            .query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                rs.getObject("order_id", UUID::class.java) to
                    OrderLine(
                        id = id,
                        menuItemId = rs.getObject("menu_item_id", UUID::class.java),
                        itemName = rs.getString("item_name"),
                        unitPrice = rs.getBigDecimal("unit_price"),
                        taxPercent = rs.getBigDecimal("tax_percent"),
                        quantity = rs.getBigDecimal("quantity"),
                        courseNo = rs.getInt("course_no"),
                        status = LineStatus.valueOf(rs.getString("status")),
                        note = rs.getString("note"),
                        voidReason = rs.getString("void_reason"),
                        modifiers = modifiers[id].orEmpty(),
                    )
            }.list()
            .groupBy({ it.first }, { it.second })
    }

    private fun ordersOf(sessionIds: String): Map<UUID, List<SessionOrder>> {
        val lines = linesOf(sessionIds)
        return jdbc
            .sql("SELECT * FROM pos_order WHERE session_id = ANY(CAST(:ids AS uuid[])) ORDER BY order_no")
            .param("ids", sessionIds)
            .query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                rs.getObject("session_id", UUID::class.java) to
                    SessionOrder(
                        id = id,
                        orderNo = rs.getInt("order_no"),
                        serverName = rs.getString("server_name"),
                        status = rs.getString("status"),
                        lines = lines[id].orEmpty(),
                    )
            }.list()
            .groupBy({ it.first }, { it.second })
    }

    @Suppress("UNUSED_PARAMETER")
    private fun mapSession(
        rs: java.sql.ResultSet,
        rowNum: Int,
    ) = Session(
        id = rs.getObject("id", UUID::class.java),
        restaurantId = rs.getObject("restaurant_id", UUID::class.java),
        reservationId = rs.getObject("reservation_id", UUID::class.java),
        guestCount = rs.getInt("guest_count"),
        status = rs.getString("status"),
        openedAt = rs.getTimestamp("opened_at").toInstant(),
        closedAt = rs.getTimestamp("closed_at")?.toInstant(),
        version = rs.getInt("version"),
        currency = rs.getString("currency"),
        billRequested = rs.getTimestamp("bill_requested_at") != null,
    )

    private companion object {
        /** A sitting is charged in its restaurant's currency. */
        const val SESSIONS =
            "SELECT s.*, coalesce(r.currency, '${Money.DEFAULT_CURRENCY}') AS currency " +
                "FROM table_session s LEFT JOIN rep_restaurant r ON r.id = s.restaurant_id"
    }
}
