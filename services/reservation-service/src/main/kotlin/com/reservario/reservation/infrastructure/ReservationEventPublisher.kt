package com.reservario.reservation.infrastructure

import com.reservario.contracts.reservation.v1.GuestUpserted
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.contracts.reservation.v1.TableBlocked
import com.reservario.contracts.reservation.v1.TablesReassigned
import com.reservario.reservation.domain.Guest
import com.reservario.reservation.domain.Reservation
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class ReservationEventPublisher(
    private val events: ReservationEvents,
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
                    .setReservation(ReservationProtos.reservation(reservation))
                    .setChange(change)
                    .build(),
        )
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
                    .setGuest(ReservationProtos.guest(guest))
                    .build(),
        )
    }
}
