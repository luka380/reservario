package com.reservario.reservation

import com.reservario.platform.core.error.DomainError
import com.reservario.reservation.application.BookingLookup
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.infrastructure.LookupAttemptRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@Tag("integration")
class BookingLookupIT {
    private val clock = MovableClock(Instant.now())
    private val world = ReservationWorld("booking_lookup_it")
    private val lookup = BookingLookup(world.reservations, LookupAttemptRepository(world.jdbc), clock)
    private lateinit var reservation: Reservation

    @BeforeEach
    fun seed() {
        world.clean()
        reservation = world.book(world.restaurant(), phone = "+381 60 123 4567", email = "ana@example.com")
    }

    @Test
    fun `the code opens the booking together with its phone or email`() {
        val typed = reservation.code.removePrefix("RSV-").lowercase()

        listOf("4567", "060 123 45 67", "+381601234567", " ANA@example.com ").forEach { contact ->
            assertEquals(reservation.id, lookup.find(reservation.code, contact).id, contact)
        }
        assertEquals(reservation.id, lookup.find(typed, "4567").id, "people leave out the RSV and the capitals")
    }

    @Test
    fun `a wrong contact and a wrong code are answered alike`() {
        val wrongContact = assertFailsWith<DomainError.NotFound> { lookup.find(reservation.code, "9999") }
        val wrongCode = assertFailsWith<DomainError.NotFound> { lookup.find("RSV-WWWWW", "4567") }

        assertEquals(wrongCode.message, wrongContact.message)
        assertEquals(wrongCode.metadata, wrongContact.metadata)
    }

    @Test
    fun `too little of a phone number proves nothing`() {
        listOf("", "567", "7", "@", "abc").forEach { contact ->
            clock.advance(Duration.ofHours(1))
            assertFailsWith<DomainError.NotFound>("'$contact'") { lookup.find(reservation.code, contact) }
        }
    }

    @Test
    fun `guessing stops after five, even with the right answer`() {
        repeat(5) { assertFailsWith<DomainError.NotFound> { lookup.find(reservation.code, "000$it") } }

        assertFailsWith<DomainError.RateLimited> { lookup.find(reservation.code, "4567") }
        clock.advance(Duration.ofMinutes(16))
        assertEquals(reservation.id, lookup.find(reservation.code, "4567").id)
    }

    @Test
    fun `a code that does not exist runs out of guesses the same way`() {
        repeat(5) { assertFailsWith<DomainError.NotFound> { lookup.find("RSV-WWWWW", "0000") } }

        assertFailsWith<DomainError.RateLimited> { lookup.find("RSV-WWWWW", "0000") }
    }

    @Test
    fun `guesses sent all at once are still counted`() {
        val pool = Executors.newFixedThreadPool(10)
        try {
            val answers =
                (1..20)
                    .map { pool.submit(Callable { runCatching { lookup.find(reservation.code, "0000") }.exceptionOrNull() }) }
                    .map { it.get(60, TimeUnit.SECONDS) }

            assertEquals(5, answers.count { it is DomainError.NotFound })
            assertEquals(15, answers.count { it is DomainError.RateLimited })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `old guesses are cleared away`() {
        assertFailsWith<DomainError.NotFound> { lookup.find("RSV-WWWWW", "0000") }
        assertEquals(0, lookup.forgetOldAttempts())

        clock.advance(Duration.ofMinutes(16))

        assertEquals(1, lookup.forgetOldAttempts())
    }

    private class MovableClock(
        private var now: Instant,
    ) : Clock() {
        fun advance(by: Duration) {
            now = now.plus(by)
        }

        override fun instant(): Instant = now

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this
    }
}
