package com.reservario.notification.domain

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TemplatesTest {
    private val reservation =
        ReservationSummary(
            code = "RSV-8F3K2",
            guestName = "Ana Jovanović",
            restaurantName = "Kafana Tri Šešira",
            // 19:00 in Belgrade on 12 September 2026 is 17:00 UTC.
            seatingAt = Instant.parse("2026-09-12T17:00:00Z"),
            partySize = 4,
            tableLabels = listOf("T12"),
        )

    @Test
    fun `a confirmation is written in Serbian`() {
        val message = Templates.render(NotificationKind.RESERVATION_CONFIRMED, reservation)

        assertEquals("Rezervacija potvrđena — Kafana Tri Šešira", message.title)
        assertTrue(message.body.contains("Poštovani/a Ana Jovanović"))
        assertTrue(message.body.contains("Šifra rezervacije: RSV-8F3K2"))
    }

    @Test
    fun `the time is the restaurant's, not the server's`() {
        val message = Templates.render(NotificationKind.RESERVATION_CONFIRMED, reservation)

        // The instant is 17:00 UTC; the guest is told 19:00, which is what the sign outside says.
        assertTrue(message.body.contains("12.09.2026. u 19:00"), message.body)
    }

    @Test
    fun `a restaurant in another timezone is rendered in its own time`() {
        val message =
            Templates.render(
                NotificationKind.RESERVATION_CONFIRMED,
                reservation.copy(timezone = "Atlantic/Reykjavik"),
            )

        assertTrue(message.body.contains("u 17:00"), message.body)
    }

    @Test
    fun `guest counts agree in Serbian`() {
        assertTrue(render(1).contains("1 osoba"))
        assertTrue(render(3).contains("3 osobe"))
        assertTrue(render(7).contains("7 osoba"))
    }

    private fun render(party: Int) = Templates.render(NotificationKind.RESERVATION_CONFIRMED, reservation.copy(partySize = party)).body

    @Test
    fun `a reminder leads with the time so it is readable in a notification list`() {
        val message = Templates.render(NotificationKind.RESERVATION_REMINDER, reservation)

        assertEquals("Podsetnik — danas u 19:00, Kafana Tri Šešira", message.title)
    }

    @Test
    fun `a cancellation does not pretend the booking still stands`() {
        val message = Templates.render(NotificationKind.RESERVATION_CANCELLED, reservation)

        assertTrue(message.title.startsWith("Rezervacija otkazana"))
        assertTrue(message.body.contains("otkazana"))
    }

    @Test
    fun `the html body escapes anything a guest typed`() {
        val message =
            Templates.render(
                NotificationKind.RESERVATION_CONFIRMED,
                reservation.copy(guestName = "<script>alert('x')</script>"),
            )

        assertTrue(message.html.contains("&lt;script&gt;"))
        assertTrue(!message.html.contains("<script>"))
    }

    @Test
    fun `several tables are listed as a merge`() {
        val message =
            Templates.render(NotificationKind.RESERVATION_CONFIRMED, reservation.copy(tableLabels = listOf("T5", "T6")))

        assertTrue(message.body.contains("Sto: T5 + T6"))
    }
}
