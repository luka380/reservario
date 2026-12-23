package com.reservario.platform.events

import com.google.protobuf.Message
import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.ActorRef
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.messaging.OutboxRecord
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.security.JwtVerifier
import java.time.Clock
import java.time.Instant
import java.util.UUID
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/**
 * Puts what happened into the outbox, in the envelope every consumer expects.
 *
 * Has to be called inside the transaction that made it happen: the event and the change then
 * exist together or not at all.
 */
open class DomainEvents(
    private val outbox: OutboxRepository,
    private val clock: Clock,
    private val topic: String,
    private val aggregateType: String,
) {
    /**
     * [restaurantId] is absent for what happens to an account rather than at a restaurant.
     * [actorName] is for when the person is known before their call carries a token.
     */
    fun publish(
        eventType: String,
        restaurantId: UUID?,
        streamId: UUID,
        payload: Message,
        actorName: String? = null,
    ) {
        val now = Instant.now(clock)
        val eventId = Uuid7.generate()
        val envelope =
            EventEnvelope
                .newBuilder()
                .setEventId(protoUuid(eventId))
                .setEventType(eventType)
                .setStreamId(protoUuid(streamId))
                .setOccurredAt(
                    Timestamp
                        .newBuilder()
                        .setSeconds(now.epochSecond)
                        .setNanos(now.nano)
                        .build(),
                ).setActor(actor(actorName))
                .setCorrelationId(protoUuid(CallContext.correlationId()))
                .setPayload(ProtoAny.pack(payload))
                .apply { restaurantId?.let { setRestaurantId(protoUuid(it)) } }
                .build()

        outbox.stash(
            OutboxRecord(
                id = eventId,
                aggregateType = aggregateType,
                aggregateId = streamId,
                eventType = eventType,
                topic = topic,
                // Everything about one restaurant stays in the order it happened.
                partitionKey = (restaurantId ?: streamId).toString(),
                payload = envelope.toByteArray(),
                headers = mapOf("correlationId" to CallContext.correlationId().toString()),
            ),
        )
    }

    /** Whoever made the call. The handler has verified their token by the time anything is published. */
    private fun actor(name: String?): ActorRef =
        ActorRef
            .newBuilder()
            .setDisplayName(name ?: CallContext.actorName().orEmpty())
            .apply { CallContext.token()?.let(JwtVerifier::subjectOf)?.let { setUserId(protoUuid(it)) } }
            .build()

    private fun protoUuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()
}
