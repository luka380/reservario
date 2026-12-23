package com.reservario.reservation

import com.reservario.contracts.reservation.v1.CancelReservationRequest
import com.reservario.contracts.reservation.v1.CreateReservationRequest
import com.reservario.contracts.reservation.v1.GetReservationRequest
import com.reservario.contracts.reservation.v1.ModifyReservationRequest
import com.reservario.contracts.reservation.v1.SeatWalkInRequest
import com.reservario.platform.testing.TestTokens
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.infrastructure.ReservationProtos
import io.grpc.Status
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

/** Whose booking it is, asked the way a stranger would: over the wire, with an ordinary account. */
@Tag("integration")
class WhoMayTouchABookingIT {
    private val clock = SettableClock()
    private val world = ReservationWorld("who_may_touch_it", clock)
    private lateinit var restaurant: TestRestaurant

    @BeforeEach
    fun seed() {
        world.clean()
        restaurant = world.restaurant()
    }

    /** Signing up gives everybody this role, at no restaurant in particular. */
    private fun guest(id: UUID = UUID.randomUUID()) = TestTokens.sign(id, scopes = listOf(null to listOf("CUSTOMER")))

    private fun host(at: UUID) = TestTokens.sign(scopes = listOf(null to listOf("CUSTOMER"), at to listOf("HOST")))

    private fun refused(call: () -> Unit): Status.Code = Status.fromThrowable(assertFails { call() }).code

    private fun cancel(
        id: UUID,
        contact: String = "",
    ) = CancelReservationRequest
        .newBuilder()
        .setId(ReservationProtos.uuid(id))
        .setContact(contact)
        .build()

    private fun move(
        id: UUID,
        party: Int = 1,
    ) = ModifyReservationRequest
        .newBuilder()
        .setId(ReservationProtos.uuid(id))
        .setPartySize(party)
        .build()

    @Test
    fun `an account that did not make a booking cannot cancel, change or read it`() {
        val booking = world.book(restaurant, account = UUID.randomUUID())
        val read = GetReservationRequest.newBuilder().setId(ReservationProtos.uuid(booking.id)).build()

        listOf(guest(), host(UUID.randomUUID())).forEach { stranger ->
            assertEquals(Status.Code.PERMISSION_DENIED, refused { world.asking(stranger) { it.cancelReservation(cancel(booking.id)) } })
            assertEquals(Status.Code.PERMISSION_DENIED, refused { world.asking(stranger) { it.modifyReservation(move(booking.id)) } })
            assertEquals(Status.Code.PERMISSION_DENIED, refused { world.asking(stranger) { it.getReservation(read) } })
        }
        assertEquals(Status.Code.UNAUTHENTICATED, refused { world.asking(null) { it.cancelReservation(cancel(booking.id)) } })
        assertEquals(ReservationStatus.CONFIRMED, world.lifecycle.get(booking.id).status)
    }

    @Test
    fun `whoever made it can, and so can the staff there and somebody who knows its phone number`() {
        val owner = UUID.randomUUID()
        val cancellers =
            listOf<Pair<String?, String>>(guest(owner) to "", host(restaurant.id) to "", null to "4567", guest() to "ana@example.com")

        cancellers.forEach { (token, contact) ->
            val booking = world.book(restaurant, account = owner)
            val cancelled = world.asking(token) { it.cancelReservation(cancel(booking.id, contact)) }
            assertEquals("CANCELLED", cancelled.status)
        }
    }

    @Test
    fun `calling oneself the staff does not make it so`() {
        listOf("PHONE", "STAFF").forEach { source ->
            assertEquals(Status.Code.PERMISSION_DENIED, refused { world.asking(guest()) { it.createReservation(request(source)) } })
            assertEquals(Status.Code.UNAUTHENTICATED, refused { world.asking(null) { it.createReservation(request(source)) } })
        }
        listOf("WALK_IN", "whatever").forEach { source ->
            assertEquals(
                Status.Code.INVALID_ARGUMENT,
                refused { world.asking(host(restaurant.id)) { it.createReservation(request(source)) } },
            )
        }
        assertEquals("PHONE", world.asking(host(restaurant.id)) { it.createReservation(request("PHONE")) }.source)
    }

    @Test
    fun `only the staff seat people at the door`() {
        val party =
            SeatWalkInRequest
                .newBuilder()
                .setRestaurantId(ReservationProtos.uuid(restaurant.id))
                .addTableUnitIds(ReservationProtos.uuid(restaurant.unit("T1")))
                .setPartySize(2)
                .build()

        assertEquals(Status.Code.PERMISSION_DENIED, refused { world.asking(guest()) { it.seatWalkIn(party) } })
        assertEquals("SEATED", world.asking(host(restaurant.id)) { it.seatWalkIn(party) }.status)
    }

    @Test
    fun `nobody's name is fifty thousand letters long`() {
        val long = "a".repeat(50_000)
        val mistakes =
            listOf<CreateReservationRequest.Builder.() -> Unit>(
                { contactName = long },
                { contactName = " " },
                { guestNote = long },
                { occasion = long },
                { contactPhone = "nemam" },
                { contactEmail = "ana" },
                {
                    contactPhone = ""
                    contactEmail = ""
                },
            )

        mistakes.forEach { mistake ->
            val asked = request("WEB").toBuilder().apply(mistake).build()
            assertEquals(Status.Code.INVALID_ARGUMENT, refused { world.asking(null) { it.createReservation(asked) } })
        }
        assertEquals("en", world.asking(null) { it.createReservation(request("WEB")) }.language)
    }

    private fun request(source: String): CreateReservationRequest =
        CreateReservationRequest
            .newBuilder()
            .setRestaurantId(ReservationProtos.uuid(restaurant.id))
            .setDate(ReservationProtos.date(restaurant.date))
            .setSeatingAt(ReservationProtos.timestamp(restaurant.seatingAt))
            .setPartySize(2)
            .setContactName("Ana Jović")
            .setContactPhone("+381 60 123 4567")
            .setSource(source)
            .setLanguage("en-GB")
            .build()
}
