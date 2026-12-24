package com.reservario.reservation.infrastructure

import com.google.protobuf.Timestamp
import com.reservario.platform.grpc.WireValues
import com.reservario.reservation.domain.Guest
import com.reservario.reservation.domain.Offer
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.infrastructure.ReservationProtos.toLocalDateOrNull
import com.reservario.reservation.infrastructure.ReservationProtos.toUuidOrNull
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import com.reservario.contracts.common.v1.BusinessDate as ProtoDate
import com.reservario.contracts.common.v1.Uuid as ProtoUuid
import com.reservario.contracts.reservation.v1.AvailabilityOffer as ProtoOffer
import com.reservario.contracts.reservation.v1.Guest as ProtoGuest
import com.reservario.contracts.reservation.v1.Place as ProtoPlace
import com.reservario.contracts.reservation.v1.Reservation as ProtoReservation

object ReservationProtos {
    fun uuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()

    fun ProtoUuid.toUuidOrNull(): UUID? = WireValues.uuidOrNull(value)

    fun date(value: LocalDate): ProtoDate =
        ProtoDate
            .newBuilder()
            .setYear(value.year)
            .setMonth(value.monthValue)
            .setDay(value.dayOfMonth)
            .build()

    fun ProtoDate.toLocalDateOrNull(): LocalDate? = WireValues.dateOrNull(year, month, day)

    fun timestamp(value: Instant): Timestamp =
        Timestamp
            .newBuilder()
            .setSeconds(value.epochSecond)
            .setNanos(value.nano)
            .build()

    fun guest(guest: Guest): ProtoGuest =
        ProtoGuest
            .newBuilder()
            .setId(uuid(guest.id))
            .apply { guest.userId?.let { setUserId(uuid(it)) } }
            .setFullName(guest.fullName)
            .setPhone(guest.phone.orEmpty())
            .setEmail(guest.email.orEmpty())
            .addAllTags(guest.tags)
            .setNote(guest.note.orEmpty())
            .setVisitsCount(guest.visitsCount)
            .setNoShowCount(guest.noShowCount)
            .build()

    fun offer(offer: Offer): ProtoOffer =
        ProtoOffer
            .newBuilder()
            .addAllTableUnitIds(offer.unitIds.map(::uuid))
            .setLabel(offer.label)
            .setSeats(offer.seats)
            .setAreaName(offer.areaName)
            .setRequiresMerge(offer.requiresMerge)
            .build()

    fun place(restaurant: ReplicaRestaurant): ProtoPlace =
        ProtoPlace
            .newBuilder()
            .setName(restaurant.name)
            .setTimezone(restaurant.timezone)
            .setPhone(restaurant.phone.orEmpty())
            .setTakesBookings(restaurant.takesBookings)
            .build()

    /** Without the staff's note, or the guest record with its tags, note and no-show count. */
    fun reservationForGuest(reservation: Reservation): ProtoReservation = reservation(reservation.copy(staffNote = null))

    fun reservation(
        reservation: Reservation,
        guest: Guest? = null,
    ): ProtoReservation =
        ProtoReservation
            .newBuilder()
            .setId(uuid(reservation.id))
            .setRestaurantId(uuid(reservation.restaurantId))
            .setCode(reservation.code)
            .setBusinessDate(date(reservation.businessDate))
            .setSeatingAt(timestamp(reservation.seatingAt))
            .setEndsAt(timestamp(reservation.endsAt))
            .setPartySize(reservation.partySize)
            .setTurnMinutes(reservation.turnMinutes)
            .setStatus(reservation.status.name)
            .setSource(reservation.source)
            .apply { guest?.let { setGuest(guest(it)) } }
            .setContactName(reservation.contactName)
            .setContactPhone(reservation.contactPhone.orEmpty())
            .setContactEmail(reservation.contactEmail.orEmpty())
            .setOccasion(reservation.occasion.orEmpty())
            .setGuestNote(reservation.guestNote.orEmpty())
            .setStaffNote(reservation.staffNote.orEmpty())
            .addAllTableUnitIds(reservation.tables.map { uuid(it.unitId) })
            // Labels travel with the reservation so a consumer never has to look up a table
            // that may since have been retired.
            .addAllTableLabels(reservation.tables.map { it.label() })
            .setVersion(reservation.version)
            .setLanguage(reservation.language)
            .setCancelReason(reservation.cancelReason.orEmpty())
            .apply {
                reservation.tableReadyAt?.let { setTableReadyAt(timestamp(it)) }
                reservation.seatedAt?.let { setSeatedAt(timestamp(it)) }
                if (reservation.status == ReservationStatus.SEATED) reservation.heldUntil?.let { setHeldUntil(timestamp(it)) }
            }.build()
}
