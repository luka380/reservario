package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationCode
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.domain.ReservationTable
import com.reservario.reservation.domain.TurnTime
import com.reservario.reservation.infrastructure.Occupancy
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReservationEventPublisher
import com.reservario.reservation.infrastructure.ReservationRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class WalkInParty(
    val restaurantId: UUID,
    val unitIds: List<UUID>,
    val guests: Int,
    val name: String? = null,
)

/**
 * People who came without a booking.
 *
 * They get one, starting now and already seated. The table is theirs in the same transaction,
 * by the same constraint that decides between two guests booking online, so nobody can be told
 * to sit down at a table that has just been sold. Their bill follows from the event, as it does
 * for a party that booked.
 */
@Service
class WalkIns(
    private val replica: ReplicaRepository,
    private val reservations: ReservationRepository,
    private val events: ReservationEventPublisher,
    private val doors: Doors,
    transactions: TransactionTemplate,
    private val clock: Clock,
) {
    private val planner = SeatingPlanner(replica, reservations, clock)
    private val transactions = TableTransactions(transactions)

    fun seat(party: WalkInParty): Reservation =
        transactions.execute {
            if (party.unitIds.isEmpty()) throw DomainError.Invalid("tableUnitIds", "Izaberite bar jedan sto")
            if (party.guests !in 1..MAX_GUESTS) {
                throw DomainError.Invalid("partySize", "Broj gostiju mora biti od 1 do $MAX_GUESTS")
            }
            BookingText.name(party.name)
            doors.requireOpen(party.restaurantId)
            val restaurant = planner.openRestaurant(party.restaurantId)
            val now = Instant.now(clock)
            val date = planner.serviceDate(party.restaurantId, now, ZoneId.of(restaurant.timezone))
            val opened = replica.day(party.restaurantId, date)?.openedTables.orEmpty()
            val units = planner.requireUnits(party.restaurantId, party.unitIds, opened)
            val turnMinutes = TurnTime.forParty(party.guests, replica.turnTimeBands(party.restaurantId))
            val until = freeUntil(units.map { it.unitId }, now, now.plus(Duration.ofMinutes(turnMinutes.toLong())))

            val seated =
                Reservation(
                    id = Uuid7.generate(),
                    restaurantId = party.restaurantId,
                    code = ReservationCode.generate(),
                    businessDate = date,
                    seatingAt = now,
                    endsAt = until,
                    partySize = party.guests,
                    turnMinutes = turnMinutes,
                    status = ReservationStatus.CONFIRMED,
                    source = SOURCE,
                    contactName = party.name?.trim().orEmpty(),
                    tables = units.map { ReservationTable(it.unitId, it.tableLabel, it.unitLabel) },
                )
            reservations.insert(seated)
            reservations.occupy(
                units.map { unit ->
                    Occupancy(
                        restaurantId = party.restaurantId,
                        unitId = unit.unitId,
                        from = now,
                        to = until,
                        kind = SOURCE,
                        reservationId = seated.id,
                    )
                },
            )
            reservations.updateStatus(seated.id, ReservationStatus.SEATED, now)
            reservations.require(seated.id).also { events.reservationChanged(it, "seated") }
        }

    /** The table is free only until the next party is due, so that is all that is taken. */
    private fun freeUntil(
        unitIds: List<UUID>,
        from: Instant,
        planned: Instant,
    ): Instant {
        val until = unitIds.mapNotNull { reservations.nextOccupied(it, from, planned) }.minOrNull() ?: return planned
        if (until.isBefore(from.plus(SHORTEST_STAY))) throw DomainError.SlotTaken()
        return until
    }

    private companion object {
        const val SOURCE = "WALK_IN"
        const val MAX_GUESTS = 200
        val SHORTEST_STAY: Duration = Duration.ofMinutes(15)
    }
}
