package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.reservation.domain.Arrival
import com.reservario.reservation.domain.BookableCombination
import com.reservario.reservation.domain.BookableUnit
import com.reservario.reservation.domain.Offer
import com.reservario.reservation.domain.OfferBuilder
import com.reservario.reservation.domain.ServiceWindow
import com.reservario.reservation.domain.TurnTime
import com.reservario.reservation.infrastructure.AvailabilityDay
import com.reservario.reservation.infrastructure.AvailabilityProjector
import com.reservario.reservation.infrastructure.BusyRange
import com.reservario.reservation.infrastructure.CombinationView
import com.reservario.reservation.infrastructure.HoldStore
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReplicaRestaurant
import com.reservario.reservation.infrastructure.UnitView
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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
    private val holds: HoldStore,
    private val replica: ReplicaRepository,
    private val clock: Clock,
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
        val held = holds.active(restaurantId).groupBy({ it.unitId }, { it.seatingAt })
        val combinations = document.combinations.map { it.toBookable() }
        val arrivals = document.arrivals.map { Arrival(it.at, it.covers) }
        val offers =
            candidateTimes(document, preferredAt, windowMinutes)
                .filter { (seatingAt, service) -> service.hasRoomFor(partySize, seatingAt, arrivals) }
                .flatMap { (seatingAt, service) ->
                    val endsAt = seatingAt.plus(Duration.ofMinutes(turnMinutes.toLong()))
                    val free =
                        document.units.filter { unit ->
                            service.uses(unit.areaId) &&
                                unit.isFreeFor(seatingAt, endsAt) &&
                                held[unit.unitId].orEmpty().none { it.overlaps(seatingAt, turnMinutes) }
                        }
                    OfferBuilder
                        .offersFor(
                            partySize = partySize,
                            units = free.map { it.toBookable() },
                            combinations = combinations,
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

    /** Two parties of this size, one arriving at each moment, would need the table at once. */
    private fun Instant.overlaps(
        other: Instant,
        turnMinutes: Int,
    ): Boolean = Duration.between(this, other).abs() < Duration.ofMinutes(turnMinutes.toLong())

    /** The staff view: every unit and everything on it, whether bookable or not. */
    fun dayGrid(
        restaurantId: UUID,
        date: LocalDate,
    ): AvailabilityDay {
        val day = load(restaurantId, date).first ?: throw DomainError.NotFound("restaurant", restaurantId.toString())
        val held = holds.active(restaurantId).groupBy { it.unitId }
        if (held.isEmpty()) return day
        return day.copy(
            units =
                day.units.map { unit ->
                    val ranges =
                        held[unit.unitId].orEmpty().map {
                            BusyRange(it.seatingAt, it.seatingAt.plus(DEFAULT_SITTING), kind = "HOLD")
                        }
                    unit.copy(busy = unit.busy + ranges)
                },
        )
    }

    /**
     * Refuses to hold a table nobody could book.
     *
     * Holding needs no account, so without this anybody could fill Redis with holds on tables
     * and dates that do not exist.
     */
    fun requireHoldable(
        restaurantId: UUID,
        unitIds: List<UUID>,
        seatingAt: Instant,
    ) {
        val restaurant = replica.restaurant(restaurantId) ?: throw DomainError.NotFound("restaurant", restaurantId.toString())
        val zone = ZoneId.of(restaurant.timezone)
        val date = seatingAt.atZone(zone).toLocalDate()
        val days = listOf(date.minusDays(1), date).mapNotNull { replica.day(restaurantId, it) }.filter { it.status == "OPEN" }
        val here = replica.allUnits(restaurantId, days.flatMap { it.openedTables }.toSet()).map { it.unitId }.toSet()
        if (!here.containsAll(unitIds)) {
            throw DomainError.Invalid("tableUnitIds", "Neki od stolova ne postoje u ovom restoranu")
        }
        val served =
            days.any { day -> day.windows.any { it.toService().offers(seatingAt) } }
        if (!served || seatingAt.isBefore(Instant.now(clock))) throw DomainError.OutsideServiceHours(seatingAt.toString())
    }

    fun invalidate(
        restaurantId: UUID,
        date: LocalDate,
    ) {
        projector.invalidate(restaurantId, date)
        projector.rebuild(restaurantId, date)
    }

    /**
     * Drops every day a stretch of time touches.
     *
     * The day before the first counts too: a table held at one in the morning belongs to the
     * evening that is still going on.
     */
    fun forgetPeriod(
        restaurantId: UUID,
        from: Instant,
        to: Instant,
    ) {
        val restaurant = replica.restaurant(restaurantId) ?: return
        val zone = ZoneId.of(restaurant.timezone)
        val first = from.atZone(zone).toLocalDate().minusDays(1)
        val last = minOf(to.atZone(zone).toLocalDate(), lastBookable(restaurant))
        projector.forget(restaurantId, first.datesUntil(maxOf(first, last).plusDays(1)).toList())
    }

    fun forgetDay(
        restaurantId: UUID,
        date: LocalDate,
    ) = projector.forget(restaurantId, listOf(date))

    /** Drops everything, after a change to the tables, the turn times or the restaurant itself. */
    fun forgetAll(restaurantId: UUID) {
        val restaurant = replica.restaurant(restaurantId) ?: return
        val today = LocalDate.now(clock.withZone(ZoneId.of(restaurant.timezone)))
        projector.forget(restaurantId, today.minusDays(1).datesUntil(lastBookable(restaurant).plusDays(1)).toList())
    }

    private fun lastBookable(restaurant: ReplicaRestaurant): LocalDate =
        LocalDate.now(clock.withZone(ZoneId.of(restaurant.timezone))).plusDays(restaurant.bookingHorizonDays + 1L)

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
     * The times worth offering, each with the service it belongs to.
     *
     * A fixed-interval restaurant offers its grid; a flexible one offers a finer one. Either
     * way nothing after the last seating is offered, because the kitchen has to close, and
     * nothing that has already gone by.
     */
    private fun candidateTimes(
        document: AvailabilityDay,
        preferredAt: Instant?,
        windowMinutes: Int,
    ): List<Pair<Instant, ServiceWindow>> {
        val now = Instant.now(clock)
        val byWindow =
            document.windows.map { window ->
                val service = window.toService()
                service.times().filter { it.isAfter(now) }.map { it to service }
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

        val reach = Duration.ofMinutes(windowMinutes.coerceAtLeast(0).toLong())
        return byWindow
            .flatten()
            .filter { (at, _) -> Duration.between(at, preferredAt).abs() <= reach }
            .sortedBy { (at, _) -> Duration.between(at, preferredAt).abs() }
            .take(MAX_CANDIDATES)
    }

    private fun UnitView.toBookable() =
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

    private fun CombinationView.toBookable() = BookableCombination(id, label, unitIds, seatsMin, seatsMax, autoAssignable)

    /**
     * At most [limit] items, taken evenly from end to end.
     *
     * Always keeps the first and last, because the opening sitting and the last seating are
     * the two a guest is most likely to want and the two a prefix or a suffix would drop.
     */
    private fun <T> spread(
        times: List<T>,
        limit: Int,
    ): List<T> {
        if (times.size <= limit) return times
        val step = (times.size - 1).toDouble() / (limit - 1)
        return (0 until limit).map { times[Math.round(it * step).toInt()] }.distinct()
    }

    private companion object {
        /** Nobody has said how many they are while a table is only held, so an ordinary sitting. */
        val DEFAULT_SITTING: Duration = Duration.ofMinutes(TurnTime.DEFAULT_MINUTES.toLong())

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
