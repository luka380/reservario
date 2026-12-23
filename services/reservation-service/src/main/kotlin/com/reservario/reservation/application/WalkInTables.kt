package com.reservario.reservation.application

import com.reservario.reservation.domain.TurnTime
import com.reservario.reservation.infrastructure.Occupancy
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReservationRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Keeps the tables of people who came without a booking off the market.
 *
 * ordering-service opens the session; the occupancy has to be here, where the exclusion
 * constraint is, or the same table would still be offered online while they are eating at it.
 * The two are joined by events, so there are a few seconds in which a guest could still book
 * the table for right now. The constraint then keeps the booking, and the host sees both.
 */
@Service
class WalkInTables(
    private val replica: ReplicaRepository,
    private val reservations: ReservationRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Must run in the caller's transaction, together with the record that the event was handled. */
    fun claim(party: WalkInParty) {
        val now = Instant.now(clock)
        // Replaying the topic from the beginning must not put last month's guests on the floor.
        if (party.from.isBefore(now.minus(LONGEST_SITTING))) return
        val turnMinutes = TurnTime.forParty(party.guests, replica.turnTimeBands(party.restaurantId))
        val planned = party.from.plus(Duration.ofMinutes(turnMinutes.toLong()))
        val here = replica.allUnits(party.restaurantId).map { it.unitId }.toSet()

        party.unitIds.distinct().filter { it in here }.forEach { unitId ->
            // The table is free only until the next party is due, so that is all that is taken.
            val until = reservations.nextOccupied(unitId, party.from, planned) ?: planned
            if (!until.isAfter(party.from)) {
                log.warn("session {} sat down at unit {}, which is already taken", party.sessionId, unitId)
                return@forEach
            }
            reservations.occupy(
                Occupancy(
                    restaurantId = party.restaurantId,
                    unitId = unitId,
                    from = party.from,
                    to = until,
                    kind = "WALK_IN",
                    sessionId = party.sessionId,
                ),
            )
        }
    }

    /** Must run in the caller's transaction, as [claim]. */
    fun release(
        sessionId: UUID,
        at: Instant,
    ) = reservations.releaseSession(sessionId, at)

    /**
     * Keeps a table taken while the party is still sitting at it.
     *
     * Nobody leaves because their turn time ran out. Without this the table would be offered to
     * the next guest at the minute the plan said it would be free. Returns the restaurants and
     * periods that changed.
     */
    fun extendOverstays(): List<ExtendedStay> {
        val now = Instant.now(clock)
        return reservations.overstaying(now.plus(NOTICE), now.minus(LONGEST_SITTING)).mapNotNull { stay ->
            val wanted = now.plus(EXTENSION)
            val until = reservations.nextOccupied(stay.unitId, stay.until, wanted) ?: wanted
            if (until.isAfter(stay.until) && reservations.extend(stay.occupancyId, until)) {
                ExtendedStay(stay.restaurantId, stay.until, until)
            } else {
                null
            }
        }
    }

    private companion object {
        val NOTICE: Duration = Duration.ofMinutes(10)
        val EXTENSION: Duration = Duration.ofMinutes(30)

        /** A session somebody forgot to close must not hold a table for ever. */
        val LONGEST_SITTING: Duration = Duration.ofHours(12)
    }
}

data class WalkInParty(
    val sessionId: UUID,
    val restaurantId: UUID,
    val unitIds: List<UUID>,
    val guests: Int,
    val from: Instant,
)

data class ExtendedStay(
    val restaurantId: UUID,
    val from: Instant,
    val to: Instant,
)
