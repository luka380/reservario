package com.reservario.ordering

import com.google.protobuf.Message
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.Restaurant
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.contracts.restaurant.v1.Table
import com.reservario.contracts.restaurant.v1.TableChanged
import com.reservario.contracts.restaurant.v1.TableRetired
import com.reservario.contracts.restaurant.v1.TableUnit
import com.reservario.ordering.infrastructure.HouseConsumer
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.messaging.IdempotentConsumer
import org.junit.jupiter.api.Tag
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** What the till copies from restaurant-service, one event at a time and sometimes twice. */
@Tag("integration")
class HouseConsumerIT {
    private val till = Till("house_consumer_it")
    private val consumer = HouseConsumer(till.houses, IdempotentConsumer(till.jdbc), till.transactions)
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

    private fun table(
        id: UUID,
        vararg units: Pair<UUID, String>,
    ) = event(
        "table.changed",
        TableChanged
            .newBuilder()
            .setRestaurantId(uuid(restaurant))
            .setTable(
                Table
                    .newBuilder()
                    .setId(uuid(id))
                    .setLabel("T1")
                    .addAllUnits(
                        units.map { (unit, label) ->
                            TableUnit
                                .newBuilder()
                                .setId(uuid(unit))
                                .setLabel(label)
                                .setStatus("ACTIVE")
                                .build()
                        },
                    ),
            ).build(),
    )

    private fun label(unit: UUID) =
        till.houses
            .tables(restaurant, listOf(unit), listOf("?"))
            .single()
            .label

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
    fun `a divided table is known by its halves, and a retired one not at all`() {
        val id = UUID.randomUUID()
        val whole = UUID.randomUUID()
        val left = UUID.randomUUID()
        consumer.handle(table(id, whole to "whole"))
        assertEquals("T1", label(whole))

        consumer.handle(table(id, left to "A", UUID.randomUUID() to "B"))
        assertEquals("T1/A", label(left))
        assertFailsWith<DomainError.Invalid> { label(whole) }

        consumer.handle(
            event(
                "table.retired",
                TableRetired
                    .newBuilder()
                    .setRestaurantId(uuid(restaurant))
                    .setTableId(uuid(id))
                    .build(),
            ),
        )
        assertFailsWith<DomainError.Invalid> { label(left) }
    }

    @Test
    fun `a restaurant nobody has told it about is an ordinary one in Belgrade`() {
        val unknown = till.houses.house(UUID.randomUUID())

        assertEquals("RSD", unknown.currency)
        assertEquals("Europe/Belgrade", unknown.timezone.id)
    }
}
