package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.core.time.RestaurantClock
import com.reservario.reservation.domain.OfferBuilder
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationCode
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.domain.ReservationTable
import com.reservario.reservation.domain.TurnTime
import com.reservario.reservation.infrastructure.GuestRepository
import com.reservario.reservation.infrastructure.ReplicaDay
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReservationEventPublisher
import com.reservario.reservation.infrastructure.ReservationRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class BookingRequest(
    val restaurantId: UUID,
    val date: LocalDate,
    val seatingAt: Instant,
    val partySize: Int,
    val requestedUnitIds: List<UUID> = emptyList(),
    val contactName: String,
    val contactPhone: String? = null,
    val contactEmail: String? = null,
    val occasion: String? = null,
    val guestNote: String? = null,
    val source: String = "WEB",
    val guestUserId: UUID? = null,
)

/**
 * Turns a request for a table into a booking, or explains why it cannot.
 *
 * Everything here happens in one local transaction that ends at the exclusion constraint.
 * There is no lock to take and no retry loop: the database decides, and the loser of a race
 * gets alternatives rather than an error page.
 */
@Service
class BookingService(
    private val replica: ReplicaRepository,
    private val reservations: ReservationRepository,
    private val guests: GuestRepository,
    private val events: ReservationEventPublisher,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Books a table, and explains the alternatives if the moment has just gone.
     *
     * The transaction is managed here rather than by an annotation because a constraint
     * violation aborts the PostgreSQL transaction outright: no further statement can run on
     * that connection. Suggesting other times therefore has to happen *after* the failed
     * transaction has ended, which an annotation on this method could not express.
     */
    fun book(request: BookingRequest): Reservation =
        try {
            transactions.execute { create(request) }!!
        } catch (taken: DomainError.SlotTaken) {
            throw DomainError.SlotTaken(alternativesFor(request)).apply { initCause(taken) }
        }

    /** Everything that must commit or roll back together. */
    fun create(request: BookingRequest): Reservation {
        val restaurant =
            replica.restaurant(request.restaurantId)
                ?: throw DomainError.NotFound("restaurant", request.restaurantId.toString())
        val restaurantClock = RestaurantClock(ZoneId.of(restaurant.timezone))

        validateParty(request.partySize, restaurant.minPartySize, restaurant.maxPartySize)
        validateHorizon(request.date, restaurantClock, restaurant.bookingHorizonDays)

        val day = replica.day(request.restaurantId, request.date)
        if (day == null || day.status != "OPEN") {
            throw DomainError.OutsideServiceHours(request.date.toString())
        }
        validateWithinService(day, request.seatingAt)

        val turnMinutes = TurnTime.forParty(request.partySize, replica.turnTimeBands(request.restaurantId))
        val endsAt = request.seatingAt.plus(Duration.ofMinutes(turnMinutes.toLong()))
        val closedTables = day.closedTableIds

        val chosen = chooseUnits(request, endsAt, closedTables)
        val reservation = assemble(request, chosen, endsAt, turnMinutes)

        reservations.insert(reservation)
        // The constraint decides here. Anything already holding one of these units for an
        // overlapping period makes this fail, and the transaction takes the reservation with it.
        chosen.forEach { unitId ->
            reservations.occupy(
                occupancyId = Uuid7.generate(),
                restaurantId = request.restaurantId,
                unitId = unitId,
                from = request.seatingAt,
                to = endsAt,
                kind = if (request.source == "WALK_IN") "WALK_IN" else "RESERVATION",
                reservationId = reservation.id,
            )
        }

        events.reservationChanged(reservation, "confirmed")
        log.info("reservation {} confirmed for {} at {}", reservation.code, request.partySize, request.seatingAt)
        return reservation
    }

    private fun assemble(
        request: BookingRequest,
        chosen: List<UUID>,
        endsAt: Instant,
        turnMinutes: Int,
    ): Reservation {
        val labels = replica.unitLabels(chosen)
        val guest =
            guests.findOrCreate(
                restaurantId = request.restaurantId,
                userId = request.guestUserId,
                fullName = request.contactName,
                phone = request.contactPhone,
                email = request.contactEmail,
            )
        return Reservation(
            id = Uuid7.generate(),
            restaurantId = request.restaurantId,
            code = ReservationCode.generate(),
            businessDate = request.date,
            seatingAt = request.seatingAt,
            endsAt = endsAt,
            partySize = request.partySize,
            turnMinutes = turnMinutes,
            status = ReservationStatus.CONFIRMED,
            source = request.source,
            guestId = guest.id,
            contactName = request.contactName,
            contactPhone = request.contactPhone,
            contactEmail = request.contactEmail,
            occasion = request.occasion,
            guestNote = request.guestNote,
            tables =
                chosen.map { unitId ->
                    val (tableLabel, unitLabel) = labels[unitId] ?: ("?" to "whole")
                    ReservationTable(unitId, tableLabel, unitLabel)
                },
        )
    }

    /** Times near the requested one where this party would still fit. */
    private fun alternativesFor(request: BookingRequest): List<String> = transactions.execute { alternatives(request) } ?: emptyList()

    private fun alternatives(request: BookingRequest): List<String> {
        val turnMinutes = TurnTime.forParty(request.partySize, replica.turnTimeBands(request.restaurantId))
        val length = Duration.ofMinutes(turnMinutes.toLong())
        val closedTables = replica.day(request.restaurantId, request.date)?.closedTableIds.orEmpty()
        return OFFSETS_MINUTES
            .asSequence()
            .map { request.seatingAt.plus(Duration.ofMinutes(it)) }
            .filter { candidate ->
                val units = replica.availableUnits(request.restaurantId, candidate, candidate.plus(length), closedTables)
                OfferBuilder
                    .offersFor(request.partySize, units, replica.combinations(request.restaurantId))
                    .isNotEmpty()
            }.take(MAX_ALTERNATIVES)
            .map { it.toString() }
            .toList()
    }

    private fun chooseUnits(
        request: BookingRequest,
        endsAt: Instant,
        closedTables: Set<UUID>,
    ): List<UUID> {
        if (request.requestedUnitIds.isNotEmpty()) return request.requestedUnitIds

        val available =
            replica.availableUnits(request.restaurantId, request.seatingAt, endsAt, closedTables)
        val offer =
            OfferBuilder
                .offersFor(request.partySize, available, replica.combinations(request.restaurantId))
                .firstOrNull()
                ?: throw slotTakenOrTooLarge(request)
        return offer.unitIds
    }

    /**
     * Tells apart "nothing free then" from "no table here is ever big enough".
     *
     * A guest who could never be seated deserves a different answer from one who arrived a
     * minute too late.
     */
    private fun slotTakenOrTooLarge(request: BookingRequest): DomainError {
        val everyUnit = replica.allUnits(request.restaurantId)
        val combinations = replica.combinations(request.restaurantId)
        val couldEverFit =
            OfferBuilder.offersFor(request.partySize, everyUnit, combinations).isNotEmpty()
        return if (!couldEverFit) {
            val largest = maxOf(everyUnit.maxOfOrNull { it.seats } ?: 0, combinations.maxOfOrNull { it.seatsMax } ?: 0)
            DomainError.PartyTooLarge(largest)
        } else {
            DomainError.SlotTaken(alternatives(request))
        }
    }

    private fun validateParty(
        partySize: Int,
        min: Int,
        max: Int,
    ) {
        if (partySize < min) throw DomainError.Invalid("partySize", "Najmanji broj gostiju je $min")
        if (partySize > max) throw DomainError.PartyTooLarge(max)
    }

    private fun validateHorizon(
        date: LocalDate,
        restaurantClock: RestaurantClock,
        horizonDays: Int,
    ) {
        val today = restaurantClock.businessDateOf(Instant.now(clock))
        if (date.isBefore(today)) throw DomainError.Invalid("date", "Datum je u prošlosti")
        if (date.isAfter(today.plusDays(horizonDays.toLong()))) throw DomainError.BeyondBookingHorizon(horizonDays)
    }

    private fun validateWithinService(
        day: ReplicaDay,
        seatingAt: Instant,
    ) {
        val fits =
            day.windows.any { window ->
                !seatingAt.isBefore(window.opensAt) && !seatingAt.isAfter(window.lastSeatingAt)
            }
        if (!fits) throw DomainError.OutsideServiceHours(seatingAt.toString())
    }

    private companion object {
        val OFFSETS_MINUTES = listOf(-60L, -30L, 30L, 60L, 90L, 120L)
        const val MAX_ALTERNATIVES = 3
    }
}
