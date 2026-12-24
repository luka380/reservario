package com.reservario.reservation

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.Restaurant
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.events.EventReader
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.security.JwtVerifier
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.platform.testing.Containers
import com.reservario.platform.testing.TestTokens
import com.reservario.reservation.api.CallerResolver
import com.reservario.reservation.api.ReservationGrpcService
import com.reservario.reservation.application.AvailabilityService
import com.reservario.reservation.application.BookingLookup
import com.reservario.reservation.application.BookingRequest
import com.reservario.reservation.application.BookingService
import com.reservario.reservation.application.Doors
import com.reservario.reservation.application.GuestBook
import com.reservario.reservation.application.Overstays
import com.reservario.reservation.application.ReservationLifecycleService
import com.reservario.reservation.application.WalkIns
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.infrastructure.AvailabilityProjector
import com.reservario.reservation.infrastructure.GuestRepository
import com.reservario.reservation.infrastructure.HoldStore
import com.reservario.reservation.infrastructure.LookupAttemptRepository
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReplicaWriter
import com.reservario.reservation.infrastructure.ReservationEventPublisher
import com.reservario.reservation.infrastructure.ReservationEvents
import com.reservario.reservation.infrastructure.ReservationProtos
import com.reservario.reservation.infrastructure.ReservationRepository
import com.reservario.reservation.infrastructure.RestaurantEventConsumer
import com.reservario.reservation.infrastructure.SeatingStopRepository
import com.zaxxer.hikari.HikariDataSource
import io.grpc.Context
import kotlinx.coroutines.runBlocking
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory
import org.springframework.data.redis.connection.RedisStandaloneConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.GenericContainer
import org.testcontainers.mongodb.MongoDBContainer
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import com.google.protobuf.Any as ProtoAny

/**
 * reservation-service wired by hand against real stores, without Spring.
 *
 * Each test class gets a database of its own, so they can run side by side.
 */
class ReservationWorld(
    database: String,
    val clock: Clock = Clock.systemUTC(),
    mongoContainer: MongoDBContainer = Containers.mongo,
    redisContainer: GenericContainer<*> = Containers.redis,
    /** With as many connections as the running service has, for a test about running out of them. */
    pooled: Boolean = false,
) {
    private val dataSource =
        Containers.migrated(database, "classpath:db/shared", "classpath:db/migration").let { if (pooled) pool(it) else it }
    val jdbc: JdbcClient = JdbcClient.create(dataSource)
    val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    val mongo =
        MongoTemplate(
            SimpleMongoClientDatabaseFactory("${mongoContainer.replicaSetUrl}?uuidRepresentation=standard$PATIENCE"),
        )
    val redis =
        StringRedisTemplate(
            LettuceConnectionFactory(RedisStandaloneConfiguration(redisContainer.host, redisContainer.firstMappedPort), QUICK)
                .also { it.afterPropertiesSet() },
        ).also { it.afterPropertiesSet() }

    val replica = ReplicaRepository(jdbc)
    val reservations = ReservationRepository(jdbc)
    val guests = GuestRepository(jdbc)
    val events = ReservationEventPublisher(ReservationEvents(OutboxRepository(jdbc), clock), guests)
    val holds = HoldStore(redis)
    val projector = AvailabilityProjector(jdbc, replica, mongo, redis, jacksonObjectMapper(), reservations)
    val availability = AvailabilityService(projector, holds, replica, clock)
    val booking = BookingService(replica, reservations, guests, events, transactions, clock)
    val doors = Doors(replica, reservations, SeatingStopRepository(jdbc), transactions, clock)
    val lifecycle = ReservationLifecycleService(reservations, replica, guests, events, doors, transactions, clock)
    val walkIns = WalkIns(replica, reservations, events, doors, transactions, clock)
    val overstays = Overstays(reservations, clock)

    /** Over the wire, with real tokens. The roles are identity-service's. */
    val service by lazy {
        val catalog =
            PermissionCatalog { role ->
                when (role) {
                    "MANAGER" -> setOf("*")
                    "HOST" ->
                        setOf("read", "create", "modify", "cancel", "seat", "assign").map { "reservation:$it" }.toSet() + "table:manage"
                    "CUSTOMER" -> setOf("restaurant:read", "schedule:read", "menu:read")
                    else -> emptySet()
                }
            }
        ReservationGrpcService(
            booking,
            lifecycle,
            walkIns,
            availability,
            reservations,
            guests,
            GuestBook(guests, events, transactions),
            BookingLookup(reservations, LookupAttemptRepository(jdbc), clock),
            replica,
            doors,
            PermissionEvaluator(catalog),
            CallerResolver(JwtVerifier(TestTokens.jwkSource)),
            holds,
        )
    }

    fun <T> asking(
        token: String?,
        call: suspend (ReservationGrpcService) -> T,
    ): T = Context.current().withValue(CallContext.TOKEN, token).call { runBlocking { call(service) } }

    fun restaurant(): TestRestaurant = TestRestaurant(jdbc).also { it.seed() }

    private val news by lazy {
        RestaurantEventConsumer(ReplicaWriter(jdbc), EventReader(IdempotentConsumer(jdbc), transactions), availability, lifecycle)
    }

    /** Hears from restaurant-service that [restaurant] now has this [status]. */
    fun restaurantBecomes(
        restaurant: TestRestaurant,
        status: String,
    ) {
        val changed =
            Restaurant
                .newBuilder()
                .setId(ReservationProtos.uuid(restaurant.id))
                .setName("Kafana Tri Šešira")
                .setTimezone(restaurant.timezone)
                .setPhone("+381 11 324 7501")
                .setStatus(status)
        news.handle(
            EventEnvelope
                .newBuilder()
                .setEventId(ReservationProtos.uuid(Uuid7.generate()))
                .setEventType("restaurant.changed")
                .setRestaurantId(changed.id)
                .setPayload(ProtoAny.pack(RestaurantChanged.newBuilder().setRestaurant(changed).build()))
                .build(),
        )
    }

    fun clean() {
        TestRestaurant.truncate(jdbc)
        jdbc.sql("TRUNCATE processed_event, booking_lookup_attempt, seating_stop").update()
    }

    fun book(
        restaurant: TestRestaurant,
        party: Int = 2,
        units: List<UUID> = emptyList(),
        at: Instant = restaurant.seatingAt,
        source: String = "WEB",
        name: String = "Ana Jović",
        phone: String? = "+381 60 123 4567",
        email: String? = "ana@example.com",
        account: UUID? = null,
    ): Reservation =
        booking.book(
            BookingRequest(
                restaurantId = restaurant.id,
                date = restaurant.date,
                seatingAt = at,
                partySize = party,
                requestedUnitIds = units,
                contactName = name,
                contactPhone = phone,
                contactEmail = email,
                source = source,
                guestUserId = account,
            ),
        )

    fun search(
        restaurant: TestRestaurant,
        party: Int = 2,
        at: Instant? = null,
    ) = availability.search(restaurant.id, restaurant.date, party, at, windowMinutes = 0, preferredAreaId = null)

    fun activeOccupancies(): Int =
        jdbc
            .sql("SELECT count(*) FROM table_occupancy WHERE state = 'ACTIVE'")
            .query(Int::class.java)
            .single()

    fun eventTypes(): List<String> =
        jdbc
            .sql("SELECT event_type FROM outbox_event ORDER BY created_at, id")
            .query(String::class.java)
            .list()
            .filterNotNull()

    private companion object {
        /** As in application.yml. */
        const val PATIENCE =
            "&serverSelectionTimeoutMS=1000&connectTimeoutMS=1000&socketTimeoutMS=1500&waitQueueTimeoutMS=1000" +
                "&retryReads=false&retryWrites=false"
        val QUICK: LettuceClientConfiguration =
            LettuceClientConfiguration.builder().commandTimeout(Duration.ofSeconds(1)).build()

        fun pool(source: DataSource) =
            HikariDataSource().apply {
                dataSource = source
                maximumPoolSize = 10
                connectionTimeout = 5_000
            }
    }
}
