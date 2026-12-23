package com.reservario.reservation

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.ordering.v1.SessionChanged
import com.reservario.contracts.ordering.v1.TableSession
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.reservation.infrastructure.ReservationProtos
import com.reservario.reservation.infrastructure.SessionEventConsumer
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.google.protobuf.Any as ProtoAny

/** People who came without a booking hold their table too. */
@Tag("integration")
class WalkInIT {
    private val clock = SettableClock()
    private val world = ReservationWorld("walk_in_it", clock)
    private val consumer = SessionEventConsumer(world.walkIns, world.availability, IdempotentConsumer(world.jdbc), world.transactions)
    private lateinit var restaurant: TestRestaurant
    private val session = UUID.randomUUID()

    @BeforeEach
    fun seed() {
        world.clean()
        restaurant = world.restaurant()
        clock.now = restaurant.seatingAt
    }

    private fun event(
        type: String,
        units: List<UUID>,
        reservationId: UUID? = null,
        at: Instant = clock.now,
    ): EventEnvelope =
        EventEnvelope
            .newBuilder()
            .setEventId(ReservationProtos.uuid(UUID.randomUUID()))
            .setEventType(type)
            .setRestaurantId(ReservationProtos.uuid(restaurant.id))
            .setOccurredAt(ReservationProtos.timestamp(at))
            .setPayload(
                ProtoAny.pack(
                    SessionChanged
                        .newBuilder()
                        .setSession(
                            TableSession
                                .newBuilder()
                                .setId(ReservationProtos.uuid(session))
                                .setGuestCount(2)
                                .addAllTableUnitIds(units.map(ReservationProtos::uuid))
                                .apply { reservationId?.let { setReservationId(ReservationProtos.uuid(it)) } },
                        ).build(),
                ),
            ).build()

    private fun offered(at: Instant) = world.search(restaurant, at = at).offers.map { it.offer.label }

    private fun later(minutes: Long): Instant = restaurant.seatingAt.plus(Duration.ofMinutes(minutes))

    @Test
    fun `a walk-in's table is not offered online until they are due to leave`() {
        assertTrue("T1" in offered(later(30)))

        consumer.handle(event("session.opened", listOf(restaurant.unit("T1"))))

        assertFalse("T1" in offered(later(30)))
        assertTrue("T1" in offered(later(90)), "two people stay for an hour and a half")
        assertFailsWith<DomainError.SlotTaken> { world.book(restaurant, units = listOf(restaurant.unit("T1")), at = later(30)) }
    }

    @Test
    fun `the table is free again when they pay and go`() {
        consumer.handle(event("session.opened", listOf(restaurant.unit("T1"))))
        clock.now = later(20)

        consumer.handle(event("session.closed", listOf(restaurant.unit("T1"))))

        assertTrue("T1" in offered(later(30)))
        assertEquals(0, world.activeOccupancies())
    }

    @Test
    fun `moving frees one table and takes the other`() {
        consumer.handle(event("session.opened", listOf(restaurant.unit("T1"))))
        clock.now = later(10)

        consumer.handle(event("session.moved", listOf(restaurant.unit("T5"), restaurant.unit("T6"))))

        assertEquals(2, world.activeOccupancies())
        assertTrue("T1" in offered(later(30)))
        assertFalse("T5" in offered(later(30)))
    }

    @Test
    fun `the same event delivered twice takes the table once`() {
        val opened = event("session.opened", listOf(restaurant.unit("T1")))
        val closed = event("session.closed", listOf(restaurant.unit("T1")))

        consumer.handle(opened)
        consumer.handle(opened)
        assertEquals(1, world.activeOccupancies())

        consumer.handle(closed)
        consumer.handle(opened)
        assertEquals(0, world.activeOccupancies(), "a late copy must not seat them again")
    }

    @Test
    fun `a walk-in gives way to the booking that follows`() {
        val next = world.book(restaurant, units = listOf(restaurant.unit("T1")), at = later(60))

        consumer.handle(event("session.opened", listOf(restaurant.unit("T1"))))

        assertEquals(2, world.activeOccupancies())
        assertEquals(next.seatingAt, lastOccupiedUntil("WALK_IN"))
    }

    @Test
    fun `sitting down at a table that is already taken changes nothing`() {
        world.book(restaurant, units = listOf(restaurant.unit("T1")))

        consumer.handle(event("session.opened", listOf(restaurant.unit("T1"))))

        assertEquals(1, world.activeOccupancies())
    }

    @Test
    fun `a session for a booking, a strange table or last month is left alone`() {
        val theirs = world.restaurant().unit("T1")

        consumer.handle(event("session.opened", listOf(restaurant.unit("T1")), reservationId = UUID.randomUUID()))
        consumer.handle(event("session.opened", listOf(theirs)))
        consumer.handle(event("session.opened", listOf(restaurant.unit("T1")), at = clock.now.minus(Duration.ofDays(30))))

        assertEquals(0, world.activeOccupancies())
    }

    @Test
    fun `a party that stays longer keeps its table`() {
        consumer.handle(event("session.opened", listOf(restaurant.unit("T1"))))
        val booked = world.lifecycle.seat(world.book(restaurant, units = listOf(restaurant.unit("T5"))).id)
        clock.now = later(85)

        val extended = world.walkIns.extendOverstays()

        assertEquals(2, extended.size, "one walked in, one was booked")
        assertEquals(clock.now.plus(Duration.ofMinutes(30)), lastOccupiedUntil("WALK_IN"))
        assertEquals(booked.endsAt, world.lifecycle.get(booked.id).endsAt, "the booking still says what was agreed")
    }

    @Test
    fun `nobody is kept past the next booking, or for ever`() {
        consumer.handle(event("session.opened", listOf(restaurant.unit("T1"))))
        val next = world.book(restaurant, units = listOf(restaurant.unit("T1")), at = later(90))
        clock.now = later(85)
        assertTrue(world.walkIns.extendOverstays().isEmpty())
        assertEquals(next.seatingAt, lastOccupiedUntil("WALK_IN"))

        clock.now = later(60 * 13)
        assertTrue(world.walkIns.extendOverstays().isEmpty(), "somebody forgot to close the session")
    }

    private fun lastOccupiedUntil(kind: String): Instant =
        world.jdbc
            .sql("SELECT upper(period) AS until_at FROM table_occupancy WHERE kind = :kind AND state = 'ACTIVE'")
            .param("kind", kind)
            .query { rs, _ -> rs.getTimestamp("until_at").toInstant() }
            .single()

    private class SettableClock : Clock() {
        var now: Instant = Instant.now()

        override fun instant(): Instant = now

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
    }
}
