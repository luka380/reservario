package com.reservario.gateway.events

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import java.time.Instant

/** One thing that happened, in the shape the browser wants it. */
data class LiveEvent(
    val eventId: String,
    val eventType: String,
    val restaurantId: String,
    val streamId: String,
    val occurredAt: String,
    val actor: String,
)

/**
 * Kafka in, browser out.
 *
 * The floor view has to move on its own — a reservation booked on the website should appear
 * on the host's screen without anyone pressing refresh. The gateway stores nothing, so it
 * can afford to sit on a fan-out sink and hand the same event to every screen watching that
 * restaurant.
 *
 * The sink drops events for a subscriber that has fallen behind rather than slowing the
 * broker down for everyone else: a stalled browser tab is not worth back-pressuring an
 * evening service. A client that misses one asks for the day again.
 */
@Component
class LiveEvents {
    private val log = LoggerFactory.getLogger(javaClass)

    private val sink: Sinks.Many<LiveEvent> = Sinks.many().multicast().directBestEffort()

    // No group id here on purpose: it comes from the consumer factory, which gives every
    // gateway instance its own. Sharing a group would split the partitions between them, and
    // a screen connected to the wrong instance would simply never see the event.
    @KafkaListener(
        topics = [RESTAURANT_TOPIC, RESERVATION_TOPIC, ORDERING_TOPIC],
        containerFactory = "protobufListenerContainerFactory",
    )
    fun onMessage(payload: ByteArray) {
        val envelope =
            try {
                EventEnvelope.parseFrom(payload)
            } catch (e: InvalidProtocolBufferException) {
                log.warn("discarding unreadable event of {} bytes", payload.size, e)
                return
            }
        publish(envelope)
    }

    /** Exposed so a test can push an event through without a broker in the way. */
    fun publish(envelope: EventEnvelope) {
        sink.tryEmitNext(
            LiveEvent(
                eventId = envelope.eventId.value,
                eventType = envelope.eventType,
                restaurantId = envelope.restaurantId.value,
                streamId = envelope.streamId.value,
                occurredAt =
                    Instant
                        .ofEpochSecond(envelope.occurredAt.seconds, envelope.occurredAt.nanos.toLong())
                        .toString(),
                actor = envelope.actor.displayName,
            ),
        )
    }

    /** Everything happening at one restaurant, from the moment the client subscribed. */
    fun forRestaurant(restaurantId: String): Flux<LiveEvent> = sink.asFlux().filter { it.restaurantId == restaurantId }

    private companion object {
        const val RESTAURANT_TOPIC = "reservario.restaurant.events.v1"
        const val RESERVATION_TOPIC = "reservario.reservation.events.v1"
        const val ORDERING_TOPIC = "reservario.ordering.events.v1"
    }
}
