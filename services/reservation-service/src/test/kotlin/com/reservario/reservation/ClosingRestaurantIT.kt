package com.reservario.reservation

import com.reservario.contracts.reservation.v1.ResumeSeatingRequest
import com.reservario.contracts.reservation.v1.StopSeatingRequest
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.testing.TestTokens
import com.reservario.reservation.application.WalkInParty
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.infrastructure.ReservationProtos
import io.grpc.Status
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith

/** Closing for good must not leave anybody behind: not at a table, and not with a booking. */
@Tag("integration")
class ClosingRestaurantIT {
    private val clock = SettableClock()
    private val world = ReservationWorld("closing_restaurant", clock)
    private lateinit var restaurant: TestRestaurant

    @BeforeEach
    fun seed() {
        world.clean()
        restaurant = world.restaurant()
        clock.now = restaurant.seatingAt
    }

    private fun walkIn(
        table: String,
        at: TestRestaurant = restaurant,
    ) = world.walkIns.seat(WalkInParty(at.id, listOf(at.unit(table)), guests = 2))

    private fun stop(role: String = "MANAGER"): List<String> {
        val request = StopSeatingRequest.newBuilder().setRestaurantId(ReservationProtos.uuid(restaurant.id)).build()
        return world.asking(TestTokens.sign(scopes = listOf(restaurant.id to listOf(role)))) { it.stopSeating(request) }.occupiedTablesList
    }

    private fun resume() {
        val request = ResumeSeatingRequest.newBuilder().setRestaurantId(ReservationProtos.uuid(restaurant.id)).build()
        world.asking(TestTokens.sign(scopes = listOf(restaurant.id to listOf("MANAGER")))) { it.resumeSeating(request) }
    }

    @Test
    fun `somebody still at a table is named, and nothing stops`() {
        walkIn("T5")

        assertEquals(listOf("T5"), stop())

        walkIn("T1")
        assertEquals(listOf("T1", "T5"), stop())
    }

    @Test
    fun `an empty restaurant seats nobody while it closes, and again when it does not`() {
        val expected = world.book(restaurant, units = listOf(restaurant.unit("T5")), source = "PHONE")
        assertEquals(emptyList(), stop())

        assertFailsWith<DomainError.Conflict> { walkIn("T1") }
        assertFailsWith<DomainError.Conflict> { world.lifecycle.seat(expected.id) }

        resume()
        walkIn("T1")
        assertEquals(ReservationStatus.SEATED, world.lifecycle.seat(expected.id).status)
    }

    @Test
    fun `a closing that nobody finished is forgotten after a minute`() {
        stop()

        clock.now = clock.now.plus(Duration.ofSeconds(61))

        assertEquals(ReservationStatus.SEATED, walkIn("T1").status)
    }

    @Test
    fun `only who may close the restaurant may stop it`() {
        assertEquals(Status.Code.PERMISSION_DENIED, Status.fromThrowable(assertFails { stop(role = "HOST") }).code)
    }

    @Test
    fun `a party that sits down in the same moment is either named or refused`() {
        val both = Executors.newFixedThreadPool(2)
        repeat(40) {
            val room = world.restaurant()
            val asked = both.submit(Callable { world.doors.close(room.id) })
            val seated = both.submit(Callable { runCatching { walkIn("T1", at = room) }.isSuccess })

            val named = asked.get(20, TimeUnit.SECONDS).isNotEmpty()
            assertEquals(named, seated.get(20, TimeUnit.SECONDS), "round $it")
        }
        both.shutdown()
    }

    @Test
    fun `a booking made in the same moment is refused or cancelled, and never forgotten`() {
        val all = Executors.newFixedThreadPool(5)
        clock.now = restaurant.seatingAt.minus(Duration.ofHours(3))
        repeat(25) {
            val room = world.restaurant()
            val bookings = List(4) { all.submit(Callable { runCatching { world.book(room, source = "PHONE") }.getOrNull() }) }
            all.submit { world.restaurantBecomes(room, "RETIRED") }.get(20, TimeUnit.SECONDS)

            val made = bookings.mapNotNull { it.get(20, TimeUnit.SECONDS) }
            assertEquals(made.map { ReservationStatus.CANCELLED }, made.map { world.lifecycle.get(it.id).status }, "round $it")
        }
        all.shutdown()
    }
}
