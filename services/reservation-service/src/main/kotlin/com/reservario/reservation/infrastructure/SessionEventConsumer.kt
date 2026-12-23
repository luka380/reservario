package com.reservario.reservation.infrastructure

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.ordering.v1.SessionChanged
import com.reservario.platform.events.EventReader
import com.reservario.reservation.application.AvailabilityService
import com.reservario.reservation.application.ReservationLifecycleService
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.infrastructure.ReservationProtos.toUuidOrNull
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component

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
    private val events: EventReader,
) {
    @KafkaListener(
        topics = [TOPIC],
        groupId = "reservation-service-sessions",
    )
    fun onMessage(payload: ByteArray) {
        events.decode(payload)?.let(::handle)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun handle(envelope: EventEnvelope) {
        if (envelope.eventType != CLOSED) return
        val session = envelope.payload.unpack(SessionChanged::class.java).session
        val reservationId = session.reservationId.toUuidOrNull() ?: return
        var changed: Reservation? = null
        events.once(envelope, TOPIC) { changed = lifecycle.followClosedBill(reservationId) }
        // After the commit, so that nobody rebuilds the day from what it was before.
        changed?.let { availability.forgetDay(it.restaurantId, it.businessDate) }
    }

    companion object {
        const val TOPIC = "reservario.ordering.events.v1"
        private const val CLOSED = "session.closed"
    }
}
