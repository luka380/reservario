package com.reservario.identity.infrastructure

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.RestaurantCreated
import com.reservario.contracts.restaurant.v1.StaffDeactivated
import com.reservario.identity.application.MembershipService
import com.reservario.platform.events.EventReader
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Turns who owns and who works at a restaurant into roles.
 *
 * restaurant-service decides that somebody opened a restaurant or left one; only
 * identity-service writes roles. An access token already issued keeps its roles until it
 * expires, which is at most ten minutes.
 */
@Component
class RestaurantEventConsumer(
    private val membership: MembershipService,
    private val events: EventReader,
) {
    @KafkaListener(
        topics = [TOPIC],
        groupId = "identity-service",
    )
    fun onMessage(payload: ByteArray) {
        events.decode(payload)?.let(::handle)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun handle(envelope: EventEnvelope) {
        val apply: () -> Unit =
            when (envelope.eventType) {
                "restaurant.created" -> {
                    { ownerOf(envelope.payload.unpack(RestaurantCreated::class.java)) }
                }
                "staff.deactivated" -> {
                    { left(envelope.payload.unpack(StaffDeactivated::class.java)) }
                }
                else -> return
            }
        events.once(envelope, TOPIC, apply)
    }

    private fun ownerOf(event: RestaurantCreated) =
        membership.makeOwner(
            userId = UUID.fromString(event.ownerUserId.value),
            restaurantId = UUID.fromString(event.restaurantId.value),
        )

    private fun left(event: StaffDeactivated) =
        membership.removeStaffRoles(
            userId = UUID.fromString(event.userId.value),
            restaurantId = UUID.fromString(event.restaurantId.value),
        )

    companion object {
        const val TOPIC = "reservario.restaurant.events.v1"
    }
}
