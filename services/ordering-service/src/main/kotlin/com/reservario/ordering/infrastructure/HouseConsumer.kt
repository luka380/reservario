package com.reservario.ordering.infrastructure

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.contracts.restaurant.v1.TableChanged
import com.reservario.contracts.restaurant.v1.TableRetired
import com.reservario.ordering.domain.Money
import com.reservario.platform.messaging.IdempotentConsumer
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.ZoneId
import java.util.UUID

/** Keeps [HouseReplica] up to date. Reads from the beginning, so a new database fills itself. */
@Component
class HouseConsumer(
    private val replica: HouseReplica,
    private val idempotency: IdempotentConsumer,
    private val transactions: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        topics = [TOPIC],
        groupId = "ordering-service-houses",
        containerFactory = "protobufListenerContainerFactory",
        properties = ["auto.offset.reset=earliest"],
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
        if (envelope.eventType !in HANDLED) return
        transactions.execute { idempotency.once(UUID.fromString(envelope.eventId.value), TOPIC) { apply(envelope) } }
    }

    private fun apply(envelope: EventEnvelope) {
        when (envelope.eventType) {
            RESTAURANT -> {
                val restaurant = envelope.payload.unpack(RestaurantChanged::class.java).restaurant
                replica.save(
                    House(
                        id = UUID.fromString(restaurant.id.value),
                        name = restaurant.name,
                        timezone = ZoneId.of(restaurant.timezone),
                        currency = restaurant.currency.ifBlank { Money.DEFAULT_CURRENCY },
                        addressLine = restaurant.addressLine.ifBlank { null },
                        city = restaurant.city.ifBlank { null },
                    ),
                )
            }
            TABLE -> {
                val event = envelope.payload.unpack(TableChanged::class.java)
                replica.saveTable(
                    restaurantId = UUID.fromString(event.restaurantId.value),
                    tableId = UUID.fromString(event.table.id.value),
                    units =
                        event.table.unitsList.filter { it.status != "RETIRED" }.map {
                            val label = if (it.label == WHOLE_UNIT) event.table.label else "${event.table.label}/${it.label}"
                            SessionTable(UUID.fromString(it.id.value), label)
                        },
                )
            }
            TABLE_RETIRED ->
                replica.retireTable(
                    UUID.fromString(
                        envelope.payload
                            .unpack(TableRetired::class.java)
                            .tableId.value,
                    ),
                )
        }
    }

    companion object {
        const val TOPIC = "reservario.restaurant.events.v1"
        private const val RESTAURANT = "restaurant.changed"
        private const val TABLE = "table.changed"
        private const val TABLE_RETIRED = "table.retired"
        private val HANDLED = setOf(RESTAURANT, TABLE, TABLE_RETIRED)

        /** The one unit of a table nobody has divided. */
        private const val WHOLE_UNIT = "whole"
    }
}
