package com.reservario.reservation

import com.google.protobuf.Message
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.BusinessDay
import com.reservario.contracts.restaurant.v1.BusinessDayOverridden
import com.reservario.contracts.restaurant.v1.Restaurant
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.contracts.restaurant.v1.Table
import com.reservario.contracts.restaurant.v1.TableChanged
import com.reservario.contracts.restaurant.v1.TableRetired
import com.reservario.contracts.restaurant.v1.TableUnit
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.events.EventReader
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.reservation.infrastructure.ReplicaWriter
import com.reservario.reservation.infrastructure.ReservationProtos
import com.reservario.reservation.infrastructure.RestaurantEventConsumer
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/**
 * The replica, driven by the events restaurant-service actually publishes.
 *
 * The consumer is called directly rather than through a broker: what matters here is that the
 * mapping is right and that redelivery is harmless, and a real Kafka in the middle would test
 * Kafka rather than either of those.
 */
@Tag("integration")
class ReplicaConsumerIT {
    private val world = ReservationWorld("replica_consumer_it")
    private val jdbc = world.jdbc
    private val consumer =
        RestaurantEventConsumer(
            ReplicaWriter(jdbc),
            EventReader(IdempotentConsumer(jdbc), world.transactions),
            world.availability,
            world.lifecycle,
        )

    private val restaurantId = UUID.randomUUID()

    @BeforeEach
    fun clean() {
        TestRestaurant.truncate(jdbc)
        jdbc.sql("TRUNCATE processed_event").update()
    }

    private fun protoUuid(id: UUID) = ProtoUuid.newBuilder().setValue(id.toString()).build()

    private fun envelope(
        type: String,
        payload: Message,
        eventId: UUID = Uuid7.generate(),
    ): EventEnvelope =
        EventEnvelope
            .newBuilder()
            .setEventId(protoUuid(eventId))
            .setEventType(type)
            .setRestaurantId(protoUuid(restaurantId))
            .setStreamId(protoUuid(restaurantId))
            .setPayload(ProtoAny.pack(payload))
            .build()

    private fun closedForGood(id: UUID) =
        envelope(
            "restaurant.changed",
            RestaurantChanged
                .newBuilder()
                .setRestaurant(
                    Restaurant
                        .newBuilder()
                        .setId(protoUuid(id))
                        .setName("Kafana")
                        .setStatus("RETIRED"),
                ).build(),
        )

    @Test
    fun `everybody still expected at a restaurant that closes for good is told not to come`() {
        val (closing, other) = List(2) { TestRestaurant(jdbc).apply { seed() } }
        closing.addTable("X1", seats = 4)
        val ours = listOf("T1", "X1").map { world.book(closing, units = listOf(closing.unit(it))) }
        jdbc.sql("UPDATE reservation SET language = 'en' WHERE id = :id").param("id", ours.last().id).update()
        val theirs = world.book(other)
        val event = closedForGood(closing.id)

        consumer.handle(event)
        consumer.handle(event)

        val after = ours.map { world.lifecycle.get(it.id) }
        assertEquals(listOf("CANCELLED", "CANCELLED"), after.map { it.status.name })
        assertEquals(listOf("Restoran je zauvek zatvoren.", "The restaurant has closed for good."), after.map { it.cancelReason })
        assertEquals(
            "CONFIRMED",
            world.lifecycle
                .get(theirs.id)
                .status.name,
        )
        assertEquals(2, countEvents("reservation.cancelled"), "once each")
    }

    private fun countEvents(type: String): Int =
        jdbc
            .sql("SELECT count(*) FROM outbox_event WHERE event_type = :type")
            .param("type", type)
            .query(Int::class.java)
            .single()

    private fun restaurantEvent() =
        envelope(
            "restaurant.changed",
            RestaurantChanged
                .newBuilder()
                .setRestaurant(
                    Restaurant
                        .newBuilder()
                        .setId(protoUuid(restaurantId))
                        .setName("Kafana Tri Šešira")
                        .setTimezone("Europe/Belgrade")
                        .setBookingHorizonDays(45)
                        .setMinPartySize(1)
                        .setMaxPartySize(16)
                        .setStatus("ACTIVE")
                        .build(),
                ).build(),
        )

    private fun tableEvent(
        tableId: UUID,
        label: String,
        units: List<Pair<UUID, Pair<String, Int>>>,
        divisible: Boolean = false,
    ) = envelope(
        "table.changed",
        TableChanged
            .newBuilder()
            .setRestaurantId(protoUuid(restaurantId))
            .setTable(
                Table
                    .newBuilder()
                    .setId(protoUuid(tableId))
                    .setLabel(label)
                    .setSeatsMin(1)
                    .setSeatsMax(units.sumOf { it.second.second })
                    .setDivisible(divisible)
                    .setCombinable(true)
                    .setStatus("ACTIVE")
                    .addAllUnits(
                        units.map { (id, spec) ->
                            TableUnit
                                .newBuilder()
                                .setId(protoUuid(id))
                                .setLabel(spec.first)
                                .setSeats(spec.second)
                                .setStatus("ACTIVE")
                                .build()
                        },
                    ).build(),
            ).build(),
    )

    @Test
    fun `a restaurant event creates the replica row`() {
        consumer.handle(restaurantEvent())

        val name =
            jdbc
                .sql("SELECT name FROM rep_restaurant WHERE id = :id")
                .param("id", restaurantId)
                .query(String::class.java)
                .single()
        assertEquals("Kafana Tri Šešira", name)
        assertEquals(45, horizon())
    }

    @Test
    fun `redelivering an event changes nothing`() {
        val event = restaurantEvent()

        consumer.handle(event)
        consumer.handle(event)
        consumer.handle(event)

        assertEquals(1, count("rep_restaurant"))
        assertEquals(1, count("processed_event"))
    }

    @Test
    fun `two different events are both applied`() {
        consumer.handle(restaurantEvent())
        consumer.handle(restaurantEvent())

        // Same content, different event ids: both are new deliveries, not a redelivery.
        assertEquals(2, count("processed_event"))
        assertEquals(1, count("rep_restaurant"))
    }

    @Test
    fun `a later event updates the replica`() {
        consumer.handle(restaurantEvent())

        val renamed =
            envelope(
                "restaurant.changed",
                RestaurantChanged
                    .newBuilder()
                    .setRestaurant(
                        Restaurant
                            .newBuilder()
                            .setId(protoUuid(restaurantId))
                            .setName("Novo ime")
                            .setTimezone("Europe/Belgrade")
                            .setBookingHorizonDays(30)
                            .setStatus("ACTIVE")
                            .build(),
                    ).build(),
            )
        consumer.handle(renamed)

        assertEquals(30, horizon())
        assertEquals(1, count("rep_restaurant"))
    }

    @Test
    fun `a table arrives with its units in one event`() {
        consumer.handle(restaurantEvent())
        val tableId = UUID.randomUUID()

        consumer.handle(tableEvent(tableId, "T12", listOf(UUID.randomUUID() to ("whole" to 4))))

        assertEquals(1, count("rep_dining_table"))
        assertEquals(1, count("rep_table_unit"))
    }

    @Test
    fun `splitting a table replaces its units without stranding the old one`() {
        consumer.handle(restaurantEvent())
        val tableId = UUID.randomUUID()
        val wholeUnit = UUID.randomUUID()
        consumer.handle(tableEvent(tableId, "T20", listOf(wholeUnit to ("whole" to 12))))

        val halfA = UUID.randomUUID()
        val halfB = UUID.randomUUID()
        consumer.handle(
            tableEvent(tableId, "T20", listOf(halfA to ("A" to 6), halfB to ("B" to 6)), divisible = true),
        )

        val active =
            jdbc
                .sql("SELECT label FROM rep_table_unit WHERE table_id = :id AND status = 'ACTIVE' ORDER BY label")
                .param("id", tableId)
                .query(String::class.java)
                .list()
        assertEquals(listOf("A", "B"), active)
        // The old unit is retired rather than deleted: a reservation may still point at it.
        assertEquals(3, count("rep_table_unit"))
    }

    @Test
    fun `retiring a table retires its units too`() {
        consumer.handle(restaurantEvent())
        val tableId = UUID.randomUUID()
        consumer.handle(tableEvent(tableId, "T99", listOf(UUID.randomUUID() to ("whole" to 2))))

        consumer.handle(
            envelope(
                "table.retired",
                TableRetired
                    .newBuilder()
                    .setRestaurantId(protoUuid(restaurantId))
                    .setTableId(protoUuid(tableId))
                    .setTableLabel("T99")
                    .build(),
            ),
        )

        val statuses =
            jdbc
                .sql("SELECT status FROM rep_table_unit WHERE table_id = :id")
                .param("id", tableId)
                .query(String::class.java)
                .list()
        assertTrue(statuses.all { it == "RETIRED" })
    }

    @Test
    fun `an event type this version does not know is recorded and ignored`() {
        consumer.handle(restaurantEvent())

        // A newer restaurant-service may publish something this build has no opinion about;
        // stalling the partition over it would take availability down with it.
        consumer.handle(envelope("something.new", RestaurantChanged.getDefaultInstance()))

        assertEquals(2, count("processed_event"))
        assertEquals(1, count("rep_restaurant"))
    }

    private fun horizon() =
        jdbc
            .sql("SELECT booking_horizon_days FROM rep_restaurant WHERE id = :id")
            .param("id", restaurantId)
            .query(Int::class.java)
            .single()

    private fun count(table: String) = jdbc.sql("SELECT count(*) FROM $table").query(Int::class.java).single()

    // ---- searches after a change -------------------------------------------

    /** Guests search the stored copy of a day, so a change that leaves it alone has not happened yet. */
    @Test
    fun `a day that closes stops being offered at once`() {
        val restaurant = world.restaurant()
        assertTrue(world.search(restaurant).open)

        consumer.handle(
            envelope(
                "businessday.overridden",
                BusinessDayOverridden
                    .newBuilder()
                    .setRestaurantId(protoUuid(restaurant.id))
                    .setDay(
                        BusinessDay
                            .newBuilder()
                            .setId(protoUuid(UUID.randomUUID()))
                            .setDate(ReservationProtos.date(restaurant.date))
                            .setStatus("CLOSED"),
                    ).build(),
            ).toBuilder().setRestaurantId(protoUuid(restaurant.id)).build(),
        )

        assertFalse(world.search(restaurant).open)
    }

    @Test
    fun `a retired table stops being offered at once`() {
        val restaurant = world.restaurant()
        assertTrue(world.search(restaurant).offers.any { it.offer.label == "T1" })
        val tableId =
            world.replica
                .allUnits(restaurant.id)
                .single { it.tableLabel == "T1" }
                .tableId

        consumer.handle(
            envelope(
                "table.retired",
                TableRetired
                    .newBuilder()
                    .setRestaurantId(protoUuid(restaurant.id))
                    .setTableId(protoUuid(tableId))
                    .build(),
            ).toBuilder().setRestaurantId(protoUuid(restaurant.id)).build(),
        )

        assertTrue(world.search(restaurant).offers.none { it.offer.label == "T1" })
    }
}
