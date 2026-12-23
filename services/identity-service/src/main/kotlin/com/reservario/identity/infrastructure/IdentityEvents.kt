package com.reservario.identity.infrastructure

import com.google.protobuf.Message
import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.ActorRef
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.identity.v1.RoleAssigned
import com.reservario.contracts.identity.v1.RoleRevoked
import com.reservario.identity.domain.ScopeType
import com.reservario.identity.domain.UserAccount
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
 * timeline-service keeps them, which is how the history of who was granted what comes about.
 */
@Component
class IdentityEvents(
    private val outbox: OutboxRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun roleAssigned(
        user: UserAccount,
        roleKey: String,
        scopeType: ScopeType,
        scopeId: UUID?,
        actorName: String? = null,
    ) = publish(
        eventType = "role.assigned",
        streamId = user.id,
        payload =
            RoleAssigned
                .newBuilder()
                .setUserId(protoUuid(user.id))
                .setUserDisplayName(user.displayName)
                .setRoleKey(roleKey)
                .setScopeType(scopeType.name)
                .apply { scopeId?.let { setScopeId(protoUuid(it)) } }
                .build(),
        actorName = actorName,
    )

    fun roleRevoked(
        user: UserAccount,
        roleKey: String,
        scopeType: ScopeType,
        scopeId: UUID?,
        actorName: String? = null,
    ) = publish(
        eventType = "role.revoked",
        streamId = user.id,
        payload =
            RoleRevoked
                .newBuilder()
                .setUserId(protoUuid(user.id))
                .setUserDisplayName(user.displayName)
                .setRoleKey(roleKey)
                .setScopeType(scopeType.name)
                .apply { scopeId?.let { setScopeId(protoUuid(it)) } }
                .build(),
        actorName = actorName,
    )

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
