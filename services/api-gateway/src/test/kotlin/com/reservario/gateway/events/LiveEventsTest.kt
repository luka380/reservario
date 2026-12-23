package com.reservario.gateway.events

import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.ActorRef
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.common.v1.Uuid
import reactor.test.StepVerifier
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A screen watching one restaurant must not see another restaurant's evening.
 *
 * The filter is the only thing standing between the two, because every gateway consumes
 * every partition of every topic.
 */
class LiveEventsTest {
    private val events = LiveEvents()
    private val mine = "11111111-1111-7111-8111-111111111111"
    private val theirs = "22222222-2222-7222-8222-222222222222"

    private fun envelope(
        restaurantId: String,
        type: String,
    ): EventEnvelope =
        EventEnvelope
            .newBuilder()
            .setEventId(Uuid.newBuilder().setValue("33333333-3333-7333-8333-333333333333"))
            .setEventType(type)
            .setRestaurantId(Uuid.newBuilder().setValue(restaurantId))
            .setStreamId(Uuid.newBuilder().setValue("44444444-4444-7444-8444-444444444444"))
            .setOccurredAt(Timestamp.newBuilder().setSeconds(1788000000))
            .setActor(ActorRef.newBuilder().setDisplayName("Marko Petrović"))
            .build()

    @Test
    fun `only events for the subscribed restaurant reach the screen`() {
        StepVerifier
            .create(events.forRestaurant(mine))
            .then {
                events.publish(envelope(theirs, "reservation.confirmed"))
                events.publish(envelope(mine, "reservation.seated"))
            }.assertNext { event ->
                kotlin.test.assertEquals("reservation.seated", event.eventType)
                kotlin.test.assertEquals("Marko Petrović", event.actor)
            }.thenCancel()
            .verify(Duration.ofSeconds(5))
    }

    @Test
    fun `the instant survives the trip as an ISO string the browser can read`() {
        StepVerifier
            .create(events.forRestaurant(mine))
            .then { events.publish(envelope(mine, "table.split")) }
            .assertNext { event -> kotlin.test.assertEquals("2026-08-29T10:40:00Z", event.occurredAt) }
            .thenCancel()
            .verify(Duration.ofSeconds(5))
    }
}
