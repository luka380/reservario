package com.reservario.reservation

import com.reservario.platform.core.error.DomainError
import com.reservario.reservation.application.AvailabilityService
import com.reservario.reservation.application.BookingRequest
import com.reservario.reservation.application.BookingService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a booking has to satisfy, whoever asks for it and whether it is new or being changed. */
@Tag("integration")
class BookingRulesIT {
    private val world = ReservationWorld("booking_rules_it")
    private lateinit var restaurant: TestRestaurant

    @BeforeEach
    fun seed() {
        world.clean()
        restaurant = world.restaurant()
    }

    // ---- tables belong to a restaurant --------------------------------------

    @Test
    fun `a table from another restaurant cannot be booked`() {
        val theirs = world.restaurant().unit("T1")

        assertFailsWith<DomainError.Invalid> { world.book(restaurant, units = listOf(theirs), source = "PHONE") }
        assertEquals(0, world.activeOccupancies())
    }

    @Test
    fun `a party cannot be moved to another restaurant's table`() {
        val theirs = world.restaurant().unit("T1")
        val reservation = world.book(restaurant)

        assertFailsWith<DomainError.Invalid> { world.lifecycle.assignTables(reservation.id, listOf(theirs)) }
        assertEquals(1, world.activeOccupancies(), "the party keeps the table it had")
    }

    @Test
    fun `another restaurant's table cannot be blocked`() {
        val theirs = world.restaurant().unit("T1")

        assertFailsWith<DomainError.Invalid> { block(theirs) }
        assertEquals(0, world.activeOccupancies())
    }

    @Test
    fun `a retired table cannot be booked`() {
        world.jdbc
            .sql("UPDATE rep_table_unit SET status = 'RETIRED' WHERE id = :id")
            .param("id", restaurant.unit("T1"))
            .update()

        assertFailsWith<DomainError.Invalid> { world.book(restaurant, units = listOf(restaurant.unit("T1")), source = "STAFF") }
    }

    @Test
    fun `a party too big for the website is booked by telephone at tables put together`() {
        val tooMany = 13
        assertFailsWith<DomainError.PartyTooLarge> { world.book(restaurant, party = tooMany) }

        val reservation = world.book(restaurant, party = tooMany, source = "PHONE")

        assertTrue(reservation.tables.size > 1)
        assertEquals(reservation.tables.size, world.activeOccupancies())
    }

    private fun setTable(
        label: String,
        status: String,
    ) = world.jdbc
        .sql("UPDATE rep_dining_table SET status = :status WHERE id = (SELECT table_id FROM rep_table_unit WHERE id = :unit)")
        .param("status", status)
        .param("unit", restaurant.unit(label))
        .update()

    @Test
    fun `a table out of service is bookable on a day it was brought back for`() {
        setTable("T1", "OUT_OF_SERVICE")
        assertFalse(world.search(restaurant).offers.any { it.offer.label == "T1" })

        world.jdbc
            .sql(
                """
                INSERT INTO rep_table_exception (business_day_id, table_id, kind)
                SELECT :day, table_id, 'ADDED' FROM rep_table_unit WHERE id = :unit
                """.trimIndent(),
            ).param("day", restaurant.businessDayId)
            .param("unit", restaurant.unit("T1"))
            .update()
        world.availability.forgetAll(restaurant.id)

        assertTrue(world.search(restaurant).offers.any { it.offer.label == "T1" })
        val booked = world.book(restaurant, units = listOf(restaurant.unit("T1")))
        assertEquals(listOf("T1"), booked.tables.map { it.tableLabel })
    }

    /** Somebody booked T20 as one table; dividing it afterwards must not sell their seats again. */
    @Test
    fun `a booking on a piece that is gone keeps the whole table`() {
        val half = restaurant.unit("T20/A")
        world.book(restaurant, party = 6, units = listOf(half), source = "PHONE")
        assertTrue(world.search(restaurant, party = 6).offers.any { it.offer.label.startsWith("T20") })

        world.jdbc
            .sql("UPDATE rep_table_unit SET status = 'RETIRED' WHERE id = :id")
            .param("id", half)
            .update()
        world.availability.forgetAll(restaurant.id)

        val labels = world.search(restaurant, party = 6, at = restaurant.seatingAt).offers.map { it.offer.label }
        assertTrue(labels.none { it.startsWith("T20") }, "offered $labels")
        assertFailsWith<DomainError.SlotTaken> {
            world.book(restaurant, party = 6, units = listOf(restaurant.unit("T20/B")), source = "PHONE")
        }
    }

    @Test
    fun `releasing a block needs a block, and one of ours`() {
        val reservation = world.book(restaurant)
        block(restaurant.unit("T5"))
        val occupancies =
            world.jdbc
                .sql("SELECT kind, id FROM table_occupancy WHERE state = 'ACTIVE'")
                .query { rs, _ -> rs.getString("kind") to rs.getObject("id", UUID::class.java) }
                .list()
                .toMap()

        assertFailsWith<DomainError.NotFound> { world.lifecycle.releaseBlock(restaurant.id, UUID.randomUUID()) }
        assertFailsWith<DomainError.NotFound>("a booking is cancelled, not released") {
            world.lifecycle.releaseBlock(restaurant.id, occupancies.getValue("RESERVATION"))
        }
        assertFailsWith<DomainError.NotFound> {
            world.lifecycle.releaseBlock(world.restaurant().id, occupancies.getValue("BLOCK"))
        }
        world.lifecycle.releaseBlock(restaurant.id, occupancies.getValue("BLOCK"))

        assertEquals(
            listOf("T1"),
            world.lifecycle
                .get(reservation.id)
                .tables
                .map { it.label() },
        )
        assertEquals("table.unblocked", world.eventTypes().last())
    }

    // ---- what a guest may ask for ------------------------------------------

    @Test
    fun `a guest cannot take a table that is too small for them`() {
        assertFailsWith<DomainError.Invalid> { world.book(restaurant, party = 6, units = listOf(restaurant.unit("T1"))) }
    }

    @Test
    fun `staff may seat a party where they see fit`() {
        val squeezed = world.book(restaurant, party = 3, units = listOf(restaurant.unit("T1")), source = "PHONE")

        assertEquals("T1", squeezed.tables.single().label())
    }

    @Test
    fun `a guest cannot book a time between two sittings`() {
        val between = restaurant.seatingAt.plus(Duration.ofMinutes(10))

        assertFailsWith<DomainError.OutsideServiceHours> { world.book(restaurant, at = between) }
        assertEquals(between, world.book(restaurant, at = between, source = "PHONE").seatingAt)
    }

    @Test
    fun `a time that has gone by cannot be booked or offered`() {
        val late = Clock.fixed(restaurant.seatingAt.plus(Duration.ofMinutes(45)), ZoneOffset.UTC)
        val booking = BookingService(world.replica, world.reservations, world.guests, world.events, world.transactions, late)
        val availability = AvailabilityService(world.projector, world.holds, world.replica, late)

        assertFailsWith<DomainError.Invalid> { booking.book(request(restaurant.seatingAt)) }
        val offered = availability.search(restaurant.id, restaurant.date, 2, null, 0, null).offers.map { it.seatingAt }

        assertTrue(offered.isNotEmpty())
        assertTrue(offered.all { it.isAfter(restaurant.seatingAt.plus(Duration.ofMinutes(45))) })
    }

    @Test
    fun `a restaurant that is not open for business takes no bookings`() {
        world.jdbc
            .sql("UPDATE rep_restaurant SET status = 'DRAFT' WHERE id = :id")
            .param("id", restaurant.id)
            .update()

        assertFailsWith<DomainError.Conflict> { world.book(restaurant) }
        assertFalse(world.search(restaurant).open)
    }

    @Test
    fun `the date and the time have to agree`() {
        val request = request(restaurant.seatingAt).copy(date = restaurant.date.plusDays(1))

        assertFailsWith<DomainError.Invalid> { world.booking.book(request) }
    }

    // ---- the kitchen's pace -------------------------------------------------

    @Test
    fun `once the kitchen has all it can take, that time is neither offered nor booked`() {
        capCovers(4)
        world.book(restaurant, party = 4)

        assertTrue(world.search(restaurant, at = restaurant.seatingAt).offers.isEmpty())
        assertFailsWith<DomainError.SlotTaken> { world.book(restaurant) }
        val next = restaurant.seatingAt.plus(Duration.ofMinutes(30))
        assertEquals(next, world.book(restaurant, at = next).seatingAt, "the next half hour has a cap of its own")
    }

    @Test
    fun `staff may go over the pace, because they are the ones who set it`() {
        capCovers(4)
        world.book(restaurant, party = 4)

        world.book(restaurant, source = "PHONE")

        assertEquals(2, world.activeOccupancies())
    }

    @Test
    fun `guests confirming together cannot go over the pace between them`() {
        capCovers(4)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val attempts = (1..8).map { pool.submit(Callable { runCatching { world.book(restaurant) } }) }
            val results = attempts.map { it.get(60, TimeUnit.SECONDS) }

            assertEquals(2, results.count { it.isSuccess }, "two couples make four covers")
            assertTrue(results.mapNotNull { it.exceptionOrNull() }.all { it is DomainError.SlotTaken })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a service that uses one room does not seat people in another`() {
        val terrace = UUID.randomUUID()
        world.jdbc
            .sql(
                """
                INSERT INTO rep_business_day_window_area (window_id, area_id)
                SELECT id, :area FROM rep_business_day_window WHERE business_day_id = :day
                """.trimIndent(),
            ).param("area", terrace)
            .param("day", restaurant.businessDayId)
            .update()

        assertTrue(world.search(restaurant).offers.isEmpty())
        assertFailsWith<DomainError.SlotTaken> { world.book(restaurant) }
    }

    // ---- whose booking it is ------------------------------------------------

    @Test
    fun `typing somebody else's phone number does not make their record yours`() {
        val regular = world.book(restaurant, source = "PHONE", name = "Stalni gost")

        val stranger = world.book(restaurant, account = UUID.randomUUID(), name = "Neko drugi")

        assertNotEquals(regular.guestId, stranger.guestId)
        assertEquals("Stalni gost", world.guests.find(regular.guestId!!)?.fullName)
        assertNull(world.guests.find(regular.guestId)?.userId)
    }

    @Test
    fun `a phone booking does not end up in the account of whoever claims that number`() {
        val account = UUID.randomUUID()
        world.book(restaurant, account = account, name = "Napadač")

        world.book(restaurant, source = "PHONE", name = "Ana Jović")

        assertEquals(1, world.reservations.listForGuestUser(account, 10).size)
    }

    private fun block(unit: UUID) =
        world.lifecycle.blockTables(
            restaurantId = restaurant.id,
            unitIds = listOf(unit),
            from = restaurant.seatingAt,
            to = restaurant.seatingAt.plus(Duration.ofHours(1)),
            reason = "Klima",
            by = null,
        )

    private fun request(at: Instant) =
        BookingRequest(
            restaurantId = restaurant.id,
            date = restaurant.date,
            seatingAt = at,
            partySize = 2,
            contactName = "Ana Jović",
        )

    private fun capCovers(covers: Int) {
        world.jdbc
            .sql("UPDATE rep_business_day_window SET max_covers_per_interval = :covers WHERE business_day_id = :day")
            .param("covers", covers)
            .param("day", restaurant.businessDayId)
            .update()
    }

    /** Everybody is given the same best table first, and all but one of them have to be given another. */
    @Test
    fun `as many parties as there are tables can be booked in at once`() {
        (1..16).forEach { restaurant.addTable("X$it", seats = 4) }
        val pool = Executors.newFixedThreadPool(16)

        val booked =
            pool
                .invokeAll((1..16).map { Callable { world.book(restaurant, party = 4, source = "PHONE", name = "Gost $it") } })
                .map { it.get(60, TimeUnit.SECONDS) }
        pool.shutdown()

        assertEquals(16, booked.map { it.tables.single().unitId }.distinct().size)
    }

    @Test
    fun `a table somebody asked for by name is not swapped for another`() {
        val wanted = listOf(restaurant.unit("T1"))
        world.book(restaurant, units = wanted)

        assertFailsWith<DomainError.SlotTaken> { world.book(restaurant, units = wanted, source = "PHONE") }
    }
}
