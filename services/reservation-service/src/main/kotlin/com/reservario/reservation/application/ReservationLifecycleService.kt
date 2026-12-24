package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationCode
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.domain.ReservationTable
import com.reservario.reservation.domain.TurnTime
import com.reservario.reservation.infrastructure.GuestRepository
import com.reservario.reservation.infrastructure.Occupancy
import com.reservario.reservation.infrastructure.ReleasedBlock
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReservationEventPublisher
import com.reservario.reservation.infrastructure.ReservationRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** What to change about a booking. Null leaves that part alone. */
data class ReservationChange(
    val seatingAt: Instant? = null,
    val partySize: Int? = null,
    val guestNote: String? = null,
    val staffNote: String? = null,
)

/**
 * Everything that happens to a reservation after it exists.
 *
 * Transactions are managed explicitly for the same reason as in [BookingService]: what a refused
 * claim has written must be gone before other times are suggested.
 */
@Service
class ReservationLifecycleService(
    private val reservations: ReservationRepository,
    private val replica: ReplicaRepository,
    private val guests: GuestRepository,
    private val events: ReservationEventPublisher,
    private val doors: Doors,
    transactions: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val planner = SeatingPlanner(replica, reservations, clock)
    private val transactions = TableTransactions(transactions)

    fun get(id: UUID): Reservation = reservations.require(id)

    /** The booking with this code, or null. Whether the caller may see it is theirs to check. */
    fun getByCode(code: String): Reservation? = ReservationCode.normalise(code)?.let(reservations::findByCode)

    /**
     * The party has sat down.
     *
     * If they came early the table is theirs from now, for as long as such a visit lasts: until
     * then it was on sale up to the hour they had booked. Refused while somebody is still there.
     */
    fun seat(id: UUID): Reservation =
        transactions.execute {
            doors.requireOpen(reservations.require(id).restaurantId)
            val reservation = reservations.require(id)
            reservation.status.require(ReservationStatus.SEATED)
            val now = Instant.now(clock)
            if (now.isBefore(reservation.seatingAt)) seatEarly(reservation, now)
            reservations.updateStatus(id, ReservationStatus.SEATED, now)
            val seated = reservations.require(id)
            events.reservationChanged(seated, "seated")
            seated
        }

    /**
     * Lets a guest who is waiting know that they can come in.
     *
     * Pressing it again tells them again: they may have wandered off.
     */
    fun tableReady(id: UUID): Reservation =
        transactions.execute {
            val reservation = reservations.require(id)
            if (reservation.status != ReservationStatus.CONFIRMED) {
                throw DomainError.Conflict("Rezervacija je ${reservation.status.label}")
            }
            val reachable = !reservation.contactEmail.isNullOrBlank() || reservation.guestId?.let(guests::find)?.userId != null
            if (!reachable) throw DomainError.Conflict("Gost nije ostavio email ni nalog. Pozovite ga telefonom.")
            reservations.markTableReady(id, Instant.now(clock))
            val told = reservations.require(id)
            events.reservationChanged(told, "table_ready")
            told
        }

    /** The bill is closed, so the party has left. Null when that is already known here. */
    fun followClosedBill(id: UUID): Reservation? = if (reservations.find(id)?.status == ReservationStatus.SEATED) complete(id) else null

    private fun seatEarly(
        reservation: Reservation,
        now: Instant,
    ) {
        if (now.isBefore(reservation.seatingAt.minus(EARLIEST))) {
            throw DomainError.Conflict("Do rezervisanog termina ima još više od ${EARLIEST.toHours()} sati")
        }
        val turn = Duration.ofMinutes(reservation.turnMinutes.toLong())
        reservations.takeEarly(reservation.id, now, now.plus(turn))
    }

    /** The party has left, so the table is free now rather than when their booking would have ended. */
    fun complete(id: UUID): Reservation =
        transactions.execute {
            val reservation = reservations.require(id)
            reservation.status.require(ReservationStatus.COMPLETED)

            val now = Instant.now(clock)
            reservations.updateStatus(id, ReservationStatus.COMPLETED, now)
            reservations.releaseFor(id, now)
            reservation.guestId?.let(guests::recordVisit)
            val completed = reservations.require(id)
            events.reservationChanged(completed, "completed")
            completed
        }

    /**
     * Cancelling frees the table at once.
     *
     * The occupancy row is marked released rather than deleted, so the evening's history still
     * shows that this party had held the table.
     */
    fun cancel(
        id: UUID,
        reason: String?,
        cancelledBy: UUID?,
        byStaff: Boolean = true,
    ): Reservation =
        transactions.execute {
            BookingText.note("reason", reason)
            val reservation = reservations.require(id)
            if (reservation.status == ReservationStatus.CANCELLED) return@execute reservation
            requireChangeable(reservation, byStaff)
            reservation.status.require(ReservationStatus.CANCELLED)

            val now = Instant.now(clock)
            reservations.updateStatus(id, ReservationStatus.CANCELLED, now, reason, cancelledBy)
            reservations.releaseFor(id, now)
            val cancelled = reservations.require(id)
            events.reservationChanged(cancelled, "cancelled")
            log.info("reservation {} cancelled, tables released", cancelled.code)
            cancelled
        }

    /** The restaurant has closed for good, so nobody may be left coming to a door that will not open. */
    fun cancelEverybodyExpectedAt(restaurantId: UUID) {
        reservations.confirmedAt(restaurantId).forEach {
            val reason = if (it.language == "en") "The restaurant has closed for good." else "Restoran je zauvek zatvoren."
            cancel(it.id, reason, cancelledBy = null)
        }
    }

    fun markNoShow(id: UUID): Reservation =
        transactions.execute {
            val reservation = reservations.require(id)
            reservation.status.require(ReservationStatus.NO_SHOW)

            val now = Instant.now(clock)
            if (now.isBefore(reservation.seatingAt)) throw DomainError.Conflict("Termin još nije počeo")
            reservations.updateStatus(id, ReservationStatus.NO_SHOW, now)
            reservations.releaseFor(id, now)
            reservation.guestId?.let(guests::recordNoShow)
            val noShow = reservations.require(id)
            events.reservationChanged(noShow, "no_show")
            noShow
        }

    /** They came after all. The table is theirs again, unless somebody has taken it since. */
    fun reinstate(id: UUID): Reservation =
        transactions.execute {
            val reservation = reservations.require(id)
            if (replica.restaurantForChange(reservation.restaurantId)?.status == "RETIRED") {
                throw DomainError.Conflict("Restoran je zauvek zatvoren")
            }
            if (reservation.status != ReservationStatus.NO_SHOW) throw DomainError.Conflict("Rezervacija je ${reservation.status.label}")
            val now = Instant.now(clock)
            if (!reservation.endsAt.isAfter(now)) throw DomainError.Conflict("Termin je već prošao")
            occupyAll(reservation, reservation.tables.map { it.unitId }, now, reservation.endsAt)
            reservations.updateStatus(id, ReservationStatus.CONFIRMED, now)
            reservation.guestId?.let(guests::forgiveNoShow)
            reservations.require(id).also { events.reservationChanged(it, "reinstated") }
        }

    /**
     * Changes when a party comes, how many they are, or what they asked for.
     *
     * The result has to be a booking that could have been made that way in the first place, so
     * it goes through the same planner. The party keeps its table when that still works.
     */
    fun modify(
        id: UUID,
        change: ReservationChange,
        byStaff: Boolean,
        expectedVersion: Int,
    ): Reservation {
        BookingText.note("guestNote", change.guestNote)
        BookingText.note("staffNote", change.staffNote)
        val before = reservations.require(id)
        val wanted =
            SeatingRequest(
                restaurantId = before.restaurantId,
                seatingAt = change.seatingAt ?: before.seatingAt,
                partySize = change.partySize ?: before.partySize,
                byStaff = byStaff,
                currentUnitIds = before.tables.map { it.unitId },
                reservationId = id,
            )
        return try {
            transactions.execute { apply(id, change, wanted, expectedVersion) }
        } catch (taken: DomainError.SlotTaken) {
            throw DomainError.SlotTaken(transactions.execute { planner.alternatives(wanted) }).apply { initCause(taken) }
        }
    }

    private fun apply(
        id: UUID,
        change: ReservationChange,
        wanted: SeatingRequest,
        expectedVersion: Int,
    ): Reservation {
        val reservation = reservations.require(id)
        requireChangeable(reservation, wanted.byStaff)
        val sameSeating = wanted.seatingAt == reservation.seatingAt && wanted.partySize == reservation.partySize
        val seating =
            when {
                sameSeating -> Seating(reservation.businessDate, reservation.endsAt, reservation.turnMinutes, wanted.currentUnitIds)
                reservation.status == ReservationStatus.SEATED -> stayPut(reservation, wanted)
                else -> reseat(reservation, wanted)
            }
        reservations.reschedule(
            id = id,
            businessDate = seating.businessDate,
            seatingAt = wanted.seatingAt,
            endsAt = seating.endsAt,
            partySize = wanted.partySize,
            turnMinutes = seating.turnMinutes,
            guestNote = change.guestNote,
            staffNote = change.staffNote.takeIf { wanted.byStaff },
            expectedVersion = expectedVersion,
        )
        val modified = reservations.require(id)
        events.reservationChanged(modified, "modified")
        return modified
    }

    /** A guest may change their mind until they are due; after that it is between them and the host. */
    private fun requireChangeable(
        reservation: Reservation,
        byStaff: Boolean,
    ) {
        if (!reservation.status.isOpen) {
            throw DomainError.Conflict("Rezervacija je ${reservation.status.label} i ne može se menjati")
        }
        val due = reservation.status == ReservationStatus.SEATED || !reservation.seatingAt.isAfter(Instant.now(clock))
        if (!byStaff && due) throw DomainError.Conflict("Termin je već počeo. Pozovite restoran.")
    }

    private fun reseat(
        reservation: Reservation,
        wanted: SeatingRequest,
    ): Seating {
        // Released before planning, so the party's own table counts as free to it.
        reservations.releaseFor(reservation.id, Instant.now(clock))
        val seating = planner.plan(wanted)
        occupyAll(reservation, seating.unitIds, wanted.seatingAt, seating.endsAt)
        if (seating.unitIds.toSet() != wanted.currentUnitIds.toSet()) {
            reservations.replaceTables(reservation.id, tablesFor(seating.unitIds))
        }
        return seating
    }

    /**
     * People already eating are not sent to another table because one more joined them. Nor does
     * the table change hands: it is theirs until they go.
     */
    private fun stayPut(
        reservation: Reservation,
        wanted: SeatingRequest,
    ): Seating {
        if (wanted.seatingAt != reservation.seatingAt) throw DomainError.Conflict("Gosti su već za stolom")
        if (wanted.partySize < 1) throw DomainError.Invalid("partySize", "Najmanji broj gostiju je 1")
        return Seating(reservation.businessDate, reservation.endsAt, reservation.turnMinutes, wanted.currentUnitIds)
    }

    private fun occupyAll(
        reservation: Reservation,
        unitIds: List<UUID>,
        from: Instant,
        to: Instant,
    ) = reservations.occupy(
        unitIds.map { unitId ->
            Occupancy(
                restaurantId = reservation.restaurantId,
                unitId = unitId,
                from = from,
                to = to,
                kind = "RESERVATION",
                reservationId = reservation.id,
            )
        },
    )

    private fun tablesFor(unitIds: List<UUID>): List<ReservationTable> {
        val labels = replica.unitLabels(unitIds)
        return unitIds.map { unitId ->
            val (tableLabel, unitLabel) = labels.getValue(unitId)
            ReservationTable(unitId, tableLabel, unitLabel)
        }
    }

    /**
     * Replaces the tables a reservation holds. Merge, divide and move are all this one call.
     *
     * Merging is two units instead of one; dividing is a unit of a table whose other unit is
     * held by somebody else; moving is different units entirely. The exclusion constraint
     * settles all three the same way, so none of them needs its own code path.
     */
    fun assignTables(
        id: UUID,
        unitIds: List<UUID>,
    ): Reservation {
        if (unitIds.isEmpty()) throw DomainError.Invalid("tableUnitIds", "Rezervacija mora imati bar jedan sto")

        return transactions.execute {
            val reservation = reservations.require(id)
            if (!reservation.status.isOpen) {
                throw DomainError.Conflict("Rezervacija je ${reservation.status.label}")
            }
            val previousLabels = reservation.tables.map { it.label() }
            val opened = replica.day(reservation.restaurantId, reservation.businessDate)?.openedTables.orEmpty()
            val chosen = planner.requireUnits(reservation.restaurantId, unitIds, opened)
            val heldUntil = reservations.heldUntil(id) ?: reservation.endsAt
            reservations.releaseFor(id, Instant.now(clock))
            val (from, to) =
                if (reservation.status == ReservationStatus.SEATED) {
                    stayFromNow(chosen.map { it.unitId }, heldUntil)
                } else {
                    reservation.seatingAt to reservation.endsAt
                }
            occupyAll(reservation, chosen.map { it.unitId }, from, to)
            reservations.replaceTables(id, chosen.map { ReservationTable(it.unitId, it.tableLabel, it.unitLabel) })
            val reassigned = reservations.require(id)
            val merged = chosen.size > 1
            val divided = chosen.size == 1 && chosen.single().unitLabel != "whole"
            events.tablesReassigned(reassigned, previousLabels, merged, divided)
            reassigned
        }
    }

    /**
     * Somebody already eating needs the other table from now, not from when they sat down, and
     * may have it until the next party is due there.
     */
    private fun stayFromNow(
        unitIds: List<UUID>,
        until: Instant,
    ): Pair<Instant, Instant> {
        val now = Instant.now(clock)
        val shortest = now.plus(SHORTEST_STAY)
        val planned = maxOf(until, shortest)
        val free = unitIds.mapNotNull { reservations.nextOccupied(it, now, planned) }.minOrNull() ?: planned
        return now to maxOf(free, shortest)
    }

    /** Takes a table out of service for a period without inventing a fake reservation. */
    fun blockTables(
        restaurantId: UUID,
        unitIds: List<UUID>,
        from: Instant,
        to: Instant,
        reason: String?,
        by: UUID?,
    ) {
        if (unitIds.isEmpty()) throw DomainError.Invalid("tableUnitIds", "Izaberite bar jedan sto")
        BookingText.note("reason", reason)
        if (!to.isAfter(from)) throw DomainError.Invalid("to", "Period mora trajati duže od nula minuta")
        if (!to.isAfter(Instant.now(clock))) throw DomainError.Invalid("to", "Period je već prošao")
        transactions.execute {
            val units = planner.requireUnits(restaurantId, unitIds)
            reservations.occupy(
                units.map { unit ->
                    Occupancy(
                        restaurantId = restaurantId,
                        unitId = unit.unitId,
                        from = from,
                        to = to,
                        kind = "BLOCK",
                        reason = reason,
                        createdBy = by,
                    )
                },
            )
            events.tableBlocked(restaurantId, units.map { it.tableLabel }.distinct(), reason)
        }
    }

    fun releaseBlock(
        restaurantId: UUID,
        occupancyId: UUID,
    ): ReleasedBlock =
        transactions.execute {
            val released =
                reservations.releaseBlock(restaurantId, occupancyId, Instant.now(clock))
                    ?: throw DomainError.NotFound("block", occupancyId.toString())
            events.tableUnblocked(restaurantId, replica.unitLabels(listOf(released.unitId)).values.map { it.first })
            released
        }

    private companion object {
        /** A moved party gets at least this long, however late they were moved. */
        val SHORTEST_STAY: Duration = Duration.ofMinutes(30)

        /** Sooner than this it is tomorrow's party that was tapped by mistake. */
        val EARLIEST: Duration = Duration.ofHours(6)
    }
}
