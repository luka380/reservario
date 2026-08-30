package com.reservario.ordering.application

import com.reservario.ordering.domain.LineStatus
import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.OrderLine
import com.reservario.ordering.infrastructure.MenuRepository
import com.reservario.ordering.infrastructure.OrderingEventPublisher
import com.reservario.ordering.infrastructure.Session
import com.reservario.ordering.infrastructure.SessionRepository
import com.reservario.ordering.infrastructure.SessionTable
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class NewLine(
    val menuItemId: UUID,
    val quantity: BigDecimal,
    val courseNo: Int = 1,
    val note: String? = null,
    val modifierOptionIds: List<UUID> = emptyList(),
)

@Service
class OrderAppService(
    private val sessions: SessionRepository,
    private val menu: MenuRepository,
    private val permissions: PermissionEvaluator,
    private val events: OrderingEventPublisher,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Opens the sitting.
     *
     * A reservation seats one party: the unique index makes a redelivered 'seated' event a
     * no-op rather than a second session on the same table.
     */
    fun open(
        restaurantId: UUID,
        reservationId: UUID?,
        tables: List<SessionTable>,
        guestCount: Int,
        openedBy: UUID,
    ): Session =
        transactions.execute {
            reservationId?.let { sessions.findByReservation(it) }?.let { return@execute it }
            if (tables.isEmpty()) throw DomainError.Invalid("tableUnitIds", "Sesija mora imati bar jedan sto")

            val session =
                Session(
                    id = Uuid7.generate(),
                    restaurantId = restaurantId,
                    reservationId = reservationId,
                    guestCount = guestCount.coerceAtLeast(1),
                    status = "OPEN",
                    openedAt = Instant.now(clock),
                    closedAt = null,
                    version = 0,
                    tables = tables,
                )
            sessions.open(session, openedBy)
            val opened = sessions.require(session.id)
            events.sessionChanged(opened, "opened")
            log.info("session {} opened on {}", opened.id, tables.joinToString { it.label })
            opened
        }!!

    fun get(id: UUID): Session = sessions.require(id)

    fun openSessions(
        caller: AccessToken,
        restaurantId: UUID,
    ): List<Session> {
        permissions.require(caller, "order:create", restaurantId)
        return sessions.openSessions(restaurantId)
    }

    fun move(
        caller: AccessToken,
        sessionId: UUID,
        tables: List<SessionTable>,
    ): Session =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "order:modify", session.restaurantId)
            if (tables.isEmpty()) throw DomainError.Invalid("tableUnitIds", "Sesija mora imati bar jedan sto")
            sessions.replaceTables(sessionId, tables)
            val moved = sessions.require(sessionId)
            events.sessionChanged(moved, "moved")
            moved
        }!!

    fun addLines(
        caller: AccessToken,
        sessionId: UUID,
        lines: List<NewLine>,
    ): Session =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "order:create", session.restaurantId)
            if (lines.isEmpty()) throw DomainError.Invalid("lines", "Nema stavki za dodavanje")

            val at = Instant.now(clock)
            val orderId = sessions.currentOrder(sessionId, caller.subject, caller.displayName)

            val added =
                lines.map { requested ->
                    if (requested.quantity.signum() <= 0) {
                        throw DomainError.Invalid("quantity", "Količina mora biti veća od nule")
                    }
                    val item = menu.requireOrderable(session.restaurantId, requested.menuItemId, at)
                    val options = menu.modifierOptions(requested.modifierOptionIds)
                    menu.validateModifiers(item.id, options)

                    // Price, name and tax are copied onto the line here and never read again:
                    // tomorrow's price change must not alter tonight's bill.
                    OrderLine(
                        id = Uuid7.generate(),
                        menuItemId = item.id,
                        itemName = item.name,
                        unitPrice = item.price,
                        taxPercent = item.taxPercent,
                        quantity = requested.quantity,
                        courseNo = requested.courseNo.coerceAtLeast(1),
                        note = requested.note,
                        modifiers = menu.toLineModifiers(options),
                    ).also { sessions.addLine(orderId, it, caller.subject) }
                }

            val updated = sessions.require(sessionId)
            events.linesAdded(
                updated,
                added.map { it.itemName },
                added.fold(Money.ZERO) { running, line -> running.add(line.gross()) },
            )
            updated
        }!!

    fun updateLine(
        caller: AccessToken,
        sessionId: UUID,
        lineId: UUID,
        quantity: BigDecimal?,
        note: String?,
    ): Session =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "order:modify", session.restaurantId)
            requireLineInSession(sessionId, lineId)
            sessions.updateLine(lineId, quantity, note)
            sessions.require(sessionId)
        }!!

    /**
     * Voids a line.
     *
     * Behind its own permission because a void is how a till is stolen from: the item was
     * made, and somebody has to answer for removing it from the bill. The line stays, with
     * the reason and who authorised it.
     */
    fun voidLine(
        caller: AccessToken,
        sessionId: UUID,
        lineId: UUID,
        reason: String,
    ): Session =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "order:void", session.restaurantId)
            if (reason.isBlank()) throw DomainError.Invalid("reason", "Storniranje zahteva razlog")
            requireLineInSession(sessionId, lineId)

            val line = session.allLines().first { it.id == lineId }
            if (sessions.voidLine(lineId, reason, caller.subject, Instant.now(clock)) == 0) {
                throw DomainError.Conflict("Stavka je već stornirana")
            }
            val updated = sessions.require(sessionId)
            events.lineVoided(updated, line.itemName, reason, caller.displayName)
            updated
        }!!

    fun fireCourse(
        caller: AccessToken,
        sessionId: UUID,
        courseNo: Int,
    ): Session =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "order:modify", session.restaurantId)
            val fired = sessions.fireCourse(sessionId, courseNo)
            if (fired == 0) throw DomainError.Conflict("Nema stavki u toj rundi koje čekaju")
            val updated = sessions.require(sessionId)
            events.courseFired(updated, courseNo)
            updated
        }!!

    fun serveLine(
        caller: AccessToken,
        sessionId: UUID,
        lineId: UUID,
    ): Session =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "order:modify", session.restaurantId)
            requireLineInSession(sessionId, lineId)
            sessions.setLineStatus(lineId, LineStatus.SERVED)
            sessions.require(sessionId)
        }!!

    private fun requireLineInSession(
        sessionId: UUID,
        lineId: UUID,
    ) {
        if (!sessions.lineBelongsToSession(sessionId, lineId)) {
            throw DomainError.NotFound("order line", lineId.toString())
        }
    }
}
