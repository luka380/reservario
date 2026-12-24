package com.reservario.reservation

import com.reservario.platform.testing.Containers
import com.reservario.reservation.application.AvailabilitySource
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** MongoDB and Redis make a search faster. Without them it is slower, and right all the same. */
@Tag("integration")
class OutageIT {
    private val clock = SettableClock()
    private val world = ReservationWorld("outage_it", clock, mongo, redis)
    private lateinit var restaurant: TestRestaurant

    @BeforeEach
    fun seed() {
        world.clean()
        restaurant = world.restaurant()
        clock.now = restaurant.seatingAt.minus(Duration.ofDays(1))
    }

    private fun <T> inSeconds(action: () -> T): T {
        val start = Instant.now()
        val result = action()
        val took = Duration.between(start, Instant.now())
        assertTrue(took < Duration.ofSeconds(5), "took $took")
        return result
    }

    private fun isOffered(unit: String) =
        world.search(restaurant, at = restaurant.seatingAt).offers.any { restaurant.unit(unit) in it.offer.unitIds }

    private fun whileBothHang(action: () -> Unit) = Containers.whileHung(mongo) { Containers.whileHung(redis, action) }

    @Test
    fun `free times are worked out from the database`() {
        world.search(restaurant)

        whileBothHang {
            val found = inSeconds { world.search(restaurant) }

            assertEquals(AvailabilitySource.DATABASE, found.source)
            assertTrue(found.offers.isNotEmpty())
            val token = inSeconds { world.holds.hold(restaurant.id, listOf(restaurant.unit("T1")), restaurant.seatingAt) }
            assertNotNull(token, "a guest can still go on to book")
        }
    }

    @Test
    fun `a day kept from before the outage is not believed after it`() {
        assertTrue(isOffered("T1"))

        whileBothHang {
            val booked = world.book(restaurant, units = listOf(restaurant.unit("T1")))
            inSeconds { world.availability.invalidate(restaurant.id, booked.businessDate) }
        }
        // For as long as the breakers leave them alone.
        Thread.sleep(Duration.ofSeconds(6))

        assertFalse(isOffered("T1"))
        assertFalse(isOffered("T1"), "nor what is kept from now on")
        assertEquals(AvailabilitySource.CACHE, world.search(restaurant).source)
    }

    private companion object {
        val mongo by lazy { Containers.ownMongo() }
        val redis by lazy { Containers.ownRedis() }
    }
}
