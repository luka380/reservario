package com.reservario.restaurant.infrastructure

import com.google.protobuf.Message
import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.ActorRef
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.messaging.OutboxRecord
import com.reservario.platform.messaging.OutboxRepository
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.UUID
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/**
 * Publishes restaurant events through the outbox.
 *
 * reservation-service builds its read-only replica of tables, units, combinations and
 * business days from these, so an event that is not emitted is a table nobody can book.
 */
@Component
class RestaurantEvents(
    private val outbox: OutboxRepository,
    private val clock: Clock,
) {
    fun publish(
        eventType: String,
        restaurantId: UUID,
        streamId: UUID,
        payload: Message,
    ) {
        val now = Instant.now(clock)
        val eventId = Uuid7.generate()
        val envelope =
            EventEnvelope
                .newBuilder()
                .setEventId(protoUuid(eventId))
                .setEventType(eventType)
                .setRestaurantId(protoUuid(restaurantId))
                .setStreamId(protoUuid(streamId))
                .setOccurredAt(
                    Timestamp
                        .newBuilder()
                        .setSeconds(now.epochSecond)
                        .setNanos(now.nano)
                        .build(),
                ).setActor(ActorRef.newBuilder().setDisplayName(CallContext.actorName().orEmpty()).build())
                .setCorrelationId(protoUuid(CallContext.correlationId()))
                .setPayload(ProtoAny.pack(payload))
                .build()

        outbox.stash(
            OutboxRecord(
                id = eventId,
                aggregateType = "restaurant",
                aggregateId = streamId,
                eventType = eventType,
                topic = TOPIC,
                // Keyed by restaurant so every event for one restaurant stays strictly ordered.
                partitionKey = restaurantId.toString(),
                payload = envelope.toByteArray(),
                headers = mapOf("correlationId" to CallContext.correlationId().toString()),
            ),
        )
    }

    private fun protoUuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private companion object {
        const val TOPIC = "reservario.restaurant.events.v1"
    }
}
