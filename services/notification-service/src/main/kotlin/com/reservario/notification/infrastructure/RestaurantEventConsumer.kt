package com.reservario.notification.infrastructure

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.platform.messaging.IdempotentConsumer
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * Keeps the restaurant-name replica current.
 *
 * The only reason this service listens to restaurant events at all. Everything else it needs
 * travels on the reservation and ordering topics.
 */
@Component
class RestaurantEventConsumer(
    private val names: RestaurantNames,
    private val idempotency: IdempotentConsumer,
    private val transactions: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        topics = [TOPIC],
        groupId = GROUP,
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
        if (envelope.eventType != RESTAURANT_CHANGED) return
        record(envelope)
    }

    /** Exposed so a test can drive the same path without a broker in the way. */
    fun record(envelope: EventEnvelope) {
        val changed =
            try {
                envelope.payload.unpack(RestaurantChanged::class.java)
            } catch (e: InvalidProtocolBufferException) {
                log.warn("restaurant event {} did not carry a Restaurant", envelope.eventId.value, e)
                return
            }
        val restaurant = changed.restaurant

        transactions.execute {
            idempotency.once(UUID.fromString(envelope.eventId.value), GROUP) {
                names.upsert(
                    UUID.fromString(restaurant.id.value),
                    restaurant.name,
                    restaurant.timezone.ifBlank { "Europe/Belgrade" },
                )
            }
        }
    }

    private companion object {
        const val TOPIC = "reservario.restaurant.events.v1"
        const val GROUP = "notification-service-restaurants"
        const val RESTAURANT_CHANGED = "restaurant.changed"
    }
}
