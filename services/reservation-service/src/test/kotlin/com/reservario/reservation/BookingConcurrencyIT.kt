package com.reservario.reservation

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.testing.Containers
import com.reservario.reservation.application.BookingRequest
import com.reservario.reservation.application.BookingService
import com.reservario.reservation.infrastructure.GuestRepository
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReservationEventPublisher
import com.reservario.reservation.infrastructure.ReservationEvents
import com.reservario.reservation.infrastructure.ReservationRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The claim the whole design rests on, tested under real contention.
 *
 * Fifty threads try to book the same table at the same time against one PostgreSQL. Exactly
 * one may win. There is no application lock anywhere in this path — the exclusion constraint
 * is the only thing standing between these threads and a double booking.
 */
@Tag("integration")
class BookingConcurrencyIT {
    private val dataSource = Containers.migrated("booking_concurrency_it", "classpath:db/shared", "classpath:db/migration")
    private val jdbc = JdbcClient.create(dataSource)
    private val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))

    private val clock = Clock.systemUTC()
    private val replica = ReplicaRepository(jdbc)
    private val reservations = ReservationRepository(jdbc)
    private val guests = GuestRepository(jdbc)
    private val booking =
        BookingService(
            replica = replica,
            reservations = reservations,
            guests = guests,
            events = ReservationEventPublisher(ReservationEvents(OutboxRepository(jdbc), clock), GuestRepository(jdbc)),
            transactions = transactions,
            clock = clock,
        )

    private val restaurantId = UUID.randomUUID()
    private val areaId = UUID.randomUUID()
    private lateinit var unitId: UUID
    private lateinit var date: LocalDate
    private lateinit var seatingAt: Instant

    @BeforeEach
    fun seed() {
        jdbc
            .sql(
                """
                TRUNCATE table_occupancy, reservation_table_unit, reservation, guest, outbox_event,
                         rep_business_day_window_area, rep_business_day_window, rep_business_day,
                         rep_table_unit, rep_dining_table, rep_dining_area, rep_restaurant,
                         rep_turn_time_rule, rep_table_combination_member, rep_table_combination CASCADE
                """.trimIndent(),
            ).update()

        date = LocalDate.now(ZoneId.of("Europe/Belgrade")).plusDays(1)
        // 19:00 Belgrade on the target date.
        seatingAt = date.atTime(19, 0).atZone(ZoneId.of("Europe/Belgrade")).toInstant()

        jdbc
            .sql(
                """
                INSERT INTO rep_restaurant (id, name, timezone, booking_horizon_days, min_party_size, max_party_size)
                VALUES (:id, 'Kafana Tri Šešira', 'Europe/Belgrade', 60, 1, 20)
                """.trimIndent(),
            ).param("id", restaurantId)
            .update()
        jdbc
            .sql("INSERT INTO rep_dining_area (id, restaurant_id, name) VALUES (:id, :restaurant, 'Sala')")
            .param("id", areaId)
            .param("restaurant", restaurantId)
            .update()

        val tableId = UUID.randomUUID()
        unitId = UUID.randomUUID()
        jdbc
            .sql(
                """
                INSERT INTO rep_dining_table (id, restaurant_id, area_id, label, seats_min, seats_max)
                VALUES (:id, :restaurant, :area, 'T12', 1, 4)
                """.trimIndent(),
            ).param("id", tableId)
            .param("restaurant", restaurantId)
            .param("area", areaId)
            .update()
        jdbc
            .sql(
                """
                INSERT INTO rep_table_unit (id, table_id, restaurant_id, label, seats)
                VALUES (:id, :table, :restaurant, 'whole', 4)
                """.trimIndent(),
            ).param("id", unitId)
            .param("table", tableId)
            .param("restaurant", restaurantId)
            .update()

        val dayId = UUID.randomUUID()
        jdbc
            .sql(
                """
                INSERT INTO rep_business_day (id, restaurant_id, business_date, status)
                VALUES (:id, :restaurant, :date, 'OPEN')
                """.trimIndent(),
            ).param("id", dayId)
            .param("restaurant", restaurantId)
            .param("date", java.sql.Date.valueOf(date))
            .update()
        jdbc
            .sql(
                """
                INSERT INTO rep_business_day_window (id, business_day_id, name, opens_at, closes_at,
                                                     last_seating_at, slot_mode, slot_interval_minutes)
                VALUES (:id, :day, 'Večera', :opens, :closes, :lastSeating, 'FIXED', 30)
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("day", dayId)
            .param("opens", java.sql.Timestamp.from(seatingAt.minus(Duration.ofHours(1))))
            .param("closes", java.sql.Timestamp.from(seatingAt.plus(Duration.ofHours(4))))
            .param("lastSeating", java.sql.Timestamp.from(seatingAt.plus(Duration.ofHours(3))))
            .update()
        jdbc
            .sql(
                """
                INSERT INTO rep_turn_time_rule (restaurant_id, party_range, minutes)
                VALUES (:restaurant, int4range(1, 5, '[)'), 90)
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .update()
    }

    private fun request(index: Int) =
        BookingRequest(
            restaurantId = restaurantId,
            date = date,
            seatingAt = seatingAt,
            partySize = 2,
            contactName = "Gost $index",
            contactPhone = "+38160000$index",
            source = "WEB",
        )

    @Test
    fun `fifty simultaneous bookings for one table produce exactly one reservation`() {
        val attempts = 50
        val start = CountDownLatch(1)
        val finished = CountDownLatch(attempts)
        val winners = ConcurrentLinkedQueue<String>()
        val slotTaken = ConcurrentLinkedQueue<DomainError.SlotTaken>()
        val unexpected = ConcurrentLinkedQueue<Throwable>()

        (1..attempts).forEach { index ->
            Thread {
                try {
                    start.await()
                    val reservation = booking.book(request(index))
                    winners += reservation.code
                } catch (taken: DomainError.SlotTaken) {
                    slotTaken += taken
                } catch (e: Throwable) {
                    unexpected += e
                } finally {
                    finished.countDown()
                }
            }.start()
        }
        start.countDown()
        assertTrue(finished.await(120, TimeUnit.SECONDS), "threads did not finish")

        assertTrue(unexpected.isEmpty(), "unexpected failures: ${unexpected.map { it.toString() }.take(3)}")
        assertEquals(1, winners.size, "exactly one booking may win")
        assertEquals(attempts - 1, slotTaken.size, "everyone else must be told the table was taken")

        assertEquals(1, activeOccupancies(), "the table may be held once and only once")
        assertEquals(1, reservationCount(), "a losing attempt must not leave a reservation behind")
    }

    @Test
    fun `the losers are told the table was taken and offered other times`() {
        booking.book(request(1))

        val failure =
            runCatching { booking.book(request(2)) }
                .exceptionOrNull()

        assertTrue(failure is DomainError.SlotTaken, "expected SLOT_TAKEN, got $failure")
        val alternatives = (failure as DomainError.SlotTaken).metadata.getValue("alternatives")
        assertTrue(alternatives.isNotBlank(), "a guest who lost a race deserves somewhere else to sit")
    }

    @Test
    fun `a booking that only touches the previous one is allowed`() {
        booking.book(request(1))

        // 20:30 starts exactly when the 19:00 booking's 90 minutes end.
        val second =
            booking.book(request(2).copy(seatingAt = seatingAt.plus(Duration.ofMinutes(90))))

        assertEquals(2, reservationCount())
        assertEquals(2, activeOccupancies())
        assertTrue(second.code.startsWith("RSV-"))
    }

    @Test
    fun `cancelling frees the table for the next guest immediately`() {
        val first = booking.book(request(1))
        transactions.execute {
            reservations.releaseFor(first.id, Instant.now())
        }

        val second = booking.book(request(2))

        assertEquals(1, activeOccupancies())
        assertTrue(second.id != first.id)
    }

    @Test
    fun `a failed booking leaves nothing behind at all`() {
        booking.book(request(1))
        val outboxBefore = outboxCount()

        runCatching { booking.book(request(2)) }

        // The reservation row, its table links and its event all roll back together.
        assertEquals(1, reservationCount())
        assertEquals(0, reservationTableCount() - 1)
        assertEquals(outboxBefore, outboxCount())
    }

    private fun activeOccupancies() =
        jdbc
            .sql("SELECT count(*) FROM table_occupancy WHERE table_unit_id = :id AND state = 'ACTIVE'")
            .param("id", unitId)
            .query(Int::class.java)
            .single()

    private fun reservationCount() = jdbc.sql("SELECT count(*) FROM reservation").query(Int::class.java).single()

    private fun reservationTableCount() = jdbc.sql("SELECT count(*) FROM reservation_table_unit").query(Int::class.java).single()

    private fun outboxCount() = jdbc.sql("SELECT count(*) FROM outbox_event").query(Int::class.java).single()
}
