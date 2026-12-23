package com.reservario.ordering.infrastructure

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.contracts.reservation.v1.TablesReassigned
import com.reservario.ordering.application.BillingAppService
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
    private val bills: BillingAppService,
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
        val follow: (EventEnvelope) -> Unit =
            when (envelope.eventType) {
                SEATED -> ::open
                in REASSIGNED -> ::move
                COMPLETED -> ::close
                else -> return
            }
        val eventId = UUID.fromString(envelope.eventId.value)
        transactions.execute { idempotency.once(eventId, TOPIC) { follow(envelope) } }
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

    private fun move(envelope: EventEnvelope) {
        val event = envelope.payload.unpack(TablesReassigned::class.java)
        orders.followReservation(
            restaurantId = UUID.fromString(event.restaurantId.value),
            reservationId = UUID.fromString(event.reservationId.value),
            tables =
                event.newTableUnitIdsList.mapIndexed { index, unitId ->
                    SessionTable(UUID.fromString(unitId.value), event.newLabelsList.getOrElse(index) { "?" })
                },
        )
    }

    /** The host has let the party go. A bill that still has something on it stays open, in plain sight. */
    private fun close(envelope: EventEnvelope) {
        val event = envelope.payload.unpack(ReservationChanged::class.java)
        bills.closeIfPaid(UUID.fromString(event.restaurantId.value), UUID.fromString(event.reservation.id.value))
    }

    companion object {
        const val TOPIC = "reservario.reservation.events.v1"
        private const val SEATED = "reservation.seated"
        private const val COMPLETED = "reservation.completed"
        private val REASSIGNED = setOf("reservation.tables.assigned", "tables.merged", "table.divided")
        private val SYSTEM = UUID.fromString("00000000-0000-0000-0000-000000000000")
    }
}
