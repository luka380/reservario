package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.domain.ReservationTable
import com.reservario.reservation.domain.TurnTime
import com.reservario.reservation.infrastructure.GuestRepository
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

    fun get(id: UUID): Reservation = reservations.require(id)

    fun getByCode(code: String): Reservation = reservations.findByCode(code) ?: throw DomainError.NotFound("reservation", code)

    fun seat(id: UUID): Reservation =
        transactions.execute {
            val reservation = reservations.require(id)
            reservation.status.require(ReservationStatus.SEATED)
            reservations.updateStatus(id, ReservationStatus.SEATED, Instant.now(clock))
            val seated = reservations.require(id)
            events.reservationChanged(seated, "seated")
            seated
        }!!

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
        }!!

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
    ): Reservation =
        transactions.execute {
            val reservation = reservations.require(id)
            if (reservation.status == ReservationStatus.CANCELLED) return@execute reservation
            reservation.status.require(ReservationStatus.CANCELLED)

            val now = Instant.now(clock)
            reservations.updateStatus(id, ReservationStatus.CANCELLED, now, reason, cancelledBy)
            reservations.releaseFor(id, now)
            val cancelled = reservations.require(id)
            events.reservationChanged(cancelled, "cancelled")
            log.info("reservation {} cancelled, tables released", cancelled.code)
            cancelled
        }!!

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
        }!!

    fun modify(
        id: UUID,
        seatingAt: Instant?,
        partySize: Int?,
        guestNote: String?,
        staffNote: String?,
        expectedVersion: Int,
    ): Reservation =
        transactions.execute {
            val reservation = reservations.require(id)
            if (!reservation.status.isOpen) {
                throw DomainError.Conflict("Rezervacija je ${reservation.status.name} i ne može se menjati")
            }
            val newParty = partySize ?: reservation.partySize
            val newSeating = seatingAt ?: reservation.seatingAt
            val turnMinutes =
                if (newParty != reservation.partySize) {
                    TurnTime.forParty(newParty, replica.turnTimeBands(reservation.restaurantId))
                } else {
                    reservation.turnMinutes
                }
            val endsAt = newSeating.plus(Duration.ofMinutes(turnMinutes.toLong()))

            // Moving the booking means re-claiming the same tables for the new period: release
            // first, then insert, and let the constraint decide whether the move is possible.
            val movesInTime = newSeating != reservation.seatingAt || turnMinutes != reservation.turnMinutes
            if (movesInTime) {
                reservations.releaseFor(id, Instant.now(clock))
                reservation.tables.forEach { table ->
                    reservations.occupy(
                        occupancyId = Uuid7.generate(),
                        restaurantId = reservation.restaurantId,
                        unitId = table.unitId,
                        from = newSeating,
                        to = endsAt,
                        kind = "RESERVATION",
                        reservationId = id,
                    )
                }
            }

            reservations.reschedule(id, newSeating, endsAt, newParty, turnMinutes, guestNote, staffNote, expectedVersion)
            val modified = reservations.require(id)
            events.reservationChanged(modified, "modified")
            modified
        }!!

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
            val labels = replica.unitLabels(unitIds)
            if (labels.size != unitIds.size) {
                throw DomainError.Invalid("tableUnitIds", "Neki od stolova ne postoje u ovom restoranu")
            }

            reservations.releaseFor(id, Instant.now(clock))
            unitIds.forEach { unitId ->
                reservations.occupy(
                    occupancyId = Uuid7.generate(),
                    restaurantId = reservation.restaurantId,
                    unitId = unitId,
                    from = reservation.seatingAt,
                    to = reservation.endsAt,
                    kind = "RESERVATION",
                    reservationId = id,
                )
            }
            reservations.replaceTables(
                id,
                unitIds.map { unitId ->
                    val (tableLabel, unitLabel) = labels.getValue(unitId)
                    ReservationTable(unitId, tableLabel, unitLabel)
                },
            )

            val reassigned = reservations.require(id)
            val merged = unitIds.size > 1
            val divided = unitIds.size == 1 && labels.getValue(unitIds.single()).second != "whole"
            events.tablesReassigned(reassigned, previousLabels, merged, divided)
            reassigned
        }!!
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
        if (!to.isAfter(from)) throw DomainError.Invalid("to", "Period mora trajati duže od nula minuta")
        transactions.execute {
            unitIds.forEach { unitId ->
                reservations.occupy(
                    occupancyId = Uuid7.generate(),
                    restaurantId = restaurantId,
                    unitId = unitId,
                    from = from,
                    to = to,
                    kind = "BLOCK",
                    reservationId = null,
                    reason = reason,
                    createdBy = by,
                )
            }
            val labels = replica.unitLabels(unitIds).values.map { it.first }
            events.tableBlocked(restaurantId, labels, reason)
        }
    }

    fun releaseBlock(
        restaurantId: UUID,
        occupancyId: UUID,
    ) {
        transactions.execute { reservations.releaseOccupancy(restaurantId, occupancyId, Instant.now(clock)) }
    }
}
