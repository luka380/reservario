package com.reservario.timeline

import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.util.JsonFormat
import com.reservario.contracts.identity.v1.IdentityEvents
import com.reservario.contracts.ordering.v1.OrderingEvents
import com.reservario.contracts.reservation.v1.ReservationEvents
import com.reservario.contracts.restaurant.v1.RestaurantEvents
import com.reservario.timeline.config.TimelineConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.google.protobuf.Any as ProtoAny

/**
 * The printer must know every event the system publishes.
 *
 * A type it does not know is not a rendering problem. `JsonFormat` cannot unpack the `Any`,
 * so it writes `{"@type": "…"}` and nothing else — and the timeline is append-only, so what
 * it does not store now it can never store. Every ordering event went in that way for a
 * while: recorded, and empty.
 *
 * Checked against the contracts rather than against a list, because a list is what drifted.
 */
class TimelineRegistryTest {
    private val printer: JsonFormat.Printer = TimelineConfiguration().protobufPrinter()

    private val everyEventType: List<Descriptor> =
        listOf(
            IdentityEvents.getDescriptor(),
            RestaurantEvents.getDescriptor(),
            ReservationEvents.getDescriptor(),
            OrderingEvents.getDescriptor(),
        ).flatMap { it.messageTypes }

    @Test
    fun `every event message in the contracts can be rendered`() {
        val unrenderable =
            everyEventType.filter { descriptor ->
                val packed =
                    ProtoAny
                        .newBuilder()
                        .setTypeUrl("type.googleapis.com/${descriptor.fullName}")
                        .build()
                // A registered type prints its fields; an unknown one prints only its url.
                runCatching { printer.print(packed) }.isFailure
            }

        assertTrue(
            unrenderable.isEmpty(),
            "not registered with the timeline's printer: ${unrenderable.map { it.fullName }}",
        )
    }

    @Test
    fun `the contracts really do define the events this asserts about`() {
        // Guards the guard: if the descriptors came back empty the test above would pass
        // while checking nothing at all.
        assertTrue(everyEventType.size > 20, "found only ${everyEventType.size} event messages")
        assertTrue(everyEventType.any { it.fullName.endsWith("ReceiptIssued") })
        assertTrue(everyEventType.any { it.fullName.endsWith("SessionChanged") })
    }

    @Test
    fun `a payload with fields renders them, not just its type`() {
        val payload =
            ProtoAny.pack(
                com.reservario.contracts.ordering.v1.ReceiptIssued
                    .newBuilder()
                    .setReceiptNumber("2026-000001")
                    .build(),
            )

        val json = printer.print(payload)

        assertTrue(json.contains("2026-000001"), "the payload lost its fields: $json")
        assertEquals(true, json.contains("receiptNumber"))
    }
}
