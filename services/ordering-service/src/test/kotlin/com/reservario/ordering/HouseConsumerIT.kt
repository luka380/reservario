package com.reservario.ordering

import com.google.protobuf.Message
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.Restaurant
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.ordering.infrastructure.HouseConsumer
import com.reservario.platform.events.EventReader
import com.reservario.platform.messaging.IdempotentConsumer
import org.junit.jupiter.api.Tag
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** What the till copies from restaurant-service, one event at a time and sometimes twice. */
@Tag("integration")
class HouseConsumerIT {
    private val till = Till("house_consumer_it")
    private val consumer = HouseConsumer(till.houses, EventReader(IdempotentConsumer(till.jdbc), till.transactions))
    private val restaurant = UUID.randomUUID()

    private fun uuid(value: UUID) = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private fun event(
        type: String,
        payload: Message,
    ): EventEnvelope =
        EventEnvelope
            .newBuilder()
            .setEventId(uuid(UUID.randomUUID()))
            .setEventType(type)
            .setPayload(ProtoAny.pack(payload))
            .build()

    private fun named(name: String) =
        event(
            "restaurant.changed",
            RestaurantChanged
                .newBuilder()
                .setRestaurant(
                    Restaurant
                        .newBuilder()
                        .setId(uuid(restaurant))
                        .setName(name)
                        .setTimezone("Europe/Rome")
                        .setCurrency("EUR"),
                ).build(),
        )

    @Test
    fun `an event delivered twice, or after a newer one, changes nothing`() {
        val first = named("Staro ime")
        consumer.handle(first)
        consumer.handle(named("Novo ime"))
        consumer.handle(first)

        val house = till.houses.house(restaurant)
        assertEquals("Novo ime", house.name)
        assertEquals("EUR", house.currency)
        assertEquals("Europe/Rome", house.timezone.id)
    }

    @Test
    fun `a restaurant nobody has told it about is an ordinary one in Belgrade`() {
        val unknown = till.houses.house(UUID.randomUUID())

        assertEquals("RSD", unknown.currency)
        assertEquals("Europe/Belgrade", unknown.timezone.id)
    }
}
