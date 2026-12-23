package com.reservario.notification.infrastructure

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component

/**
 * Keeps the restaurant-name replica current.
 *
 * Reads from the beginning, unlike everything else here: a replica has to know the restaurants
 * that were there before it was, and copying a name twice tells nobody anything.
 */
@Component
class RestaurantEventConsumer(
    private val names: RestaurantNames,
    private val events: EventReader,
) {
    @KafkaListener(
        topics = [TOPIC],
        groupId = GROUP,
        containerFactory = "protobufListenerContainerFactory",
        properties = ["auto.offset.reset=earliest"],
    )
    fun onMessage(payload: ByteArray) {
        events.decode(payload)?.let(::record)
    }

    /** Exposed so a test can drive the same path without a broker in the way. */
    fun record(envelope: EventEnvelope) {
        if (envelope.eventType != RESTAURANT_CHANGED) return
        events.once(envelope, GROUP) {
            val restaurant = envelope.payload.unpack(RestaurantChanged::class.java).restaurant
            names.upsert(restaurant.id.toUuid(), restaurant.name, restaurant.timezone.ifBlank { "Europe/Belgrade" })
        }
    }

    private companion object {
        const val TOPIC = "reservario.restaurant.events.v1"
        const val GROUP = "notification-service-restaurants"
        const val RESTAURANT_CHANGED = "restaurant.changed"
    }
}
