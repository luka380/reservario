package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.reservation.domain.BookableCombination
import com.reservario.reservation.domain.BookableUnit
import com.reservario.reservation.domain.Offer
import com.reservario.reservation.domain.OfferBuilder
import com.reservario.reservation.domain.TurnTime
import com.reservario.reservation.infrastructure.AvailabilityDay
import com.reservario.reservation.infrastructure.AvailabilityProjector
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class AvailabilitySource { CACHE, PROJECTION, DATABASE }

data class TimedOffer(
    val offer: Offer,
    val seatingAt: Instant,
    val turnMinutes: Int,
)

data class AvailabilityResult(
    val date: LocalDate,
    val open: Boolean,
    val closedReason: String?,
    val offers: List<TimedOffer>,
    val source: AvailabilitySource,
)

/**
 * Answers "what can this party book, and when?".
 *
 * Three tiers: the Redis copy, then the Mongo document, then a rebuild from PostgreSQL. All
 * three produce the same answer — the later ones are simply slower, and the last one is what
 * makes the first two disposable.
 *
 * A stale answer here cannot cause a double booking: it can only offer a table that has just
 * gone, and the write path refuses that with alternatives.
 */
@Service
class AvailabilityService(
    private val projector: AvailabilityProjector,
) {
    fun search(
        restaurantId: UUID,
        date: LocalDate,
        partySize: Int,
        preferredAt: Instant?,
        windowMinutes: Int,
        preferredAreaId: UUID?,
    ): AvailabilityResult {
        val (document, source) = load(restaurantId, date)
        if (document == null) throw DomainError.NotFound("restaurant", restaurantId.toString())
        if (!document.open) {
            return AvailabilityResult(date, open = false, closedReason = "Zatvoreno", offers = emptyList(), source = source)
        }

        val turnMinutes =
            TurnTime.forParty(partySize, document.turnTimeBands.map { TurnTime.Band(it.minParty, it.maxParty, it.minutes) })
        val candidates = candidateTimes(document, preferredAt, windowMinutes)

        val offers =
            candidates.flatMap { seatingAt ->
                val endsAt = seatingAt.plus(Duration.ofMinutes(turnMinutes.toLong()))
                val free = document.units.filter { it.isFreeFor(seatingAt, endsAt) }
                OfferBuilder
                    .offersFor(
                        partySize = partySize,
                        units = free.map { it.toBookable() },
                        combinations = document.combinations.map { it.toBookable() },
                        preferredAreaId = preferredAreaId,
                        limit = OFFERS_PER_TIME,
                    ).map { TimedOffer(it, seatingAt, turnMinutes) }
            }

        return AvailabilityResult(
            date = date,
            open = true,
            closedReason = null,
            offers = offers.take(MAX_OFFERS),
            source = source,
        )
    }

    /** The staff view: every unit and everything on it, whether bookable or not. */
    fun dayGrid(
        restaurantId: UUID,
        date: LocalDate,
    ): AvailabilityDay = load(restaurantId, date).first ?: throw DomainError.NotFound("restaurant", restaurantId.toString())

    fun invalidate(
        restaurantId: UUID,
        date: LocalDate,
    ) {
        projector.invalidate(restaurantId, date)
        projector.rebuild(restaurantId, date)
    }

    private fun load(
        restaurantId: UUID,
        date: LocalDate,
    ): Pair<AvailabilityDay?, AvailabilitySource> {
        projector.cached(restaurantId, date)?.let { return it to AvailabilitySource.CACHE }
        projector.find(restaurantId, date)?.let {
            projector.cache(it)
            return it to AvailabilitySource.PROJECTION
        }
        return projector.rebuild(restaurantId, date) to AvailabilitySource.DATABASE
    }

    /**
     * The times worth offering.
     *
     * A fixed-interval restaurant offers its grid; a flexible one offers a finer one. Either
     * way nothing after the last seating is offered, because the kitchen has to close.
     */
    private fun candidateTimes(
        document: AvailabilityDay,
        preferredAt: Instant?,
        windowMinutes: Int,
    ): List<Instant> {
        val byWindow =
            document.windows.map { window ->
                val step = Duration.ofMinutes(window.slotIntervalMinutes.toLong())
                generateSequence(window.opensAt) { it.plus(step) }
                    .takeWhile { !it.isAfter(window.lastSeatingAt) }
                    .toList()
            }

        // No preference: offer times from across the whole day rather than the first N of it.
        //
        // Taking a prefix looked like a harmless bound and was not. A restaurant serving
        // lunch on a half-hour grid and dinner on a quarter-hour one has more than twelve
        // slots before 19:00, so the first twelve were all lunch and the early evening — and
        // the rest of the night was never evaluated. A guest could not book after seven
        // unless they happened to name a time. The bound stays; it is now applied per
        // service and spread across it, so every window is represented end to end.
        if (preferredAt == null) return byWindow.flatMap { spread(it, MAX_TIMES_PER_WINDOW) }

        val times = byWindow.flatten()

        val reach = Duration.ofMinutes(windowMinutes.coerceAtLeast(0).toLong())
        return times
            .filter { Duration.between(it, preferredAt).abs() <= reach }
            .sortedBy { Duration.between(it, preferredAt).abs() }
            .take(MAX_CANDIDATES)
    }

    private fun com.reservario.reservation.infrastructure.UnitView.toBookable() =
        BookableUnit(
            unitId = unitId,
            tableId = tableId,
            tableLabel = tableLabel,
            unitLabel = unitLabel,
            areaId = areaId,
            areaName = areaName,
            seats = seats,
            tableSeatsMin = tableSeatsMin,
            combinable = combinable,
        )

    private fun com.reservario.reservation.infrastructure.CombinationView.toBookable() =
        BookableCombination(id, label, unitIds, seatsMin, seatsMax, autoAssignable)

    /**
     * At most [limit] items, taken evenly from end to end.
     *
     * Always keeps the first and last, because the opening sitting and the last seating are
     * the two a guest is most likely to want and the two a prefix or a suffix would drop.
     */
    private fun spread(
        times: List<Instant>,
        limit: Int,
    ): List<Instant> {
        if (times.size <= limit) return times
        val step = (times.size - 1).toDouble() / (limit - 1)
        return (0 until limit).map { times[Math.round(it * step).toInt()] }.distinct()
    }

    private companion object {
        const val OFFERS_PER_TIME = 3

        /**
         * Generous on purpose: a real service is never thinned.
         *
         * A five-hour dinner on a quarter-hour grid is twenty-one slots, and a guest who
         * sees 18:30 and 19:00 but no 18:45 assumes it is taken. The cap is here to bound a
         * pathological schedule — a one-minute grid across twelve hours — not to shape what
         * an ordinary evening offers.
         */
        const val MAX_TIMES_PER_WINDOW = 32

        /** A safety net, not a product decision: the per-window cap is what shapes the list. */
        const val MAX_OFFERS = 200
        const val MAX_CANDIDATES = 12
    }
}
