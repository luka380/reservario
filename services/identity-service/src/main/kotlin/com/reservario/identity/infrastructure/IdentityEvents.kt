package com.reservario.identity.infrastructure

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
 * Publishes identity events through the outbox, never directly.
 *
 * Nothing consumes these yet — timeline-service arrives in Phase 5 — but emitting them now
 * means the history of who was granted what exists from the first user onwards rather than
 * starting halfway through the project.
 */
@Component
class IdentityEvents(
    private val outbox: OutboxRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun publish(
        eventType: String,
        streamId: UUID,
        payload: Message,
        actorName: String? = null,
    ) {
        val now = Instant.now(clock)
        val envelope =
            EventEnvelope
                .newBuilder()
                .setEventId(protoUuid(Uuid7.generate()))
                .setEventType(eventType)
                .setStreamId(protoUuid(streamId))
                .setStreamSeq(0)
                .setOccurredAt(
                    Timestamp
                        .newBuilder()
                        .setSeconds(now.epochSecond)
                        .setNanos(now.nano)
                        .build(),
                ).setActor(
                    ActorRef
                        .newBuilder()
                        .setDisplayName(actorName ?: CallContext.actorName().orEmpty())
                        .build(),
                ).setCorrelationId(protoUuid(CallContext.correlationId()))
                .setPayload(ProtoAny.pack(payload))
                .build()

        outbox.stash(
            OutboxRecord(
                id = UUID.fromString(envelope.eventId.value),
                aggregateType = "user",
                aggregateId = streamId,
                eventType = eventType,
                topic = TOPIC,
                partitionKey = streamId.toString(),
                payload = envelope.toByteArray(),
                headers = mapOf("correlationId" to CallContext.correlationId().toString()),
            ),
        )
    }

    private fun protoUuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private companion object {
        const val TOPIC = "reservario.identity.events.v1"
    }
}
