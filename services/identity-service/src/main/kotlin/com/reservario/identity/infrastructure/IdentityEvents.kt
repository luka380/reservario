package com.reservario.identity.infrastructure

import com.google.protobuf.Message
import com.reservario.contracts.identity.v1.RoleAssigned
import com.reservario.contracts.identity.v1.RoleRevoked
import com.reservario.identity.domain.ScopeType
import com.reservario.identity.domain.UserAccount
import com.reservario.platform.events.DomainEvents
import com.reservario.platform.messaging.OutboxRepository
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/**
 * Publishes identity events through the outbox, never directly.
 *
 * timeline-service keeps them, which is how the history of who was granted what comes about.
 */
@Component
class IdentityEvents(
    outbox: OutboxRepository,
    clock: Clock,
) : DomainEvents(outbox, clock, topic = "reservario.identity.events.v1", aggregateType = "user") {
    fun roleAssigned(
        user: UserAccount,
        roleKey: String,
        scopeType: ScopeType,
        scopeId: UUID?,
        actorName: String? = null,
    ) = publishRole(
        eventType = "role.assigned",
        user = user,
        scopeType = scopeType,
        scopeId = scopeId,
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
    ) = publishRole(
        eventType = "role.revoked",
        user = user,
        scopeType = scopeType,
        scopeId = scopeId,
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

    private fun publishRole(
        eventType: String,
        user: UserAccount,
        scopeType: ScopeType,
        scopeId: UUID?,
        payload: Message,
        actorName: String?,
    ) = publish(
        eventType = eventType,
        // A role held at a restaurant is part of that restaurant's history too.
        restaurantId = scopeId.takeIf { scopeType == ScopeType.RESTAURANT },
        streamId = user.id,
        payload = payload,
        actorName = actorName,
    )

    private fun protoUuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()
}
