package com.reservario.ordering.infrastructure

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.ordering.domain.Money
import com.reservario.platform.events.EventReader
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import java.time.ZoneId
import java.util.UUID

/** Keeps [HouseReplica] up to date. Reads from the beginning, so a new database fills itself. */
@Component
class HouseConsumer(
    private val replica: HouseReplica,
    private val events: EventReader,
) {
    @KafkaListener(
        topics = [TOPIC],
        groupId = "ordering-service-houses",
        properties = ["auto.offset.reset=earliest"],
    )
    fun onMessage(payload: ByteArray) {
        events.decode(payload)?.let(::handle)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun handle(envelope: EventEnvelope) {
        if (envelope.eventType != CHANGED) return
        events.once(envelope, TOPIC) {
            val restaurant = envelope.payload.unpack(RestaurantChanged::class.java).restaurant
            replica.save(
                House(
                    id = UUID.fromString(restaurant.id.value),
                    name = restaurant.name,
                    timezone = ZoneId.of(restaurant.timezone),
                    currency = restaurant.currency.ifBlank { Money.DEFAULT_CURRENCY },
                    addressLine = restaurant.addressLine.ifBlank { null },
                    city = restaurant.city.ifBlank { null },
                    taxNumber = restaurant.taxNumber.ifBlank { null },
                ),
            )
        }
    }

    companion object {
        const val TOPIC = "reservario.restaurant.events.v1"
        private const val CHANGED = "restaurant.changed"
    }
}
