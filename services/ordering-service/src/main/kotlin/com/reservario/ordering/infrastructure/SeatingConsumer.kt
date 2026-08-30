package com.reservario.ordering.infrastructure

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.ordering.application.OrderAppService
import com.reservario.platform.messaging.IdempotentConsumer
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * Opens a table session when a party is seated.
 *
 * The host seats the party in reservation-service and the till has the table ready without
 * anybody typing it in twice. A redelivered event opens nothing: the reservation already has
 * its session, and the unique index would refuse a second one anyway.
 */
@Component
class SeatingConsumer(
    private val orders: OrderAppService,
    private val idempotency: IdempotentConsumer,
    private val transactions: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        topics = [TOPIC],
        groupId = "ordering-service",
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
        if (envelope.eventType != SEATED) return
        val eventId = UUID.fromString(envelope.eventId.value)
        transactions.execute { idempotency.once(eventId, TOPIC) { open(envelope) } }
    }

    private fun open(envelope: EventEnvelope) {
        val event = envelope.payload.unpack(ReservationChanged::class.java)
        val reservation = event.reservation
        val tables =
            reservation.tableUnitIdsList.mapIndexed { index, unitId ->
                SessionTable(
                    unitId = UUID.fromString(unitId.value),
                    label = reservation.tableLabelsList.getOrElse(index) { "?" },
                )
            }
        if (tables.isEmpty()) {
            log.warn("reservation {} was seated with no tables; no session opened", reservation.code)
            return
        }

        orders.open(
            restaurantId = UUID.fromString(event.restaurantId.value),
            reservationId = UUID.fromString(reservation.id.value),
            tables = tables,
            guestCount = reservation.partySize,
            openedBy =
                envelope.actor.userId.value
                    .takeIf(String::isNotBlank)
                    ?.let(UUID::fromString) ?: SYSTEM,
        )
    }

    companion object {
        const val TOPIC = "reservario.reservation.events.v1"
        private const val SEATED = "reservation.seated"
        private val SYSTEM = UUID.fromString("00000000-0000-0000-0000-000000000000")
    }
}
