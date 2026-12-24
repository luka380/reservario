package com.reservario.reservation

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.testing.Containers
import com.reservario.reservation.application.AvailabilityService
import com.reservario.reservation.application.AvailabilitySource
import com.reservario.reservation.application.BookingRequest
import com.reservario.reservation.application.BookingService
import com.reservario.reservation.application.Doors
import com.reservario.reservation.application.ReservationLifecycleService
import com.reservario.reservation.infrastructure.AvailabilityProjector
import com.reservario.reservation.infrastructure.GuestRepository
import com.reservario.reservation.infrastructure.HoldStore
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReservationEventPublisher
import com.reservario.reservation.infrastructure.ReservationEvents
import com.reservario.reservation.infrastructure.ReservationRepository
import com.reservario.reservation.infrastructure.SeatingStopRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory
import org.springframework.data.redis.connection.RedisStandaloneConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The read path, across all three tiers.
 *
 * The point of the test is not that the cache is fast — it is that the cache, the projection
 * and a rebuild straight from PostgreSQL give the same answer, which is what makes the first
 * two safe to throw away.
 */
@Tag("integration")
class AvailabilityIT {
    private val dataSource = Containers.migrated("availability_it", "classpath:db/shared", "classpath:db/migration")
    private val jdbc = JdbcClient.create(dataSource)
    private val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    private val clock = SettableClock()

    private val json =
        jacksonObjectMapper()

    // uuidRepresentation must be stated: the driver refuses to guess how to encode a UUID,
    // and every id in this document is one.
    private val mongo =
        MongoTemplate(
            SimpleMongoClientDatabaseFactory(
                "${Containers.mongo.replicaSetUrl}?retryWrites=false&uuidRepresentation=standard",
            ),
        )

    private val redis =
        StringRedisTemplate(
            LettuceConnectionFactory(RedisStandaloneConfiguration(Containers.redisHost(), Containers.redisPort()))
                .also { it.afterPropertiesSet() },
        ).also { it.afterPropertiesSet() }

    private val replica = ReplicaRepository(jdbc)
    private val projector = AvailabilityProjector(jdbc, replica, mongo, redis, json, ReservationRepository(jdbc))
    private val availability = AvailabilityService(projector, HoldStore(redis), replica, clock)
    private val booking =
        BookingService(
            replica,
            ReservationRepository(jdbc),
            GuestRepository(jdbc),
            ReservationEventPublisher(ReservationEvents(OutboxRepository(jdbc), clock), GuestRepository(jdbc)),
            transactions,
            clock,
        )

    private lateinit var restaurant: TestRestaurant

    @BeforeEach
    fun seed() {
        TestRestaurant.truncate(jdbc)
        mongo.getCollection("availability_day").drop()
        redis.connectionFactory?.connection?.use { it.serverCommands().flushAll() }
        restaurant = TestRestaurant(jdbc).also { it.seed() }
        clock.now = restaurant.seatingAt.minus(Duration.ofDays(1))
    }

    private fun search(
        party: Int = 2,
        preferred: java.time.Instant? = null,
    ) = availability.search(
        restaurantId = restaurant.id,
        date = restaurant.date,
        partySize = party,
        preferredAt = preferred,
        windowMinutes = 60,
        preferredAreaId = null,
    )

    @Test
    fun `a cold lookup rebuilds from the database and finds tables`() {
        val result = search()

        assertEquals(AvailabilitySource.DATABASE, result.source)
        assertTrue(result.open)
        assertTrue(result.offers.isNotEmpty())
    }

    @Test
    fun `the second lookup comes from the cache`() {
        search()

        val second = search()

        assertEquals(AvailabilitySource.CACHE, second.source)
    }

    @Test
    fun `after the cache is dropped the projection still answers`() {
        search()
        projector.invalidate(restaurant.id, restaurant.date)

        val result = search()

        assertEquals(AvailabilitySource.PROJECTION, result.source)
    }

    @Test
    fun `a rebuild puts right what the cheap copies have wrong`() {
        search()
        // Behind the application's back, as a mistake would be.
        jdbc.sql("UPDATE rep_business_day SET status = 'CLOSED' WHERE restaurant_id = :id").param("id", restaurant.id).update()
        assertTrue(search().open)

        val days = availability.rebuildAll(restaurant.id)

        assertTrue(days > 1)
        val result = search()
        assertEquals(AvailabilitySource.CACHE to false, result.source to result.open)
    }

    @Test
    fun `all three tiers give the same answer`() {
        val fromDatabase = search()
        val fromCache = search()
        projector.invalidate(restaurant.id, restaurant.date)
        val fromProjection = search()

        assertEquals(AvailabilitySource.DATABASE, fromDatabase.source)
        assertEquals(AvailabilitySource.CACHE, fromCache.source)
        assertEquals(AvailabilitySource.PROJECTION, fromProjection.source)

        val labels = { result: com.reservario.reservation.application.AvailabilityResult ->
            result.offers.map { offer -> offer.offer.label to offer.seatingAt }.toSet()
        }
        assertEquals(labels(fromDatabase), labels(fromCache))
        assertEquals(labels(fromDatabase), labels(fromProjection))
    }

    @Test
    fun `a booking removes that table from the offers at that time`() {
        booking.book(
            BookingRequest(
                restaurantId = restaurant.id,
                date = restaurant.date,
                seatingAt = restaurant.seatingAt,
                partySize = 2,
                requestedUnitIds = listOf(restaurant.unit("T1")),
                contactPhone = "060123456",
                contactName = "Marko",
            ),
        )
        availability.invalidate(restaurant.id, restaurant.date)

        val atThatTime = search(preferred = restaurant.seatingAt).offers.filter { it.seatingAt == restaurant.seatingAt }

        assertTrue(atThatTime.none { it.offer.label == "T1" }, "a table already held must not be offered")
        assertTrue(atThatTime.isNotEmpty(), "the other tables are still free")
    }

    @Test
    fun `the same table is offered again once the party has finished`() {
        booking.book(
            BookingRequest(
                restaurantId = restaurant.id,
                date = restaurant.date,
                seatingAt = restaurant.seatingAt,
                partySize = 2,
                requestedUnitIds = listOf(restaurant.unit("T1")),
                contactPhone = "060123456",
                contactName = "Marko",
            ),
        )
        availability.invalidate(restaurant.id, restaurant.date)

        val later = restaurant.seatingAt.plus(Duration.ofHours(2))
        val offers = search(preferred = later).offers.filter { it.seatingAt == later }

        assertTrue(offers.any { it.offer.label == "T1" }, "ninety minutes later the table has turned over")
    }

    @Test
    fun `a party of nine is offered the pre-approved merge`() {
        val offers = search(party = 9).offers

        assertTrue(offers.isNotEmpty())
        assertTrue(offers.all { it.offer.requiresMerge })
        assertTrue(offers.any { it.offer.label == "T5+T6" })
    }

    @Test
    fun `a party too large for anything is offered nothing`() {
        assertTrue(search(party = 18).offers.isEmpty())
    }

    @Test
    fun `turn time follows the party size`() {
        assertEquals(90, search(party = 2).offers.first().turnMinutes)
        assertEquals(105, search(party = 4).offers.first().turnMinutes)
    }

    @Test
    fun `offers near a preferred time come back closest first`() {
        val preferred = restaurant.seatingAt.plus(Duration.ofMinutes(30))

        val times = search(preferred = preferred).offers.map { it.seatingAt }.distinct()

        assertEquals(preferred, times.first(), "the requested time should lead when it is free")
    }

    /**
     * A restaurant that serves lunch and dinner must still be bookable at nine.
     *
     * The candidate times were bounded by taking the first twelve of the day. With lunch on
     * a half-hour grid and dinner on a quarter-hour one, twelve ran out during the early
     * evening — so the rest of the night was never evaluated and a guest who did not name a
     * time could not book it. The bound is now per service and spread across it.
     */
    @Test
    fun `the last seating of the evening is offered even on a day with two services`() {
        val dinnerOpens = restaurant.seatingAt.minus(java.time.Duration.ofHours(2))
        restaurant.addWindow(
            name = "Ručak",
            opensAt = dinnerOpens.minus(java.time.Duration.ofHours(7)),
            lastSeatingAt = dinnerOpens.minus(java.time.Duration.ofHours(4)),
            slotIntervalMinutes = 30,
        )
        // The seeded dinner runs from two hours before `seatingAt` to four hours after it.
        val lastSeating = restaurant.seatingAt.plus(java.time.Duration.ofHours(4))
        projector.invalidate(restaurant.id, restaurant.date)

        val offered = search().offers.map { it.seatingAt }.toSet()

        assertTrue(
            lastSeating in offered,
            "the evening's last seating should be bookable, got up to ${offered.maxOrNull()}",
        )
        assertTrue(offered.any { it < dinnerOpens }, "lunch should still be offered too")
    }

    @Test
    fun `both services are represented rather than only the earlier one`() {
        val dinnerOpens = restaurant.seatingAt.minus(java.time.Duration.ofHours(2))
        restaurant.addWindow(
            name = "Ručak",
            opensAt = dinnerOpens.minus(java.time.Duration.ofHours(7)),
            lastSeatingAt = dinnerOpens.minus(java.time.Duration.ofHours(4)),
            slotIntervalMinutes = 15,
        )
        projector.invalidate(restaurant.id, restaurant.date)

        val times = search().offers.map { it.seatingAt }.toSet()
        val lunch = times.count { it < dinnerOpens }
        val dinner = times.count { it >= dinnerOpens }

        assertTrue(lunch > 0 && dinner > 0, "expected both services, got lunch=$lunch dinner=$dinner")
    }

    @Test
    fun `a closed day offers nothing and says why`() {
        jdbc
            .sql("UPDATE rep_business_day SET status = 'CLOSED' WHERE restaurant_id = :id")
            .param("id", restaurant.id)
            .update()
        availability.invalidate(restaurant.id, restaurant.date)

        val result = search()

        assertTrue(!result.open)
        assertEquals("Zatvoreno", result.closedReason)
        assertTrue(result.offers.isEmpty())
    }

    @Test
    fun `a table somebody is booking right now is not offered to the next guest`() {
        val holds = HoldStore(redis)
        val token = holds.hold(restaurant.id, listOf(restaurant.unit("T1")), restaurant.seatingAt)!!

        val halfAnHourLater = restaurant.seatingAt.plus(Duration.ofMinutes(30))
        assertTrue(labelsAt(restaurant.seatingAt).none { it == "T1" })
        assertTrue(labelsAt(halfAnHourLater).none { it == "T1" }, "they would still be sitting there")
        val onTheFloor = availability.dayGrid(restaurant.id, restaurant.date).units.single { it.unitId == restaurant.unit("T1") }
        assertEquals("HOLD", onTheFloor.busy.single().kind)

        holds.release(restaurant.id, listOf(restaurant.unit("T1")), restaurant.seatingAt, token)

        assertTrue(labelsAt(restaurant.seatingAt).any { it == "T1" })
    }

    @Test
    fun `only a table and a time that could be booked can be held`() {
        val t1 = listOf(restaurant.unit("T1"))
        availability.requireHoldable(restaurant.id, t1, restaurant.seatingAt)

        assertFailsWith<DomainError.Invalid> {
            availability.requireHoldable(restaurant.id, listOf(UUID.randomUUID()), restaurant.seatingAt)
        }
        assertFailsWith<DomainError.OutsideServiceHours> {
            availability.requireHoldable(restaurant.id, t1, restaurant.seatingAt.plus(Duration.ofDays(300)))
        }

        booking.book(
            BookingRequest(
                restaurantId = restaurant.id,
                date = restaurant.date,
                seatingAt = restaurant.seatingAt,
                partySize = 2,
                requestedUnitIds = t1,
                contactPhone = "060123456",
                contactName = "Marko",
            ),
        )
        assertFailsWith<DomainError.SlotTaken> { availability.requireHoldable(restaurant.id, t1, restaurant.seatingAt) }
    }

    @Test
    fun `the floor sees why a table is not free`() {
        val lifecycle =
            ReservationLifecycleService(
                ReservationRepository(jdbc),
                replica,
                GuestRepository(jdbc),
                ReservationEventPublisher(ReservationEvents(OutboxRepository(jdbc), clock), GuestRepository(jdbc)),
                Doors(replica, ReservationRepository(jdbc), SeatingStopRepository(jdbc), transactions, clock),
                transactions,
                clock,
            )
        lifecycle.blockTables(
            restaurant.id,
            listOf(restaurant.unit("T5")),
            restaurant.seatingAt,
            restaurant.seatingAt.plus(Duration.ofHours(1)),
            "Klima",
            null,
        )
        val closedTable = replica.allUnits(restaurant.id).single { it.tableLabel == "T1" }.tableId
        jdbc
            .sql("INSERT INTO rep_table_exception (business_day_id, table_id, kind) VALUES (:day, :table, 'CLOSED')")
            .param("day", restaurant.businessDayId)
            .param("table", closedTable)
            .update()

        val busy = availability.dayGrid(restaurant.id, restaurant.date).units.associate { it.tableLabel to it.busy }

        assertEquals("BLOCK" to "Klima", busy.getValue("T5").single().let { it.kind to it.reason })
        assertEquals("CLOSED", busy.getValue("T1").single().kind)
        assertTrue(labelsAt(restaurant.seatingAt).none { it == "T1" || it == "T5" })
    }

    private fun labelsAt(at: java.time.Instant) =
        availability.search(restaurant.id, restaurant.date, 2, at, windowMinutes = 0, preferredAreaId = null).offers.map { it.offer.label }
}
