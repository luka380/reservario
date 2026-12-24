package com.reservario.reservation

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.testing.Containers
import com.reservario.reservation.application.BookingRequest
import com.reservario.reservation.application.BookingService
import com.reservario.reservation.application.Doors
import com.reservario.reservation.application.ReservationChange
import com.reservario.reservation.application.ReservationLifecycleService
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.infrastructure.GuestRepository
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReservationEventPublisher
import com.reservario.reservation.infrastructure.ReservationEvents
import com.reservario.reservation.infrastructure.ReservationRepository
import com.reservario.reservation.infrastructure.SeatingStopRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@Tag("integration")
class ReservationLifecycleIT {
    private val dataSource = Containers.migrated("reservation_lifecycle_it", "classpath:db/shared", "classpath:db/migration")
    private val jdbc = JdbcClient.create(dataSource)
    private val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    private val clock = SettableClock()

    private val replica = ReplicaRepository(jdbc)
    private val reservations = ReservationRepository(jdbc)
    private val guests = GuestRepository(jdbc)
    private val events = ReservationEventPublisher(ReservationEvents(OutboxRepository(jdbc), clock), GuestRepository(jdbc))
    private val booking = BookingService(replica, reservations, guests, events, transactions, clock)
    private val doors = Doors(replica, reservations, SeatingStopRepository(jdbc), transactions, clock)
    private val lifecycle = ReservationLifecycleService(reservations, replica, guests, events, doors, transactions, clock)

    private lateinit var restaurant: TestRestaurant

    @BeforeEach
    fun seed() {
        TestRestaurant.truncate(jdbc)
        restaurant = TestRestaurant(jdbc).also { it.seed() }
        clock.now = restaurant.seatingAt.minus(Duration.ofHours(3))
    }

    private fun book(
        party: Int = 2,
        name: String = "Marko Petrović",
        units: List<UUID> = emptyList(),
        account: UUID? = null,
        source: String = "WEB",
    ) = booking.book(
        BookingRequest(
            restaurantId = restaurant.id,
            date = restaurant.date,
            seatingAt = restaurant.seatingAt,
            partySize = party,
            requestedUnitIds = units,
            contactName = name,
            contactPhone = "+381600000${name.length}",
            guestUserId = account,
            source = source,
        ),
    )

    // ---- lifecycle ---------------------------------------------------------

    @Test
    fun `a party is seated and then completed`() {
        val reservation = book()

        val seated = lifecycle.seat(reservation.id)
        val completed = lifecycle.complete(reservation.id)

        assertEquals(ReservationStatus.SEATED, seated.status)
        assertEquals(ReservationStatus.COMPLETED, completed.status)
    }

    @Test
    fun `completing a visit counts it against the guest`() {
        val reservation = book()
        lifecycle.seat(reservation.id)

        lifecycle.complete(reservation.id)

        assertEquals(1, guests.find(reservation.guestId!!)!!.visitsCount)
    }

    /** notification-service has only the event to go on, so this is what puts a message in the app. */
    @Test
    fun `the event says whose account a booking belongs to`() {
        val account = UUID.randomUUID()
        val reservation = book(account = account)

        val payload =
            jdbc
                .sql("SELECT payload FROM outbox_event WHERE aggregate_id = :id AND event_type = 'reservation.confirmed'")
                .param("id", reservation.id)
                .query(ByteArray::class.java)
                .single()
        val event = EventEnvelope.parseFrom(payload).payload.unpack(ReservationChanged::class.java)

        assertEquals(account.toString(), event.reservation.guest.userId.value)
        assertEquals("", event.reservation.guest.note, "the log is not the place for what the staff wrote")
    }

    @Test
    fun `the guests behind a list of bookings come back together`() {
        val first = book(name = "Ana")
        val second = book(name = "Milica")

        val found = guests.findAll(listOfNotNull(first.guestId, second.guestId))

        assertEquals(setOf("Ana", "Milica"), found.values.map { it.fullName }.toSet())
        assertTrue(guests.findAll(emptyList()).isEmpty())
    }

    @Test
    fun `a cancelled reservation cannot be seated`() {
        val reservation = book()
        lifecycle.cancel(reservation.id, "gost otkazao", null)

        val failure = assertFailsWith<DomainError.Conflict> { lifecycle.seat(reservation.id) }

        assertTrue(failure.message.contains("otkazana"))
    }

    @Test
    fun `cancelling twice is harmless`() {
        val reservation = book()

        lifecycle.cancel(reservation.id, "gost otkazao", null)
        val second = lifecycle.cancel(reservation.id, "opet", null)

        assertEquals(ReservationStatus.CANCELLED, second.status)
    }

    @Test
    fun `cancelling frees the table straight away`() {
        val first = book(name = "Prvi")
        lifecycle.cancel(first.id, "otkazano", null)

        val second = book(name = "Drugi")

        assertEquals(restaurant.seatingAt, second.seatingAt)
        assertEquals(1, activeOccupancies())
    }

    @Test
    fun `a no-show frees the table and is remembered against the guest`() {
        val reservation = book()

        clock.now = restaurant.seatingAt.plus(Duration.ofMinutes(15))
        lifecycle.markNoShow(reservation.id)

        assertEquals(0, activeOccupancies())
        assertEquals(1, guests.find(reservation.guestId!!)!!.noShowCount)
    }

    /** A party that leaves early leaves a free table, not one held until their booking runs out. */
    @Test
    fun `completing a visit frees the table straight away`() {
        val first = book(name = "Prvi")
        lifecycle.seat(first.id)

        lifecycle.complete(first.id)
        val second = book(name = "Drugi")

        assertEquals(restaurant.seatingAt, second.seatingAt)
        assertEquals(1, activeOccupancies())
    }

    @Test
    fun `a completed reservation is final`() {
        val reservation = book()
        lifecycle.seat(reservation.id)
        lifecycle.complete(reservation.id)

        assertFailsWith<DomainError.Conflict> { lifecycle.cancel(reservation.id, "prekasno", null) }
    }

    // ---- merge, divide, move ----------------------------------------------

    @Test
    fun `merging gives one reservation two tables`() {
        val reservation = book(party = 9, units = listOf(restaurant.unit("T5")), source = "PHONE")

        val merged = lifecycle.assignTables(reservation.id, listOf(restaurant.unit("T5"), restaurant.unit("T6")))

        assertEquals(2, merged.tables.size)
        assertEquals(setOf("T5", "T6"), merged.tables.map { it.label() }.toSet())
        assertEquals(2, activeOccupancies())
    }

    @Test
    fun `two parties can hold the two halves of one divided table`() {
        val first = book(party = 4, name = "Prvi par", units = listOf(restaurant.unit("T20/A")))
        val second = book(party = 4, name = "Drugi par", units = listOf(restaurant.unit("T20/B")))

        assertEquals("T20/A", first.tables.single().label())
        assertEquals("T20/B", second.tables.single().label())
        assertEquals(2, activeOccupancies(), "dividing needs no mechanism of its own")
    }

    @Test
    fun `moving onto a table somebody else holds fails and changes nothing`() {
        val holder = book(name = "Zauzeo", units = listOf(restaurant.unit("T5")))
        val mover = book(name = "Premesta", units = listOf(restaurant.unit("T1")))

        assertFailsWith<DomainError.SlotTaken> {
            lifecycle.assignTables(mover.id, listOf(restaurant.unit("T5")))
        }

        // The failed move rolled back with its own release, so both parties still have a table.
        val unchanged = lifecycle.get(mover.id)
        assertEquals("T1", unchanged.tables.single().label())
        assertEquals(2, activeOccupancies())
        assertEquals(
            "T5",
            lifecycle
                .get(holder.id)
                .tables
                .single()
                .label(),
        )
    }

    @Test
    fun `a party can be moved to a free table`() {
        val reservation = book(units = listOf(restaurant.unit("T1")))

        val moved = lifecycle.assignTables(reservation.id, listOf(restaurant.unit("T5")))

        assertEquals("T5", moved.tables.single().label())
        assertEquals(1, activeOccupancies())
    }

    @Test
    fun `a reservation must always hold at least one table`() {
        val reservation = book()

        assertFailsWith<DomainError.Invalid> { lifecycle.assignTables(reservation.id, emptyList()) }
    }

    // ---- blocks and moves in time -----------------------------------------

    @Test
    fun `a blocked table cannot be booked`() {
        lifecycle.blockTables(
            restaurantId = restaurant.id,
            unitIds = listOf(restaurant.unit("T1")),
            from = restaurant.seatingAt.minus(Duration.ofHours(1)),
            to = restaurant.seatingAt.plus(Duration.ofHours(3)),
            reason = "Slomljena noga",
            by = null,
        )

        val reservation = book(party = 2)

        assertTrue(reservation.tables.none { it.label() == "T1" }, "a blocked table must not be offered")
    }

    @Test
    fun `releasing a block puts the table back into service`() {
        lifecycle.blockTables(
            restaurantId = restaurant.id,
            unitIds = listOf(restaurant.unit("T1")),
            from = restaurant.seatingAt.minus(Duration.ofHours(1)),
            to = restaurant.seatingAt.plus(Duration.ofHours(3)),
            reason = "Slomljena noga",
            by = null,
        )
        val blockId =
            jdbc
                .sql("SELECT id FROM table_occupancy WHERE kind = 'BLOCK' AND state = 'ACTIVE'")
                .query(UUID::class.java)
                .single()

        lifecycle.releaseBlock(restaurant.id, blockId)

        val reservation = book(party = 2, units = listOf(restaurant.unit("T1")))
        assertEquals("T1", reservation.tables.single().label())
    }

    @Test
    fun `moving a booking later re-claims its tables for the new time`() {
        val reservation = book(units = listOf(restaurant.unit("T1")))

        val moved =
            lifecycle.modify(
                id = reservation.id,
                change = ReservationChange(seatingAt = restaurant.seatingAt.plus(Duration.ofHours(2))),
                byStaff = true,
                expectedVersion = reservation.version,
            )

        assertEquals(restaurant.seatingAt.plus(Duration.ofHours(2)), moved.seatingAt)
        assertEquals(1, activeOccupancies())
    }

    @Test
    fun `a larger party gets a longer turn time when the booking is changed`() {
        val reservation = book(party = 2, units = listOf(restaurant.unit("T5")))

        val grown =
            lifecycle.modify(
                id = reservation.id,
                change = ReservationChange(partySize = 4),
                byStaff = true,
                expectedVersion = reservation.version,
            )

        assertEquals(105, grown.turnMinutes, "the 3-4 band is 105 minutes")
    }

    private fun activeOccupancies() =
        jdbc
            .sql("SELECT count(*) FROM table_occupancy WHERE state = 'ACTIVE'")
            .query(Int::class.java)
            .single()

    @Test
    fun `a guest who can be reached is told that their table is ready`() {
        val reservation = book(account = UUID.randomUUID())

        val told = lifecycle.tableReady(reservation.id)

        assertNotNull(told.tableReadyAt)
        assertEquals(reservation.version + 1, told.version)
        assertFailsWith<DomainError.Conflict>("nobody to tell") { lifecycle.tableReady(book().id) }
        lifecycle.seat(reservation.id)
        assertFailsWith<DomainError.Conflict>("already sitting") { lifecycle.tableReady(reservation.id) }
    }
}
