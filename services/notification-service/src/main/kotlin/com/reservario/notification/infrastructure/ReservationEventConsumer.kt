package com.reservario.notification.infrastructure

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.notification.application.NotificationService
import com.reservario.notification.domain.NotificationKind
import com.reservario.notification.domain.ReservationSummary
import com.reservario.platform.messaging.IdempotentConsumer
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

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
    private val idempotency: IdempotentConsumer,
    private val transactions: TransactionTemplate,
    private val restaurants: RestaurantNames,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        topics = [TOPIC],
        groupId = "notification-service",
        containerFactory = "protobufListenerContainerFactory",
    )
    fun onMessage(payload: ByteArray) {
        val envelope =
            try {
                EventEnvelope.parseFrom(payload)
            } catch (e: InvalidProtocolBufferException) {
                log.error("discarding unreadable event of {} bytes", payload.size, e)
                return
            }
        handle(envelope)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun handle(envelope: EventEnvelope) {
        val eventId = UUID.fromString(envelope.eventId.value)
        transactions.execute { idempotency.once(eventId, TOPIC) { apply(envelope) } }
    }

    private fun apply(envelope: EventEnvelope) {
        val kind = KINDS[envelope.eventType] ?: return
        val event = envelope.payload.unpack(ReservationChanged::class.java)
        val reservation = event.reservation
        val restaurantId = UUID.fromString(envelope.restaurantId.value)
        // The replica, or the platform's name if this service has not seen the restaurant
        // yet. A guest whose confirmation arrives before the restaurant's event should still
        // get it; a slightly generic subject beats no email.
        val restaurantName = restaurants.nameOf(restaurantId) ?: RESTAURANT_FALLBACK

        val summary =
            ReservationSummary(
                code = reservation.code,
                guestName = reservation.contactName,
                restaurantName = restaurantName,
                seatingAt = Instant.ofEpochSecond(reservation.seatingAt.seconds),
                partySize = reservation.partySize,
                tableLabels = reservation.tableLabelsList.toList(),
            )

        upcoming.upsert(
            UpcomingReservation(
                reservationId = UUID.fromString(reservation.id.value),
                restaurantId = restaurantId,
                restaurantName = restaurantName,
                guestUserId =
                    reservation.guest.userId.value
                        .takeIf(String::isNotBlank)
                        ?.let(UUID::fromString),
                contactName = reservation.contactName,
                contactEmail = reservation.contactEmail.ifBlank { null },
                code = reservation.code,
                seatingAt = summary.seatingAt,
                partySize = reservation.partySize,
                tableLabels = reservation.tableLabelsList.toList(),
                status = reservation.status,
            ),
        )

        notifications.deliver(
            kind = kind,
            restaurantId = UUID.fromString(event.restaurantId.value),
            userId =
                reservation.guest.userId.value
                    .takeIf(String::isNotBlank)
                    ?.let(UUID::fromString),
            email = reservation.contactEmail.ifBlank { null },
            reservation = summary,
        )
    }

    companion object {
        const val TOPIC = "reservario.reservation.events.v1"

        /** Guest-facing changes only. */
        private val KINDS =
            mapOf(
                "reservation.confirmed" to NotificationKind.RESERVATION_CONFIRMED,
                "reservation.modified" to NotificationKind.RESERVATION_MODIFIED,
                "reservation.cancelled" to NotificationKind.RESERVATION_CANCELLED,
            )

        /**
         * Used only until this service has seen the restaurant's own event.
         *
         * A reservation event carries a snapshot of the booking but not of the restaurant,
         * and calling restaurant-service here would put it on the path of sending an email.
         * [RestaurantNames] keeps a replica instead; this is what a message says in the gap
         * before the first `restaurant.changed` arrives.
         */
        const val RESTAURANT_FALLBACK = "Reservario"
    }
}
