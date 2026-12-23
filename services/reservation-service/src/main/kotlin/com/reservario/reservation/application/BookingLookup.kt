package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationCode
import com.reservario.reservation.infrastructure.LookupAttemptRepository
import com.reservario.reservation.infrastructure.ReservationRepository
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Finds a booking for somebody who is not signed in.
 *
 * The code is five characters that get read out over the phone, so it only says *which*
 * booking. Who is asking is shown by something the booking's owner knows: its email address, or
 * at least the last four digits of its phone number.
 *
 * Every failure looks the same, whether the code or the contact was wrong, and a code takes
 * only a few wrong guesses. The count is kept for codes that do not exist as well, or running
 * out of guesses would itself reveal which ones do.
 */
@Service
class BookingLookup(
    private val reservations: ReservationRepository,
    private val attempts: LookupAttemptRepository,
    private val clock: Clock,
) {
    fun find(
        code: String,
        contact: String,
    ): Reservation {
        val wanted = ReservationCode.normalise(code) ?: throw notFound()
        val now = Instant.now(clock)
        // Counted before looking, and in a statement of its own, so that guesses sent all at
        // once cannot slip past the limit together.
        val used = attempts.count(wanted, now, now.minus(WINDOW))
        if (used > MAX_ATTEMPTS) throw DomainError.RateLimited(WINDOW.seconds.toInt())

        val reservation = reservations.findByCode(wanted)?.takeIf { it.isContactedBy(contact) } ?: throw notFound()
        attempts.clear(wanted)
        return reservation
    }

    /** The same proof for a booking the caller already has the id of. */
    fun verify(
        reservation: Reservation,
        contact: String,
    ) {
        find(reservation.code, contact)
    }

    fun forgetOldAttempts(): Int = attempts.purge(Instant.now(clock).minus(WINDOW))

    private fun notFound() = DomainError.NotFound("reservation", "")

    private companion object {
        const val MAX_ATTEMPTS = 5
        val WINDOW: Duration = Duration.ofMinutes(15)
    }
}
