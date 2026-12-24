package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReservationRepository
import com.reservario.reservation.infrastructure.SeatingStopRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Whether anybody can still sit down at a restaurant.
 *
 * Closing one for good asks here first. Whoever is being seated holds the restaurant's row for
 * reading and the question takes it for itself, so a party is either in the answer or refused.
 */
@Service
class Doors(
    private val replica: ReplicaRepository,
    private val reservations: ReservationRepository,
    private val stops: SeatingStopRepository,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    /** The tables where somebody is sitting. When there are none, nobody is seated for a minute. */
    fun close(restaurantId: UUID): List<String> =
        transactions.execute {
            replica.lockRestaurant(restaurantId)
            reservations.tablesSeatedAt(restaurantId).also {
                if (it.isEmpty()) stops.put(restaurantId, Instant.now(clock).plus(LONG_ENOUGH))
            }
        }

    /** The restaurant is not being closed after all. */
    fun reopen(restaurantId: UUID) = stops.put(restaurantId, Instant.now(clock))

    /** Called in the transaction that seats a party, before anything is read about it. */
    fun requireOpen(restaurantId: UUID) {
        replica.restaurantForChange(restaurantId)
        if (stops.isStopped(restaurantId, Instant.now(clock))) {
            throw DomainError.Conflict("Restoran se upravo zatvara, pa niko više ne može da sedne")
        }
    }

    private companion object {
        /** For the event that says it is closed to arrive. Should the closing fail, it runs out. */
        val LONG_ENOUGH: Duration = Duration.ofMinutes(1)
    }
}
