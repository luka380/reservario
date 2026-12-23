package com.reservario.reservation.infrastructure

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.ordering.v1.SessionChanged
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.reservation.application.AvailabilityService
import com.reservario.reservation.application.WalkInParty
import com.reservario.reservation.application.WalkInTables
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

/**
 * Follows the sessions ordering-service opens, for the sake of the ones with no booking.
 *
 * A party with a booking already holds its table through the booking, and is moved and released
 * with it, so those sessions are left alone.
 */
@Component
class SessionEventConsumer(
    private val walkIns: WalkInTables,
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
        if (envelope.eventType !in TYPES) return
        val session = envelope.payload.unpack(SessionChanged::class.java).session
        if (session.reservationId.value.isNotBlank() || session.tableUnitIdsCount == 0) return

        val occurredAt = Instant.ofEpochSecond(envelope.occurredAt.seconds, envelope.occurredAt.nanos.toLong())
        val party =
            WalkInParty(
                sessionId = UUID.fromString(session.id.value),
                restaurantId = UUID.fromString(envelope.restaurantId.value),
                unitIds = session.tableUnitIdsList.map { UUID.fromString(it.value) },
                guests = session.guestCount,
                from = occurredAt,
            )
        val handled =
            transactions.execute {
                idempotency.once(UUID.fromString(envelope.eventId.value), TOPIC) {
                    // Moving is leaving one table and sitting down at another.
                    walkIns.release(party.sessionId, occurredAt)
                    if (envelope.eventType != CLOSED) walkIns.claim(party)
                }
            }
        // After the commit, so that nobody rebuilds the day from what it was before.
        if (handled) availability.forgetPeriod(party.restaurantId, occurredAt, occurredAt)
    }

    companion object {
        const val TOPIC = "reservario.ordering.events.v1"
        private const val CLOSED = "session.closed"
        private val TYPES = setOf("session.opened", "session.moved", CLOSED)
    }
}
