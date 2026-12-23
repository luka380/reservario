package com.reservario.notification.infrastructure

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.identity.v1.RoleAssigned
import com.reservario.contracts.identity.v1.RoleRevoked
import com.reservario.contracts.restaurant.v1.PublishedShift
import com.reservario.contracts.restaurant.v1.ShiftCancelled
import com.reservario.contracts.restaurant.v1.ShiftPublished
import com.reservario.notification.application.NotificationService
import com.reservario.notification.application.Recipient
import com.reservario.notification.domain.NotificationKind
import com.reservario.notification.domain.RoleNotice
import com.reservario.notification.domain.ShiftNotice
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.UUID
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** Tells people about their own shifts and roles. */
@Component
class StaffEventConsumer(
    private val notifications: NotificationService,
    private val restaurants: RestaurantNames,
    private val events: EventReader,
    private val clock: Clock,
) {
    @KafkaListener(
        topics = [RESTAURANT_TOPIC, IDENTITY_TOPIC],
        groupId = "notification-service-staff",
        containerFactory = "protobufListenerContainerFactory",
    )
    fun onMessage(payload: ByteArray) {
        events.decode(payload)?.let(::handle)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun handle(envelope: EventEnvelope) {
        val tell: (EventEnvelope) -> Unit =
            when (envelope.eventType) {
                "shift.published" -> ::shiftsPublished
                "shift.cancelled" -> ::shiftCancelled
                "role.assigned" -> ::roleAssigned
                "role.revoked" -> ::roleRevoked
                else -> return
            }
        events.once(envelope, CONSUMER) { tell(envelope) }
    }

    private fun shiftsPublished(envelope: EventEnvelope) {
        val event = envelope.payload.unpack(ShiftPublished::class.java)
        event.shiftsList.forEach { tellAboutShift(NotificationKind.SHIFT_PUBLISHED, event.restaurantId.toUuid(), it) }
    }

    /** Nobody was told about a shift that was still a draft, so nobody is told that it is off. */
    private fun shiftCancelled(envelope: EventEnvelope) {
        val event = envelope.payload.unpack(ShiftCancelled::class.java)
        if (event.wasPublished) tellAboutShift(NotificationKind.SHIFT_CANCELLED, event.restaurantId.toUuid(), event.shift)
    }

    private fun tellAboutShift(
        kind: NotificationKind,
        restaurantId: UUID,
        shift: PublishedShift,
    ) {
        val endsAt = Instant.ofEpochSecond(shift.endsAt.seconds)
        if (endsAt.isBefore(Instant.now(clock))) return
        val restaurant = restaurants.find(restaurantId)
        notifications.deliver(
            notice = ShiftNotice(kind, restaurant.name, Instant.ofEpochSecond(shift.startsAt.seconds), endsAt, restaurant.timezone),
            restaurantId = restaurantId,
            to = Recipient(shift.userId.toUuidOrNull()),
            path = MY_SHIFTS,
        )
    }

    private fun roleAssigned(envelope: EventEnvelope) {
        val event = envelope.payload.unpack(RoleAssigned::class.java)
        tellAboutRole(event.scopeType, event.scopeId, event.userId, event.roleKey, granted = true)
    }

    private fun roleRevoked(envelope: EventEnvelope) {
        val event = envelope.payload.unpack(RoleRevoked::class.java)
        tellAboutRole(event.scopeType, event.scopeId, event.userId, event.roleKey, granted = false)
    }

    /** A role on the whole platform is not news: every guest has one from signing up. */
    private fun tellAboutRole(
        scopeType: String,
        scopeId: ProtoUuid,
        userId: ProtoUuid,
        roleKey: String,
        granted: Boolean,
    ) {
        if (scopeType != "RESTAURANT") return
        val restaurantId = scopeId.toUuid()
        notifications.deliver(
            notice = RoleNotice(restaurants.find(restaurantId).name, roleKey, granted),
            restaurantId = restaurantId,
            to = Recipient(userId.toUuidOrNull()),
        )
    }

    private companion object {
        const val RESTAURANT_TOPIC = "reservario.restaurant.events.v1"
        const val IDENTITY_TOPIC = "reservario.identity.events.v1"
        const val CONSUMER = "staff-notices"
        const val MY_SHIFTS = "/moje-smene"
    }
}
