package com.reservario.notification.infrastructure

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.notification.application.NotificationService
import com.reservario.notification.application.Recipient
import com.reservario.notification.domain.BookingNotice
import com.reservario.notification.domain.Language
import com.reservario.notification.domain.NotificationKind
import com.reservario.platform.events.EventReader
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Turns reservation events into things a guest sees.
 *
 * Only the changes a guest cares about produce a message. Seating and completion are recorded
 * on the timeline but do not earn an email: a guest who is already sitting at the table does
 * not need to be told they have been seated.
 */
@Component
class ReservationEventConsumer(
    private val notifications: NotificationService,
    private val upcoming: UpcomingRepository,
    private val restaurants: RestaurantNames,
    private val events: EventReader,
) {
    @KafkaListener(
        topics = [TOPIC],
        groupId = "notification-service",
    )
    fun onMessage(payload: ByteArray) {
        events.decode(payload)?.let(::handle)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun handle(envelope: EventEnvelope) {
        if (envelope.eventType !in CHANGES) return
        events.once(envelope, TOPIC) { apply(envelope) }
    }

    private fun apply(envelope: EventEnvelope) {
        val event = envelope.payload.unpack(ReservationChanged::class.java)
        val reservation = event.reservation
        val restaurantId = event.restaurantId.toUuid()
        val restaurant = restaurants.find(restaurantId)
        val booking =
            UpcomingReservation(
                reservationId = reservation.id.toUuid(),
                restaurantId = restaurantId,
                restaurantName = restaurant.name,
                guestUserId = reservation.guest.userId.toUuidOrNull(),
                contactName = reservation.contactName,
                contactEmail = reservation.contactEmail.ifBlank { null },
                code = reservation.code,
                seatingAt = Instant.ofEpochSecond(reservation.seatingAt.seconds),
                partySize = reservation.partySize,
                tableLabels = reservation.tableLabelsList.toList(),
                status = reservation.status,
                language = Language.of(reservation.language),
            )
        // Kept up to date by every change, also those the guest is not told about: a party that
        // is already at the table must not be reminded to come.
        upcoming.upsert(booking)

        GUEST_FACING[envelope.eventType]?.let { kind ->
            notifications.deliver(
                notice = BookingNotice(kind, booking.summary(restaurant.timezone), reservation.cancelReason.ifBlank { null }),
                restaurantId = restaurantId,
                to = Recipient(booking.guestUserId, booking.contactEmail, booking.language),
                path = booking.path,
            )
        }
    }

    companion object {
        const val TOPIC = "reservario.reservation.events.v1"

        /** Guest-facing changes only. */
        private val GUEST_FACING =
            mapOf(
                "reservation.confirmed" to NotificationKind.RESERVATION_CONFIRMED,
                "reservation.modified" to NotificationKind.RESERVATION_MODIFIED,
                "reservation.cancelled" to NotificationKind.RESERVATION_CANCELLED,
                "reservation.table_ready" to NotificationKind.TABLE_READY,
            )

        private val CHANGES =
            GUEST_FACING.keys + setOf("reservation.seated", "reservation.completed", "reservation.no_show")
    }
}
