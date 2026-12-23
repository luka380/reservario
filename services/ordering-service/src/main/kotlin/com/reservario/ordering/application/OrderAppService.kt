package com.reservario.ordering.application

import com.reservario.ordering.domain.LineStatus
import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.OrderLine
import com.reservario.ordering.domain.requireField
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.BillingRepository
import com.reservario.ordering.infrastructure.HouseReplica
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

/** A note that is left alone is not the same as one that is cleared. */
sealed interface NoteChange {
    data object Keep : NoteChange

    data class To(
        val note: String?,
    ) : NoteChange
}

@Service
class OrderAppService(
    private val sessions: SessionRepository,
    private val bills: BillingRepository,
    private val menu: MenuRepository,
    private val houses: HouseReplica,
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
            reservationId?.let { sessions.findByReservation(restaurantId, it) }?.let { return@execute it }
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
        }

    /** People who came without a booking, or whose booking the host seats from the till. */
    fun seat(
        caller: AccessToken,
        restaurantId: UUID,
        reservationId: UUID?,
        tables: List<SessionTable>,
        guestCount: Int,
    ): Session =
        transactions.execute {
            permissions.require(caller, "reservation:seat", restaurantId)
            requireField(guestCount in 1..MAX_GUESTS, "guestCount", "Broj gostiju mora biti od 1 do $MAX_GUESTS")
            requireField(tables.isNotEmpty(), "tableUnitIds", "Izaberite bar jedan sto")
            sessions.lockFloor(restaurantId)
            reservationId?.let { sessions.findByReservation(restaurantId, it) }?.let { return@execute it }
            val here = houses.tables(restaurantId, tables.map { it.unitId }, tables.map { it.label })
            requireFree(restaurantId, here, exceptSession = null)
            open(restaurantId, reservationId, here, guestCount, caller.subject)
        }

    private fun requireFree(
        restaurantId: UUID,
        tables: List<SessionTable>,
        exceptSession: UUID?,
    ) {
        val taken = sessions.takenBy(restaurantId, tables.map { it.unitId }, exceptSession)
        if (taken.isNotEmpty()) throw DomainError.Conflict("Za stolom ${taken.joinToString(" i ")} već neko sedi")
    }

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
            requireField(tables.isNotEmpty(), "tableUnitIds", "Izaberite bar jedan sto")
            sessions.lockFloor(session.restaurantId)
            val here = houses.tables(session.restaurantId, tables.map { it.unitId }, tables.map { it.label })
            requireFree(session.restaurantId, here, exceptSession = sessionId)
            sessions.replaceTables(sessionId, here)
            val moved = sessions.require(sessionId)
            events.sessionChanged(moved, "moved")
            moved
        }

    /** The bill goes where the booking went. Nothing to do for a party that has no bill yet. */
    fun followReservation(
        restaurantId: UUID,
        reservationId: UUID,
        tables: List<SessionTable>,
    ) {
        val found = sessions.findByReservation(restaurantId, reservationId)?.takeIf { it.status == "OPEN" } ?: return
        val session = sessions.requireOpen(found.id)
        if (session.tables.map { it.unitId }.toSet() == tables.map { it.unitId }.toSet()) return
        sessions.replaceTables(session.id, tables)
        events.sessionChanged(sessions.require(session.id), "moved")
    }

    /** The guests want to pay. The floor shows it until they have, or until it is taken back. */
    fun setBillRequested(
        caller: AccessToken,
        sessionId: UUID,
        requested: Boolean,
    ): Session =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "order:create", session.restaurantId)
            if (session.billRequested == requested) return@execute session
            sessions.setBillRequested(sessionId, if (requested) Instant.now(clock) else null)
            val updated = sessions.require(sessionId)
            events.sessionChanged(updated, if (requested) "bill_requested" else "bill_request_withdrawn")
            updated
        }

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
                    requireQuantity(requested.quantity)
                    requireNote(requested.note)
                    val item = menu.requireOrderable(session.restaurantId, requested.menuItemId, at)
                    val options = menu.chosenModifiers(item.id, requested.modifierOptionIds)

                    // Price, name and tax are copied onto the line here and never read again:
                    // tomorrow's price change must not alter tonight's bill.
                    OrderLine(
                        id = Uuid7.generate(),
                        menuItemId = item.id,
                        itemName = item.name,
                        unitPrice = checkNotNull(item.price) { "an orderable item has a price" },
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
        }

    /**
     * Corrects a line the kitchen has not been told about yet.
     *
     * Once it has, the dish is being made: less of it is a void, which somebody answers for, and
     * more of it is another line.
     */
    fun updateLine(
        caller: AccessToken,
        sessionId: UUID,
        lineId: UUID,
        quantity: BigDecimal?,
        change: NoteChange = NoteChange.Keep,
    ): Session =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "order:modify", session.restaurantId)
            val line = requireLine(session, lineId)
            if (line.status != LineStatus.ORDERED) {
                throw DomainError.Conflict("${line.itemName} je već u kuhinji. Stornirajte stavku ili dodajte novu.")
            }
            val wanted = quantity ?: line.quantity
            requireQuantity(wanted)
            val note = if (change is NoteChange.To) change.note else line.note
            requireNote(note)

            sessions.updateLine(lineId, wanted, note)
            if (wanted.compareTo(line.quantity) != 0) {
                followOnBill(session, line, wanted)
                events.lineChanged(session, line.itemName, line.quantity, wanted)
            }
            sessions.require(sessionId)
        }

    /** What is on the bill is what was ordered, so when one changes the other does with it. */
    private fun followOnBill(
        session: Session,
        line: OrderLine,
        quantity: BigDecimal,
    ) {
        val holding = requireUnpaid(session, line)
        if (holding.size > 1) {
            throw DomainError.Conflict("${line.itemName} je podeljeno na više računa. Spojite račune, pa menjajte količinu.")
        }
        holding.singleOrNull()?.let { bills.assign(it.id, line.id, quantity) }
    }

    /** The bills a line is on, once it is sure that nobody has paid for any of it. */
    private fun requireUnpaid(
        session: Session,
        line: OrderLine,
    ): List<BillRow> {
        val holding = bills.billsOf(session.id).filter { bill -> bill.lines.any { it.orderLineId == line.id } }
        if (holding.any { !it.isOpen || it.payments.isNotEmpty() }) {
            throw DomainError.Conflict("${line.itemName} je na računu na kojem je već nešto plaćeno")
        }
        return holding
    }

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
            requireField(reason.isNotBlank(), "reason", "Storniranje zahteva razlog")
            val line = requireLine(session, lineId)
            requireUnpaid(session, line)
            if (sessions.voidLine(lineId, reason, caller.subject, Instant.now(clock)) == 0) {
                throw DomainError.Conflict("Stavka je već stornirana")
            }
            val updated = sessions.require(sessionId)
            events.lineVoided(updated, line.itemName, reason, caller.displayName)
            updated
        }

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
        }

    fun serveLine(
        caller: AccessToken,
        sessionId: UUID,
        lineId: UUID,
    ): Session =
        transactions.execute {
            val session = sessions.requireOpen(sessionId)
            permissions.require(caller, "order:modify", session.restaurantId)
            requireLine(session, lineId)
            sessions.setLineStatus(lineId, LineStatus.SERVED)
            sessions.require(sessionId)
        }

    private fun requireLine(
        session: Session,
        lineId: UUID,
    ): OrderLine = session.allLines().firstOrNull { it.id == lineId } ?: throw DomainError.NotFound("order line", lineId.toString())

    private fun requireQuantity(quantity: BigDecimal) =
        requireField(
            quantity.signum() > 0 && quantity <= MAX_QUANTITY,
            "quantity",
            "Količina mora biti od 1 do ${MAX_QUANTITY.toPlainString()}",
        )

    private fun requireNote(note: String?) = requireField(note.orEmpty().length <= MAX_NOTE, "note", "Napomena je predugačka")

    private companion object {
        const val MAX_GUESTS = 200
        const val MAX_NOTE = 200
        val MAX_QUANTITY = BigDecimal("999")
    }
}
