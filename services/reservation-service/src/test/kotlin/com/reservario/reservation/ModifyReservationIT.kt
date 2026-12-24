package com.reservario.reservation

import com.reservario.platform.core.error.DomainError
import com.reservario.reservation.application.ReservationChange
import com.reservario.reservation.application.ReservationLifecycleService
import com.reservario.reservation.domain.Reservation
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.time.Clock
import java.time.Duration
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Changing a booking has to end in one that could have been made that way. */
@Tag("integration")
class ModifyReservationIT {
    private val clock = SettableClock()
    private val world = ReservationWorld("modify_reservation_it", clock)
    private lateinit var restaurant: TestRestaurant

    @BeforeEach
    fun seed() {
        world.clean()
        restaurant = world.restaurant()
        clock.now = restaurant.seatingAt.minus(Duration.ofDays(1))
    }

    private fun change(
        reservation: Reservation,
        change: ReservationChange,
        byStaff: Boolean = false,
    ) = world.lifecycle.modify(reservation.id, change, byStaff, reservation.version)

    @Test
    fun `a party that grows past its table is given one that fits`() {
        val couple = world.book(restaurant, party = 2)

        val four = change(couple, ReservationChange(partySize = 4))

        assertEquals("T1", couple.tables.single().label())
        assertEquals("T5", four.tables.single().label())
        assertEquals(1, world.activeOccupancies(), "the small table is free again")
    }

    @Test
    fun `a party keeps its table when it still works`() {
        val reservation = world.book(restaurant, party = 2, units = listOf(restaurant.unit("T5")))

        val later = change(reservation, ReservationChange(seatingAt = restaurant.seatingAt.plus(Duration.ofMinutes(30))))

        assertEquals("T5", later.tables.single().label())
    }

    @Test
    fun `a guest cannot grow a booking past what the restaurant takes`() {
        val reservation = world.book(restaurant)

        assertFailsWith<DomainError.PartyTooLarge> { change(reservation, ReservationChange(partySize = 21)) }
        assertFailsWith<DomainError.PartyTooLarge> { change(reservation, ReservationChange(partySize = 18)) }
        assertEquals(2, world.lifecycle.get(reservation.id).partySize)
        assertEquals(1, world.activeOccupancies(), "a refused change leaves the booking as it was")
    }

    @Test
    fun `a guest cannot move a booking outside service hours or past the horizon`() {
        val reservation = world.book(restaurant)

        assertFailsWith<DomainError.OutsideServiceHours> {
            change(reservation, ReservationChange(seatingAt = restaurant.seatingAt.minus(Duration.ofHours(6))))
        }
        assertFailsWith<DomainError.BeyondBookingHorizon> {
            change(reservation, ReservationChange(seatingAt = restaurant.seatingAt.plus(Duration.ofDays(90))))
        }
    }

    @Test
    fun `a change to a taken time says which times are free`() {
        listOf("T1", "T5", "T6", "T20/A", "T20/B").forEach { world.book(restaurant, units = listOf(restaurant.unit(it)), source = "PHONE") }
        val evening = world.book(restaurant, at = restaurant.seatingAt.plus(Duration.ofHours(3)))

        val refused =
            assertFailsWith<DomainError.SlotTaken> { change(evening, ReservationChange(seatingAt = restaurant.seatingAt)) }

        assertTrue(refused.metadata.getValue("alternatives").isNotBlank())
        assertEquals(evening.seatingAt, world.lifecycle.get(evening.id).seatingAt)
    }

    @Test
    fun `moving a booking to another day moves it in the book`() {
        val nextDay = restaurant.addDay(restaurant.date.plusDays(1))
        val reservation = world.book(restaurant)

        val moved = change(reservation, ReservationChange(seatingAt = nextDay))

        assertEquals(restaurant.date.plusDays(1), moved.businessDate)
        assertTrue(world.reservations.listByDay(restaurant.id, restaurant.date, null).isEmpty())
    }

    @Test
    fun `only staff write the staff note`() {
        val reservation = world.book(restaurant)

        val byGuest = change(reservation, ReservationChange(guestNote = "Dolazi baka", staffNote = "VIP, besplatno piće"))
        val byStaff = change(byGuest, ReservationChange(staffNote = "Alergija na orahe"), byStaff = true)

        assertEquals("Dolazi baka", byGuest.guestNote)
        assertNull(byGuest.staffNote)
        assertEquals("Alergija na orahe", byStaff.staffNote)
    }

    @Test
    fun `changing a note does not touch the table`() {
        val reservation = world.book(restaurant, units = listOf(restaurant.unit("T6")))

        change(reservation, ReservationChange(guestNote = "Kod prozora"))

        assertEquals(
            "T6",
            world.lifecycle
                .get(reservation.id)
                .tables
                .single()
                .label(),
        )
        assertEquals(1, world.activeOccupancies())
    }

    @Test
    fun `once the time has come a guest has to call`() {
        val reservation = world.book(restaurant)
        val late = Clock.fixed(restaurant.seatingAt.plusSeconds(60), ZoneOffset.UTC)
        val lifecycle =
            ReservationLifecycleService(
                world.reservations,
                world.replica,
                world.guests,
                world.events,
                world.doors,
                world.transactions,
                late,
            )

        assertFailsWith<DomainError.Conflict> {
            lifecycle.modify(reservation.id, ReservationChange(partySize = 3), byStaff = false, reservation.version)
        }
        assertFailsWith<DomainError.Conflict> { lifecycle.cancel(reservation.id, null, null, byStaff = false) }
    }

    @Test
    fun `a guest who joins a seated party does not move everybody`() {
        val reservation = world.book(restaurant, party = 2)
        clock.now = restaurant.seatingAt
        val seated = world.lifecycle.seat(reservation.id)

        val three = change(seated, ReservationChange(partySize = 3), byStaff = true)

        assertEquals("T1", three.tables.single().label())
        assertEquals(3, three.partySize)
        assertEquals(1, world.activeOccupancies())
        assertFailsWith<DomainError.Conflict> {
            change(three, ReservationChange(seatingAt = restaurant.seatingAt.plus(Duration.ofHours(1))), byStaff = true)
        }
    }

    @Test
    fun `two people changing the same booking do not overwrite each other`() {
        val reservation = world.book(restaurant)
        change(reservation, ReservationChange(partySize = 3))

        assertFailsWith<DomainError.StaleVersion> { change(reservation, ReservationChange(partySize = 4)) }
    }
}
