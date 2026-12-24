package com.reservario.restaurant.infrastructure

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.identity.v1.ProfileChanged
import com.reservario.platform.events.EventReader
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import java.util.UUID

/** Somebody has changed their name, so the staff lists they are on change with it. */
@Component
class ProfileConsumer(
    private val staff: StaffRepository,
    private val events: EventReader,
) {
    @KafkaListener(
        topics = [TOPIC],
        groupId = "restaurant-service-profiles",
        properties = ["auto.offset.reset=earliest"],
    )
    fun onMessage(payload: ByteArray) {
        events.decode(payload)?.let(::handle)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun handle(envelope: EventEnvelope) {
        if (envelope.eventType != "profile.changed") return
        val event = envelope.payload.unpack(ProfileChanged::class.java)
        events.once(envelope, TOPIC) { staff.rename(UUID.fromString(event.userId.value), event.displayName) }
    }

    private companion object {
        const val TOPIC = "reservario.identity.events.v1"
    }
}
