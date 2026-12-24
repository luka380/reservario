package com.reservario.reservation

import com.reservario.contracts.reservation.v1.CancelReservationRequest
import com.reservario.contracts.reservation.v1.ListReservationsRequest
import com.reservario.contracts.reservation.v1.LookupReservationRequest
import com.reservario.contracts.reservation.v1.Reservation
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.testing.TestTokens
import com.reservario.reservation.infrastructure.ReservationProtos
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** The restaurant's page is gone, and the bookings of its guests are still theirs to read and cancel. */
@Tag("integration")
class HiddenRestaurantIT {
    private val world = ReservationWorld("hidden_restaurant", SettableClock())
    private lateinit var restaurant: TestRestaurant

    @BeforeEach
    fun seed() {
        world.clean()
        restaurant = world.restaurant()
    }

    private fun lookedUp(code: String): Reservation =
        world.asking(null) {
            it.lookupReservation(
                LookupReservationRequest
                    .newBuilder()
                    .setCode(code)
                    .setContact("ana@example.com")
                    .build(),
            )
        }

    private fun assertReadable(booking: Reservation) {
        assertEquals("Kafana Tri Šešira", booking.place.name)
        assertEquals(restaurant.timezone, booking.place.timezone)
        assertEquals("+381 11 324 7501", booking.place.phone)
        assertFalse(booking.place.takesBookings)
    }

    @Test
    fun `a guest still sees where and when, by code and among their own, and can cancel`() {
        val ana = UUID.randomUUID()
        val token = TestTokens.sign(ana, scopes = listOf(null to listOf("CUSTOMER")))
        val booking = world.book(restaurant, account = ana)

        world.restaurantBecomes(restaurant, "SUSPENDED")

        assertReadable(lookedUp(booking.code))
        val mine = ListReservationsRequest.newBuilder().setGuestUserId(ReservationProtos.uuid(ana)).build()
        assertReadable(world.asking(token) { it.listReservations(mine) }.reservationsList.single())
        assertFailsWith<DomainError.Conflict>("no new ones") { world.book(restaurant) }

        val cancel = CancelReservationRequest.newBuilder().setId(ReservationProtos.uuid(booking.id)).build()
        val cancelled = world.asking(token) { it.cancelReservation(cancel) }
        assertEquals("CANCELLED", cancelled.status)
        assertReadable(cancelled)
    }

    @Test
    fun `after closing for good the code still opens the booking, cancelled and with the reason`() {
        val booking = world.book(restaurant)

        world.restaurantBecomes(restaurant, "RETIRED")

        val after = lookedUp(booking.code)
        assertEquals("CANCELLED" to "Restoran je zauvek zatvoren.", after.status to after.cancelReason)
        assertReadable(after)
    }
}
