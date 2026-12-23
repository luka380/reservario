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
 * Transactions are managed explicitly for the same reason as in [BookingService]: a claim can
 * fail on the exclusion constraint, and once it does no further statement may run on that
 * connection.
 */
@Service
class ReservationLifecycleService(
    private val reservations: ReservationRepository,
    private val replica: ReplicaRepository,
    private val guests: GuestRepository,
    private val events: ReservationEventPublisher,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val planner = SeatingPlanner(replica, reservations, clock)

    fun get(id: UUID): Reservation = reservations.require(id)

    /** The booking with this code, or null. Whether the caller may see it is theirs to check. */
    fun getByCode(code: String): Reservation? = ReservationCode.normalise(code)?.let(reservations::findByCode)

    fun seat(id: UUID): Reservation =
        transactions.execute {
            val reservation = reservations.require(id)
            reservation.status.require(ReservationStatus.SEATED)
            reservations.updateStatus(id, ReservationStatus.SEATED, Instant.now(clock))
            val seated = reservations.require(id)
            events.reservationChanged(seated, "seated")
            seated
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

    fun markNoShow(id: UUID): Reservation =
        transactions.execute {
            val reservation = reservations.require(id)
            reservation.status.require(ReservationStatus.NO_SHOW)

            val now = Instant.now(clock)
            reservations.updateStatus(id, ReservationStatus.NO_SHOW, now)
            reservations.releaseFor(id, now)
            reservation.guestId?.let(guests::recordNoShow)
            val noShow = reservations.require(id)
            events.reservationChanged(noShow, "no_show")
            noShow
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
            if (sameSeating) {
                Seating(reservation.businessDate, reservation.endsAt, reservation.turnMinutes, wanted.currentUnitIds)
            } else {
                // Released before planning, so the party's own table counts as free to it.
                reservations.releaseFor(id, Instant.now(clock))
                reseat(reservation, wanted)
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
            throw DomainError.Conflict("Rezervacija je ${reservation.status.name} i ne može se menjati")
        }
        val due = reservation.status == ReservationStatus.SEATED || !reservation.seatingAt.isAfter(Instant.now(clock))
        if (!byStaff && due) throw DomainError.Conflict("Termin je već počeo. Pozovite restoran.")
    }

    private fun reseat(
        reservation: Reservation,
        wanted: SeatingRequest,
    ): Seating {
        val seating =
            if (reservation.status == ReservationStatus.SEATED) {
                stayPut(reservation, wanted)
            } else {
                planner.plan(wanted)
            }
        occupyAll(reservation, seating.unitIds, wanted.seatingAt, seating.endsAt)
        if (seating.unitIds.toSet() != wanted.currentUnitIds.toSet()) {
            reservations.replaceTables(reservation.id, tablesFor(seating.unitIds))
        }
        return seating
    }

    /** People already eating are not sent to another table because one more joined them. */
    private fun stayPut(
        reservation: Reservation,
        wanted: SeatingRequest,
    ): Seating {
        if (wanted.seatingAt != reservation.seatingAt) throw DomainError.Conflict("Gosti su već za stolom")
        if (wanted.partySize < 1) throw DomainError.Invalid("partySize", "Najmanji broj gostiju je 1")
        val turnMinutes = TurnTime.forParty(wanted.partySize, replica.turnTimeBands(reservation.restaurantId))
        val endsAt = reservation.seatingAt.plus(Duration.ofMinutes(turnMinutes.toLong()))
        return Seating(reservation.businessDate, maxOf(endsAt, reservation.endsAt), turnMinutes, wanted.currentUnitIds)
    }

    private fun occupyAll(
        reservation: Reservation,
        unitIds: List<UUID>,
        from: Instant,
        to: Instant,
    ) = unitIds.forEach { unitId ->
        reservations.occupy(
            Occupancy(
                restaurantId = reservation.restaurantId,
                unitId = unitId,
                from = from,
                to = to,
                kind = "RESERVATION",
                reservationId = reservation.id,
            ),
        )
    }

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
                throw DomainError.Conflict("Rezervacija je ${reservation.status.name}")
            }
            val previousLabels = reservation.tables.map { it.label() }
            val opened = replica.day(reservation.restaurantId, reservation.businessDate)?.openedTables.orEmpty()
            val chosen = planner.requireUnits(reservation.restaurantId, unitIds, opened)
            reservations.releaseFor(id, Instant.now(clock))
            // Somebody already eating needs the other table from now, not from when they sat down.
            val from =
                if (reservation.status == ReservationStatus.SEATED) {
                    maxOf(reservation.seatingAt, Instant.now(clock))
                } else {
                    reservation.seatingAt
                }
            occupyAll(reservation, chosen.map { it.unitId }, from, maxOf(reservation.endsAt, from.plus(SHORTEST_STAY)))
            reservations.replaceTables(id, chosen.map { ReservationTable(it.unitId, it.tableLabel, it.unitLabel) })
            val reassigned = reservations.require(id)
            val merged = chosen.size > 1
            val divided = chosen.size == 1 && chosen.single().unitLabel != "whole"
            events.tablesReassigned(reassigned, previousLabels, merged, divided)
            reassigned
        }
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
        if (!to.isAfter(from)) throw DomainError.Invalid("to", "Period mora trajati duže od nula minuta")
        if (!to.isAfter(Instant.now(clock))) throw DomainError.Invalid("to", "Period je već prošao")
        transactions.execute {
            val units = planner.requireUnits(restaurantId, unitIds)
            units.forEach { unit ->
                reservations.occupy(
                    Occupancy(
                        restaurantId = restaurantId,
                        unitId = unit.unitId,
                        from = from,
                        to = to,
                        kind = "BLOCK",
                        reason = reason,
                        createdBy = by,
                    ),
                )
            }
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
    }
}
