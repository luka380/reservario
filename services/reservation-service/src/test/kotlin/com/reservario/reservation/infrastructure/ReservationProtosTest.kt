package com.reservario.reservation.infrastructure

import com.reservario.reservation.domain.Guest
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationStatus
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ReservationProtosTest {
    private val guest =
        Guest(id = UUID.randomUUID(), fullName = "Marko Petrović", tags = listOf("VIP"), note = "Kasni", noShowCount = 2)

    private val reservation =
        Reservation(
            id = UUID.randomUUID(),
            restaurantId = UUID.randomUUID(),
            code = "RSV-ABCDE",
            businessDate = LocalDate.of(2026, 9, 1),
            seatingAt = Instant.parse("2026-09-01T18:00:00Z"),
            endsAt = Instant.parse("2026-09-01T20:00:00Z"),
            partySize = 2,
            turnMinutes = 120,
            status = ReservationStatus.CONFIRMED,
            source = "WEB",
            guestId = guest.id,
            contactName = "Marko Petrović",
            guestNote = "Pored prozora",
            staffNote = "Prošli put se žalio",
        )

    @Test
    fun `a guest gets the booking without what the staff wrote about them`() {
        val seen = ReservationProtos.reservationForGuest(reservation)

        assertEquals("RSV-ABCDE", seen.code)
        assertEquals("Pored prozora", seen.guestNote)
        assertEquals("", seen.staffNote)
        assertFalse(seen.hasGuest(), "the guest record carries tags, a note and a no-show count")
    }

    @Test
    fun `the staff get all of it`() {
        val seen = ReservationProtos.reservation(reservation, guest)

        assertEquals("Prošli put se žalio", seen.staffNote)
        assertEquals(2, seen.guest.noShowCount)
    }
}
