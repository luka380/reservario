package com.reservario.reservation.application

import com.reservario.reservation.infrastructure.ReservationRepository
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class ExtendedStay(
    val restaurantId: UUID,
    val from: Instant,
    val to: Instant,
)

/**
 * Keeps a table taken while the party is still sitting at it.
 *
 * Nobody leaves because their turn time ran out. Without this the table would be offered to
 * the next guest at the minute the plan said it would be free.
 */
@Service
class Overstays(
    private val reservations: ReservationRepository,
    private val clock: Clock,
) {
    /** Returns the restaurants and periods that changed. */
    fun extend(): List<ExtendedStay> {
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

        /** A party somebody forgot to let go must not hold a table for ever. */
        val LONGEST_SITTING: Duration = Duration.ofHours(12)
    }
}
