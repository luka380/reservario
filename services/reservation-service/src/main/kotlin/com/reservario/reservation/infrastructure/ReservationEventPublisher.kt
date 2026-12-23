package com.reservario.reservation.infrastructure

import com.reservario.contracts.reservation.v1.GuestUpserted
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.contracts.reservation.v1.TableBlocked
import com.reservario.contracts.reservation.v1.TablesReassigned
import com.reservario.reservation.domain.Guest
import com.reservario.reservation.domain.Reservation
import org.springframework.stereotype.Component
import java.util.UUID
import com.reservario.contracts.reservation.v1.Guest as ProtoGuest
import com.reservario.contracts.reservation.v1.Reservation as ProtoReservation

@Component
class ReservationEventPublisher(
    private val events: ReservationEvents,
    private val guests: GuestRepository,
) {
    fun reservationChanged(
        reservation: Reservation,
        change: String,
    ) {
        events.publish(
            eventType = "reservation.$change",
            restaurantId = reservation.restaurantId,
            streamId = reservation.id,
            payload =
                ReservationChanged
                    .newBuilder()
                    .setRestaurantId(ReservationProtos.uuid(reservation.restaurantId))
                    .setReservation(withAccount(reservation))
                    .setChange(change)
                    .build(),
        )
    }

    /**
     * The booking, and whose account it is, so that a message can reach them in the app.
     *
     * Ids only. The guest's record also holds what the staff wrote about them, and an event
     * is kept for longer, and read by more services, than that should be.
     */
    private fun withAccount(reservation: Reservation): ProtoReservation {
        val booking = ReservationProtos.reservation(reservation)
        val guest = reservation.guestId?.let(guests::find) ?: return booking
        val account = guest.userId ?: return booking
        return booking
            .toBuilder()
            .setGuest(
                ProtoGuest
                    .newBuilder()
                    .setId(ReservationProtos.uuid(guest.id))
                    .setUserId(ReservationProtos.uuid(account)),
            ).build()
    }

    /** Merge, divide and move all report the labels before and after, for the timeline. */
    fun tablesReassigned(
        reservation: Reservation,
        previousLabels: List<String>,
        merged: Boolean,
        divided: Boolean,
    ) {
        events.publish(
            eventType =
                if (merged) {
                    "tables.merged"
                } else if (divided) {
                    "table.divided"
                } else {
                    "reservation.tables.assigned"
                },
            restaurantId = reservation.restaurantId,
            streamId = reservation.id,
            payload =
                TablesReassigned
                    .newBuilder()
                    .setRestaurantId(ReservationProtos.uuid(reservation.restaurantId))
                    .setReservationId(ReservationProtos.uuid(reservation.id))
                    .addAllPreviousLabels(previousLabels)
                    .addAllNewLabels(reservation.tables.map { it.label() })
                    .setMerged(merged)
                    .setDivided(divided)
                    .addAllNewTableUnitIds(reservation.tables.map { ReservationProtos.uuid(it.unitId) })
                    .build(),
        )
    }

    fun tableBlocked(
        restaurantId: UUID,
        labels: List<String>,
        reason: String?,
    ) {
        events.publish(
            eventType = "table.blocked",
            restaurantId = restaurantId,
            streamId = restaurantId,
            payload =
                TableBlocked
                    .newBuilder()
                    .setRestaurantId(ReservationProtos.uuid(restaurantId))
                    .addAllTableLabels(labels)
                    .setReason(reason.orEmpty())
                    .build(),
        )
    }

    fun tableUnblocked(
        restaurantId: UUID,
        labels: List<String>,
    ) {
        events.publish(
            eventType = "table.unblocked",
            restaurantId = restaurantId,
            streamId = restaurantId,
            payload =
                TableBlocked
                    .newBuilder()
                    .setRestaurantId(ReservationProtos.uuid(restaurantId))
                    .addAllTableLabels(labels)
                    .build(),
        )
    }

    /** The name only. What the staff write about a guest stays in this service's database. */
    fun guestUpserted(
        restaurantId: UUID,
        guest: Guest,
    ) {
        events.publish(
            eventType = "guest.upserted",
            restaurantId = restaurantId,
            streamId = guest.id,
            payload =
                GuestUpserted
                    .newBuilder()
                    .setRestaurantId(ReservationProtos.uuid(restaurantId))
                    .setGuest(ProtoGuest.newBuilder().setId(ReservationProtos.uuid(guest.id)).setFullName(guest.fullName))
                    .build(),
        )
    }
}
