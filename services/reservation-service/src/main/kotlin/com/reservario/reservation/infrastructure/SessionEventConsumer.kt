package com.reservario.reservation.infrastructure

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.ordering.v1.SessionChanged
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.reservation.application.AvailabilityService
import com.reservario.reservation.application.ReservationLifecycleService
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.infrastructure.ReservationProtos.toUuidOrNull
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * Lets a party go when their bill is closed.
 *
 * The till closes in one step and this follows, however late, so a browser that loses its
 * connection half way cannot leave a table taken by people who have gone home.
 */
@Component
class SessionEventConsumer(
    private val lifecycle: ReservationLifecycleService,
    private val availability: AvailabilityService,
    private val idempotency: IdempotentConsumer,
    private val transactions: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        topics = [TOPIC],
        groupId = "reservation-service-sessions",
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
        if (envelope.eventType != CLOSED) return
        val session = envelope.payload.unpack(SessionChanged::class.java).session
        val reservationId = session.reservationId.toUuidOrNull() ?: return
        var changed: Reservation? = null
        transactions.executeWithoutResult {
            idempotency.once(UUID.fromString(envelope.eventId.value), TOPIC) {
                changed = lifecycle.followClosedBill(reservationId)
            }
        }
        // After the commit, so that nobody rebuilds the day from what it was before.
        changed?.let { availability.forgetDay(it.restaurantId, it.businessDate) }
    }

    companion object {
        const val TOPIC = "reservario.ordering.events.v1"
        private const val CLOSED = "session.closed"
    }
}
