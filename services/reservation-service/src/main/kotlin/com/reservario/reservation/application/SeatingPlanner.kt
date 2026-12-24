package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.time.DayHours
import com.reservario.platform.core.time.RestaurantClock
import com.reservario.reservation.domain.BookableUnit
import com.reservario.reservation.domain.OfferBuilder
import com.reservario.reservation.domain.ServiceWindow
import com.reservario.reservation.domain.TurnTime
import com.reservario.reservation.infrastructure.ReplicaDay
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReplicaRestaurant
import com.reservario.reservation.infrastructure.ReservationRepository
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Who is asking for a table, when, and which tables they already have in mind. */
data class SeatingRequest(
    val restaurantId: UUID,
    val seatingAt: Instant,
    val partySize: Int,
    /** Staff may seat past the kitchen's pace, off the grid, and later than now. A guest may not. */
    val byStaff: Boolean,
    /** Named by the caller. Refused, not replaced, when they will not do. */
    val requestedUnitIds: List<UUID> = emptyList(),
    /** Where the party already sits. Kept when it still works, so a change does not move them. */
    val currentUnitIds: List<UUID> = emptyList(),
    /** The booking being changed, which must not compete with itself. */
    val reservationId: UUID? = null,
)

data class Seating(
    val businessDate: LocalDate,
    val endsAt: Instant,
    val turnMinutes: Int,
    val unitIds: List<UUID>,
)

/**
 * Decides whether a party can sit down at a moment, and where.
 *
 * Shared by booking and by changing a booking, so that a guest cannot reach by editing what
 * they would have been refused in the first place.
 */
class SeatingPlanner(
    private val replica: ReplicaRepository,
    private val reservations: ReservationRepository,
    private val clock: Clock,
) {
    fun plan(request: SeatingRequest): Seating {
        val restaurant = openRestaurant(request.restaurantId)
        validateParty(request, restaurant)
        val restaurantClock = RestaurantClock(ZoneId.of(restaurant.timezone))
        validateMoment(request, restaurantClock, restaurant.bookingHorizonDays)

        val (day, service) =
            serviceAt(request, restaurantClock) ?: throw DomainError.OutsideServiceHours(request.seatingAt.toString())
        requirePace(request, service)

        val turnMinutes = TurnTime.forParty(request.partySize, replica.turnTimeBands(request.restaurantId))
        val endsAt = request.seatingAt.plus(Duration.ofMinutes(turnMinutes.toLong()))
        return Seating(day.date, endsAt, turnMinutes, chooseUnits(request, day, service, endsAt))
    }

    /** Times near the requested one where this party would be accepted. */
    fun alternatives(request: SeatingRequest): List<String> =
        OFFSETS_MINUTES
            .asSequence()
            .map { request.seatingAt.plus(Duration.ofMinutes(it)) }
            .filter { candidate ->
                val elsewhere = request.copy(seatingAt = candidate, requestedUnitIds = emptyList(), currentUnitIds = emptyList())
                try {
                    plan(elsewhere)
                    true
                } catch (_: DomainError) {
                    false
                }
            }.take(MAX_ALTERNATIVES)
            .map { it.toString() }
            .toList()

    /** The active units among [unitIds], or a refusal naming the field when any is somebody else's. */
    fun requireUnits(
        restaurantId: UUID,
        unitIds: List<UUID>,
        openedTableIds: Set<UUID> = emptySet(),
    ): List<BookableUnit> {
        val known = replica.allUnits(restaurantId, openedTableIds).associateBy { it.unitId }
        return unitIds.distinct().map {
            known[it] ?: throw DomainError.Invalid("tableUnitIds", "Neki od stolova ne postoje u ovom restoranu")
        }
    }

    /** The evening a moment belongs to, which is not always the date on the calendar. */
    fun serviceDate(
        restaurantId: UUID,
        at: Instant,
        zone: ZoneId,
    ): LocalDate =
        RestaurantClock(zone).businessDateOf(at) { date ->
            replica.day(restaurantId, date)?.let { day ->
                val windows = day.windows.takeIf { day.status == "OPEN" }.orEmpty()
                DayHours(windows.minOfOrNull { it.opensAt }, windows.maxOfOrNull { it.closesAt })
            }
        }

    fun openRestaurant(id: UUID): ReplicaRestaurant {
        val restaurant = replica.restaurantForChange(id) ?: throw DomainError.NotFound("restaurant", id.toString())
        if (!restaurant.takesBookings) throw DomainError.Conflict("Restoran trenutno ne prima rezervacije")
        return restaurant
    }

    /** The limits are for booking online. Whoever is too many for that is asked to call, and somebody has to be able to say yes. */
    private fun validateParty(
        request: SeatingRequest,
        restaurant: ReplicaRestaurant,
    ) {
        val fewest = if (request.byStaff) 1 else restaurant.minPartySize
        if (request.partySize < fewest) throw DomainError.Invalid("partySize", "Najmanji broj gostiju je $fewest")
        if (!request.byStaff && request.partySize > restaurant.maxPartySize) throw DomainError.PartyTooLarge(restaurant.maxPartySize)
    }

    /** Staff may write down a party that sat a moment ago, but not one from yesterday. */
    private fun validateMoment(
        request: SeatingRequest,
        restaurantClock: RestaurantClock,
        horizonDays: Int,
    ) {
        val now = Instant.now(clock)
        val today = restaurantClock.dateOf(now)
        val date = restaurantClock.dateOf(request.seatingAt)
        if (date.isBefore(today) || (!request.byStaff && request.seatingAt.isBefore(now))) {
            throw DomainError.Invalid("seatingAt", "Izabrano vreme je prošlo")
        }
        if (date.isAfter(today.plusDays(horizonDays.toLong()))) throw DomainError.BeyondBookingHorizon(horizonDays)
    }

    /**
     * The service a moment falls in, and the business day that service belongs to.
     *
     * Half past midnight on Sunday is still Saturday's dinner, so the day before is asked first.
     */
    private fun serviceAt(
        request: SeatingRequest,
        restaurantClock: RestaurantClock,
    ): Pair<ReplicaDay, ServiceWindow>? {
        val date = restaurantClock.dateOf(request.seatingAt)
        return listOf(date.minusDays(1), date)
            .asSequence()
            .mapNotNull { replica.day(request.restaurantId, it) }
            .filter { it.status == "OPEN" }
            .flatMap { day -> day.windows.asSequence().map { day to it.toService() } }
            .firstOrNull { (_, service) ->
                if (request.byStaff) service.seatsAt(request.seatingAt) else service.offers(request.seatingAt)
            }
    }

    /**
     * Refuses a guest once the kitchen has all it can take for that quarter of an hour.
     *
     * The count is taken under a row lock on the service, or two guests confirming together
     * would each see the last few places free. Only a capped service pays for it.
     */
    private fun requirePace(
        request: SeatingRequest,
        service: ServiceWindow,
    ) {
        if (request.byStaff || service.maxCoversPerInterval == null) return
        replica.lockService(request.restaurantId, service.opensAt)
        val (from, to) = service.pacingInterval(request.seatingAt)
        val arrivals = reservations.arrivals(request.restaurantId, from, to, except = request.reservationId)
        if (!service.hasRoomFor(request.partySize, request.seatingAt, arrivals)) throw DomainError.SlotTaken()
    }

    private fun chooseUnits(
        request: SeatingRequest,
        day: ReplicaDay,
        service: ServiceWindow,
        endsAt: Instant,
    ): List<UUID> {
        val free =
            replica
                .availableUnits(
                    restaurantId = request.restaurantId,
                    from = request.seatingAt,
                    to = endsAt,
                    excludedTableIds = day.closedTablesBefore(endsAt),
                    openedTableIds = day.openedTables,
                ).filter { service.uses(it.areaId) }
        if (request.requestedUnitIds.isNotEmpty()) return requested(request, day, free)

        val offers = offers(request, free)
        val current = request.currentUnitIds.toSet()
        return offers.firstOrNull { it.unitIds.toSet() == current }?.unitIds
            ?: offers.firstOrNull()?.unitIds
            ?: throw nothingFits(request, day)
    }

    /**
     * Checks the tables the caller named.
     *
     * Staff may squeeze a party in wherever they like, so for them the tables only have to exist
     * here. A guest sends back what they were offered, which has to be something this party would
     * be offered: holding a table proves it was free, not that eight people fit at it.
     */
    private fun requested(
        request: SeatingRequest,
        day: ReplicaDay,
        free: List<BookableUnit>,
    ): List<UUID> {
        val wanted = requireUnits(request.restaurantId, request.requestedUnitIds, day.openedTables).map { it.unitId }
        val freeIds = free.map { it.unitId }.toSet()
        if (!freeIds.containsAll(wanted)) throw DomainError.SlotTaken()
        if (request.byStaff) return wanted
        val offered = offers(request, free)
        if (offered.none { it.unitIds.toSet() == wanted.toSet() }) {
            throw DomainError.Invalid("tableUnitIds", "Izabrani sto nije za toliki broj gostiju")
        }
        return wanted
    }

    private fun offers(
        request: SeatingRequest,
        units: List<BookableUnit>,
    ) = OfferBuilder.offersFor(
        partySize = request.partySize,
        units = units,
        combinations = replica.combinations(request.restaurantId),
        limit = Int.MAX_VALUE,
        forStaff = request.byStaff,
    )

    /**
     * Tells apart "nothing free then" from "no table here is ever big enough".
     *
     * A guest who could never be seated deserves a different answer from one who arrived a
     * minute too late.
     */
    private fun nothingFits(
        request: SeatingRequest,
        day: ReplicaDay,
    ): DomainError {
        val everyUnit = replica.allUnits(request.restaurantId, day.openedTables)
        if (offers(request, everyUnit).isNotEmpty()) return DomainError.SlotTaken()
        val largestMerge = replica.combinations(request.restaurantId).maxOfOrNull { it.seatsMax } ?: 0
        return DomainError.PartyTooLarge(maxOf(everyUnit.maxOfOrNull { it.seats } ?: 0, largestMerge))
    }

    private companion object {
        val OFFSETS_MINUTES = listOf(-30L, 30L, -60L, 60L, 90L, 120L)
        const val MAX_ALTERNATIVES = 5
    }
}
