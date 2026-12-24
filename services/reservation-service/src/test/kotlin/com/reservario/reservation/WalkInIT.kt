package com.reservario.reservation

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.ordering.v1.SessionChanged
import com.reservario.contracts.ordering.v1.TableSession
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.events.EventReader
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.reservation.application.BookingRequest
import com.reservario.reservation.application.WalkInParty
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.infrastructure.ReservationProtos
import com.reservario.reservation.infrastructure.SessionEventConsumer
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.google.protobuf.Any as ProtoAny

/** People who came without a booking hold their table too, from the moment they sit down. */
@Tag("integration")
class WalkInIT {
    private val clock = SettableClock()
    private val world = ReservationWorld("walk_in_it", clock)
    private val consumer =
        SessionEventConsumer(world.lifecycle, world.availability, EventReader(IdempotentConsumer(world.jdbc), world.transactions))
    private lateinit var restaurant: TestRestaurant

    @BeforeEach
    fun seed() {
        world.clean()
        restaurant = world.restaurant()
        clock.now = restaurant.seatingAt
    }

    private fun seat(
        vararg tables: String,
        guests: Int = 2,
    ): Reservation = world.walkIns.seat(WalkInParty(restaurant.id, tables.map(restaurant::unit), guests))

    private fun closed(reservationId: UUID): EventEnvelope =
        EventEnvelope
            .newBuilder()
            .setEventId(ReservationProtos.uuid(UUID.randomUUID()))
            .setEventType("session.closed")
            .setPayload(
                ProtoAny.pack(
                    SessionChanged
                        .newBuilder()
                        .setSession(TableSession.newBuilder().setReservationId(ReservationProtos.uuid(reservationId)))
                        .build(),
                ),
            ).build()

    private fun offered(at: Instant): List<String> {
        world.availability.forgetDay(restaurant.id, restaurant.date)
        return world.search(restaurant, at = at).offers.map { it.offer.label }
    }

    private fun later(minutes: Long): Instant = restaurant.seatingAt.plus(Duration.ofMinutes(minutes))

    @Test
    fun `a walk-in's table is not offered online until they are due to leave`() {
        assertTrue("T1" in offered(later(30)))

        val party = seat("T1")

        assertEquals(ReservationStatus.SEATED, party.status)
        assertEquals(listOf("reservation.seated"), world.eventTypes())
        assertFalse("T1" in offered(later(30)))
        assertTrue("T1" in offered(later(90)), "two people stay for an hour and a half")
        assertFailsWith<DomainError.SlotTaken> { world.book(restaurant, units = listOf(restaurant.unit("T1")), at = later(30)) }
    }

    /** The host used to be told yes, and the clash was a line in a log. */
    @Test
    fun `nobody is seated at a table that is taken, however many ask at once`() {
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        val results =
            try {
                val running =
                    (1..8).map {
                        pool.submit<Result<Reservation>> {
                            start.await()
                            runCatching { seat("T5") }
                        }
                    }
                start.countDown()
                running.map { it.get(30, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }

        assertEquals(1, results.count { it.isSuccess })
        assertTrue(results.mapNotNull { it.exceptionOrNull() }.all { it is DomainError.SlotTaken }, "$results")
        assertEquals(1, world.activeOccupancies())
        assertEquals(1, world.eventTypes().size, "nobody else gets a bill")
    }

    @Test
    fun `the table is free again when they pay and go`() {
        val party = seat("T1")
        clock.now = later(20)
        val event = closed(party.id)

        consumer.handle(event)
        consumer.handle(event)
        consumer.handle(closed(party.id))

        assertEquals(ReservationStatus.COMPLETED, world.lifecycle.get(party.id).status)
        assertEquals(1, world.eventTypes().count { it == "reservation.completed" })
        assertTrue("T1" in offered(later(30)))
        assertEquals(0, world.activeOccupancies())
    }

    @Test
    fun `moving frees one table and takes the others`() {
        val party = seat("T1")
        clock.now = later(10)

        world.lifecycle.assignTables(party.id, listOf(restaurant.unit("T5"), restaurant.unit("T6")))

        assertEquals(2, world.activeOccupancies())
        assertTrue("T1" in offered(later(30)))
        assertFalse("T5" in offered(later(30)))
    }

    @Test
    fun `a walk-in gives way to the booking that follows, and is refused when it is about to come`() {
        val next = world.book(restaurant, units = listOf(restaurant.unit("T1")), at = later(60))

        assertEquals(next.seatingAt, seat("T1").endsAt)

        world.book(restaurant, units = listOf(restaurant.unit("T5")), at = later(30))
        clock.now = later(20)
        assertFailsWith<DomainError.SlotTaken> { seat("T5") }
    }

    @Test
    fun `people come in when the kitchen is shut too, but not to somebody else's tables`() {
        clock.now = later(60 * 12)
        assertEquals(ReservationStatus.SEATED, seat("T1").status)

        val theirs = world.restaurant().unit("T1")
        assertFailsWith<DomainError.Invalid> { world.walkIns.seat(WalkInParty(restaurant.id, listOf(theirs), 2)) }
        assertFailsWith<DomainError.Invalid> { world.walkIns.seat(WalkInParty(restaurant.id, emptyList(), 2)) }
        assertFailsWith<DomainError.Invalid> { seat("T5", guests = 0) }
    }

    // ---- coming early, staying late --------------------------------------------

    /** Seated at six for a table at nine, they were eating at one that was still on sale. */
    @Test
    fun `a booked party that comes early has the table from then on`() {
        val booking = world.book(restaurant, units = listOf(restaurant.unit("T1")), at = later(120))
        clock.now = later(-10)
        assertTrue("T1" in offered(later(0)))

        world.lifecycle.seat(booking.id)

        assertFalse("T1" in offered(later(0)))
        assertFailsWith<DomainError.SlotTaken> { seat("T1") }
        assertEquals(booking.seatingAt, world.lifecycle.get(booking.id).seatingAt, "what they booked is still what they booked")
        // And everybody is told the same: the table is on sale again once such a visit is over.
        val seated = world.lifecycle.get(booking.id)
        assertEquals(clock.now, seated.seatedAt)
        assertEquals(clock.now.plus(Duration.ofMinutes(booking.turnMinutes.toLong())), seated.heldUntil)
    }

    @Test
    fun `a party that comes early waits while somebody is still at their table`() {
        val booking = world.book(restaurant, units = listOf(restaurant.unit("T1")), at = later(60))
        seat("T1")

        assertFailsWith<DomainError.SlotTaken> { world.lifecycle.seat(booking.id) }

        assertEquals(ReservationStatus.CONFIRMED, world.lifecycle.get(booking.id).status)
    }

    @Test
    fun `tomorrow's party is not seated today by a slip of the finger`() {
        val tomorrow = restaurant.addDay(restaurant.date.plusDays(1))
        val booking =
            world.booking.book(
                BookingRequest(restaurant.id, restaurant.date.plusDays(1), tomorrow, 2, contactName = "Ana", contactPhone = "060123456"),
            )

        assertFailsWith<DomainError.Conflict> { world.lifecycle.seat(booking.id) }
    }

    @Test
    fun `a party that stays longer keeps its table`() {
        seat("T1")
        val booked = world.lifecycle.seat(world.book(restaurant, units = listOf(restaurant.unit("T5"))).id)
        clock.now = later(85)

        val extended = world.overstays.extend()

        assertEquals(2, extended.size, "one walked in, one was booked")
        assertEquals(clock.now.plus(Duration.ofMinutes(30)), lastOccupiedUntil("WALK_IN"))
        assertEquals(booked.endsAt, world.lifecycle.get(booked.id).endsAt, "the booking still says what was agreed")
    }

    @Test
    fun `nobody is kept past the next booking, or for ever`() {
        seat("T1")
        val next = world.book(restaurant, units = listOf(restaurant.unit("T1")), at = later(90))
        clock.now = later(85)
        assertTrue(world.overstays.extend().isEmpty())
        assertEquals(next.seatingAt, lastOccupiedUntil("WALK_IN"))

        clock.now = later(60 * 13)
        assertTrue(world.overstays.extend().isEmpty(), "somebody forgot to close the bill")
    }

    private fun lastOccupiedUntil(
        kind: String,
        reservationId: UUID? = null,
    ): Instant =
        world.jdbc
            .sql(
                """
                SELECT upper(period) AS until_at FROM table_occupancy
                WHERE kind = :kind AND state = 'ACTIVE' AND reservation_id = coalesce(CAST(:id AS uuid), reservation_id)
                """.trimIndent(),
            ).param("kind", kind)
            .param("id", reservationId)
            .query { rs, _ -> rs.getTimestamp("until_at").toInstant() }
            .single()

    @Test
    fun `a party that is eating is moved from now until the next booking`() {
        val next = world.book(restaurant, party = 4, units = listOf(restaurant.unit("T5")), at = later(60))
        val party = seat("T1")
        clock.now = later(10)

        world.lifecycle.assignTables(party.id, listOf(restaurant.unit("T5")))

        assertEquals(next.seatingAt, lastOccupiedUntil("RESERVATION", party.id))
        clock.now = later(45)
        world.lifecycle.assignTables(party.id, listOf(restaurant.unit("T1")))
        assertFailsWith<DomainError.SlotTaken>("fifteen minutes is not a dinner") {
            world.lifecycle.assignTables(party.id, listOf(restaurant.unit("T5")))
        }
    }

    // ---- no-shows ----------------------------------------------------------------

    @Test
    fun `a no-show pressed by mistake is taken back while the table is free`() {
        val booking = world.book(restaurant, units = listOf(restaurant.unit("T1")))
        clock.now = later(20)
        world.lifecycle.markNoShow(booking.id)
        assertEquals(0, world.activeOccupancies())

        val back = world.lifecycle.reinstate(booking.id)

        assertEquals(ReservationStatus.CONFIRMED, back.status)
        assertEquals(0, world.guests.find(back.guestId!!)?.noShowCount)
        assertFalse("T1" in offered(later(30)))

        world.lifecycle.markNoShow(booking.id)
        seat("T1")
        assertFailsWith<DomainError.SlotTaken> { world.lifecycle.reinstate(booking.id) }
    }

    @Test
    fun `nobody has failed to come before they were due`() {
        val booking = world.book(restaurant, at = later(60))

        assertFailsWith<DomainError.Conflict> { world.lifecycle.markNoShow(booking.id) }
    }
}
