package com.reservario.reservation.infrastructure

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.AreaChanged
import com.reservario.contracts.restaurant.v1.BusinessDayMaterialized
import com.reservario.contracts.restaurant.v1.BusinessDayOverridden
import com.reservario.contracts.restaurant.v1.CombinationChanged
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.contracts.restaurant.v1.TableChanged
import com.reservario.contracts.restaurant.v1.TableRetired
import com.reservario.contracts.restaurant.v1.TurnTimesChanged
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.reservation.application.AvailabilityService
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.util.UUID

/**
 * Maintains the replica from restaurant-service's event stream.
 *
 * Delivery is at-least-once, so every event is claimed in `processed_event` before it is
 * applied and the claim rolls back with the handler if that fails. An unknown event type is
 * recorded and ignored rather than retried forever: a newer restaurant-service may publish
 * something this version has no opinion about, and stalling the whole partition over it would
 * take availability down with it.
 */
@Component
class RestaurantEventConsumer(
    internal val writer: ReplicaWriter,
    private val idempotency: IdempotentConsumer,
    private val transactions: TransactionTemplate,
    private val availability: AvailabilityService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        topics = [TOPIC],
        groupId = "reservation-service-replica",
        containerFactory = "protobufListenerContainerFactory",
    )
    fun onMessage(payload: ByteArray) {
        val envelope = EventEnvelope.parseFrom(payload)
        handle(envelope)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun handle(envelope: EventEnvelope) {
        val eventId = UUID.fromString(envelope.eventId.value)
        val applied = transactions.execute { idempotency.once(eventId, TOPIC) { apply(envelope) } }
        if (applied) forgetAvailability(envelope)
    }

    /** After the commit: a search in between would rebuild the day from the old schedule. */
    private fun forgetAvailability(envelope: EventEnvelope) {
        if (envelope.eventType !in HANDLERS) return
        val restaurantId = UUID.fromString(envelope.restaurantId.value)
        val day =
            when (envelope.eventType) {
                "businessday.materialized" -> envelope.payload.unpack(BusinessDayMaterialized::class.java).day
                "businessday.overridden", "businessday.today.edited" ->
                    envelope.payload.unpack(BusinessDayOverridden::class.java).day
                else -> null
            }
        if (day == null) {
            availability.forgetAll(restaurantId)
        } else {
            availability.forgetDay(restaurantId, LocalDate.of(day.date.year, day.date.month, day.date.day))
        }
    }

    private fun apply(envelope: EventEnvelope) {
        val handler = HANDLERS[envelope.eventType]
        if (handler == null) {
            log.debug("ignoring restaurant event type {}", envelope.eventType)
            return
        }
        handler(this, envelope)
    }

    companion object {
        const val TOPIC = "reservario.restaurant.events.v1"

        private val applyArea: RestaurantEventConsumer.(EventEnvelope) -> Unit = {
            val event = it.payload.unpack(AreaChanged::class.java)
            writer.upsertArea(UUID.fromString(event.restaurantId.value), event.area)
        }

        private val applyCombination: RestaurantEventConsumer.(EventEnvelope) -> Unit = {
            val event = it.payload.unpack(CombinationChanged::class.java)
            writer.upsertCombination(UUID.fromString(event.restaurantId.value), event.combination)
        }

        /**
         * What this version knows how to apply.
         *
         * A type that is missing here is recorded as processed and ignored: a newer
         * restaurant-service may publish something this build has no opinion about, and
         * stalling the partition over it would take availability down with it.
         */
        private val HANDLERS: Map<String, RestaurantEventConsumer.(EventEnvelope) -> Unit> =
            mapOf(
                "restaurant.changed" to {
                    writer.upsertRestaurant(it.payload.unpack(RestaurantChanged::class.java).restaurant)
                },
                "area.upserted" to applyArea,
                "area.retired" to applyArea,
                "table.changed" to {
                    val event = it.payload.unpack(TableChanged::class.java)
                    writer.upsertTable(UUID.fromString(event.restaurantId.value), event.table)
                },
                "table.retired" to {
                    writer.retireTable(
                        UUID.fromString(
                            it.payload
                                .unpack(TableRetired::class.java)
                                .tableId.value,
                        ),
                    )
                },
                "combination.defined" to applyCombination,
                "combination.retired" to applyCombination,
                "turntimes.changed" to {
                    val event = it.payload.unpack(TurnTimesChanged::class.java)
                    writer.replaceTurnTimes(UUID.fromString(event.restaurantId.value), event.bandsList)
                },
                "businessday.materialized" to {
                    val event = it.payload.unpack(BusinessDayMaterialized::class.java)
                    writer.upsertBusinessDay(UUID.fromString(event.restaurantId.value), event.day)
                },
                "businessday.overridden" to {
                    val event = it.payload.unpack(BusinessDayOverridden::class.java)
                    writer.upsertBusinessDay(UUID.fromString(event.restaurantId.value), event.day)
                },
                "businessday.today.edited" to {
                    val event = it.payload.unpack(BusinessDayOverridden::class.java)
                    writer.upsertBusinessDay(UUID.fromString(event.restaurantId.value), event.day)
                },
            )
    }
}
