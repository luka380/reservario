package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationCode
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.domain.ReservationTable
import com.reservario.reservation.infrastructure.GuestRepository
import com.reservario.reservation.infrastructure.Occupancy
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReservationEventPublisher
import com.reservario.reservation.infrastructure.ReservationRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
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
    val language: String = "sr",
) {
    fun validate() {
        if (contactName.isBlank()) throw DomainError.Invalid("contactName", "Ime je obavezno")
        BookingText.name(contactName)
        BookingText.phone(contactPhone)
        BookingText.email(contactEmail)
        BookingText.occasion(occasion)
        BookingText.note("guestNote", guestNote)
        // A guest who books for themselves has to be reachable, and to be able to get back to it.
        if (source == "WEB" && contactPhone.isNullOrBlank() && contactEmail.isNullOrBlank()) {
            throw DomainError.Invalid("contactPhone", "Ostavite telefon ili email")
        }
    }
}

/**
 * Turns a request for a table into a booking, or explains why it cannot.
 *
 * Everything here happens in one local transaction that ends at the exclusion constraint.
 * There is no lock to take: the database decides, and the loser of a race gets alternatives
 * rather than an error page. Only when the table was our choice and not theirs do we choose
 * again, since somebody taking one table is no reason to refuse a party while others are free.
 */
@Service
class BookingService(
    private val replica: ReplicaRepository,
    private val reservations: ReservationRepository,
    private val guests: GuestRepository,
    private val events: ReservationEventPublisher,
    private val transactions: TransactionTemplate,
    clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val planner = SeatingPlanner(replica, reservations, clock)

    /**
     * Books a table, and explains the alternatives if the moment has just gone.
     *
     * The transaction is managed here rather than by an annotation because a constraint
     * violation aborts the PostgreSQL transaction outright: no further statement can run on
     * that connection. Suggesting other times therefore has to happen *after* the failed
     * transaction has ended, which an annotation on this method could not express.
     */
    fun book(request: BookingRequest): Reservation {
        request.validate()
        return try {
            attempt(request)
        } catch (taken: DomainError.SlotTaken) {
            throw DomainError.SlotTaken(transactions.execute { planner.alternatives(request.toSeating()) }).apply { initCause(taken) }
        }
    }

    private fun attempt(request: BookingRequest): Reservation {
        repeat(if (request.requestedUnitIds.isEmpty()) MOST_CHOICES else 0) {
            try {
                return transactions.execute { create(request) }
            } catch (beaten: BeatenToIt) {
                log.debug("a table chosen for {} guests went to somebody else, choosing again", request.partySize, beaten)
            }
        }
        return try {
            transactions.execute { create(request) }
        } catch (beaten: BeatenToIt) {
            throw beaten.taken
        }
    }

    /** The table was free when it was chosen. A plain [DomainError.SlotTaken] means that none is. */
    private class BeatenToIt(
        val taken: DomainError.SlotTaken,
    ) : RuntimeException(taken)

    /** Everything that must commit or roll back together. */
    private fun create(request: BookingRequest): Reservation {
        val seating = planner.plan(request.toSeating())
        if (seating.businessDate != request.date) {
            throw DomainError.Invalid("date", "Datum i vreme rezervacije se ne slažu")
        }
        val reservation = assemble(request, seating)
        reservations.insert(reservation)

        // The constraint decides here. Anything already holding one of these units for an
        // overlapping period makes this fail, and the transaction takes the reservation with it.
        try {
            seating.unitIds.forEach { unitId ->
                reservations.occupy(
                    Occupancy(
                        restaurantId = request.restaurantId,
                        unitId = unitId,
                        from = request.seatingAt,
                        to = seating.endsAt,
                        kind = "RESERVATION",
                        reservationId = reservation.id,
                    ),
                )
            }
        } catch (taken: DomainError.SlotTaken) {
            throw BeatenToIt(taken)
        }

        events.reservationChanged(reservation, "confirmed")
        log.info("reservation {} confirmed for {} at {}", reservation.code, request.partySize, request.seatingAt)
        return reservation
    }

    private fun BookingRequest.toSeating() =
        SeatingRequest(
            restaurantId = restaurantId,
            seatingAt = seatingAt,
            partySize = partySize,
            byStaff = source != "WEB",
            requestedUnitIds = requestedUnitIds,
        )

    private fun assemble(
        request: BookingRequest,
        seating: Seating,
    ): Reservation {
        val labels = replica.unitLabels(seating.unitIds)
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
            businessDate = seating.businessDate,
            seatingAt = request.seatingAt,
            endsAt = seating.endsAt,
            partySize = request.partySize,
            turnMinutes = seating.turnMinutes,
            status = ReservationStatus.CONFIRMED,
            source = request.source,
            guestId = guest.id,
            contactName = request.contactName,
            contactPhone = request.contactPhone,
            contactEmail = request.contactEmail,
            occasion = request.occasion,
            guestNote = request.guestNote,
            language = request.language,
            tables =
                seating.unitIds.map { unitId ->
                    val (tableLabel, unitLabel) = labels[unitId] ?: ("?" to "whole")
                    ReservationTable(unitId, tableLabel, unitLabel)
                },
        )
    }

    private companion object {
        /** More than there are tables to lose, one after another, in all but the largest rooms. */
        const val MOST_CHOICES = 40
    }
}
