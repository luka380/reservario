package com.reservario.notification.domain

import java.time.Instant
import java.time.ZoneId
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
        val message = Templates.render(BookingNotice(NotificationKind.RESERVATION_CONFIRMED, reservation))

        assertEquals("Rezervacija potvrđena — Kafana Tri Šešira", message.title)
        assertTrue(message.body.contains("Poštovani/a Ana Jovanović"))
        assertTrue(message.body.contains("Šifra rezervacije: RSV-8F3K2"))
    }

    @Test
    fun `the time is the restaurant's, not the server's`() {
        val message = Templates.render(BookingNotice(NotificationKind.RESERVATION_CONFIRMED, reservation))

        // The instant is 17:00 UTC; the guest is told 19:00, which is what the sign outside says.
        assertTrue(message.body.contains("12.09.2026. u 19:00"), message.body)
    }

    @Test
    fun `a restaurant in another timezone is rendered in its own time`() {
        val message =
            Templates.render(
                BookingNotice(NotificationKind.RESERVATION_CONFIRMED, reservation.copy(timezone = ZoneId.of("Atlantic/Reykjavik"))),
            )

        assertTrue(message.body.contains("u 17:00"), message.body)
    }

    @Test
    fun `guest counts agree in Serbian`() {
        assertTrue(render(1).contains("1 osoba"))
        assertTrue(render(3).contains("3 osobe"))
        assertTrue(render(7).contains("7 osoba"))
        assertTrue(render(12).contains("12 osoba"))
        assertTrue(render(22).contains("22 osobe"))
    }

    private fun render(party: Int) =
        Templates.render(BookingNotice(NotificationKind.RESERVATION_CONFIRMED, reservation.copy(partySize = party))).body

    @Test
    fun `a reminder leads with the time so it is readable in a notification list`() {
        val message = Templates.render(BookingNotice(NotificationKind.RESERVATION_REMINDER, reservation))

        assertEquals("Podsetnik — 12.09.2026. u 19:00, Kafana Tri Šešira", message.title)
    }

    @Test
    fun `a cancellation does not pretend the booking still stands`() {
        val message = Templates.render(BookingNotice(NotificationKind.RESERVATION_CANCELLED, reservation))

        assertTrue(message.title.startsWith("Rezervacija otkazana"))
        assertTrue(message.body.contains("otkazana"))
    }

    @Test
    fun `the html body escapes anything a guest typed`() {
        val message =
            Templates.render(
                BookingNotice(NotificationKind.RESERVATION_CONFIRMED, reservation.copy(guestName = "<script>alert('x')</script>")),
            )

        assertTrue(message.html.contains("&lt;script&gt;"))
        assertTrue(!message.html.contains("<script>"))
    }

    @Test
    fun `several tables are listed as a merge`() {
        val message =
            Templates.render(BookingNotice(NotificationKind.RESERVATION_CONFIRMED, reservation.copy(tableLabels = listOf("T5", "T6"))))

        assertTrue(message.body.contains("Sto: T5 + T6"))
    }

    /** One of everything there is to say. */
    private val everything: List<Notice> =
        NotificationKind.entries.map { kind ->
            when (kind) {
                NotificationKind.RECEIPT_ISSUED -> ReceiptNotice("Tri Šešira", "Ana", "2026-000001", "600,00 RSD")
                NotificationKind.SHIFT_PUBLISHED, NotificationKind.SHIFT_CANCELLED ->
                    ShiftNotice(
                        kind,
                        "Tri Šešira",
                        reservation.seatingAt,
                        reservation.seatingAt.plusSeconds(3600),
                        ZoneId.of("Europe/Belgrade"),
                    )
                NotificationKind.SYSTEM -> RoleNotice("Tri Šešira", "SERVER", granted = true)
                else -> BookingNotice(kind, reservation)
            }
        }

    @Test
    fun `everything there is to say can be said in both languages`() {
        everything.forEach { notice ->
            val serbian = Templates.render(notice, Language.SERBIAN)
            val english = Templates.render(notice, Language.ENGLISH)

            assertTrue(serbian.title.isNotBlank() && serbian.body.isNotBlank(), "${notice.kind}")
            assertTrue(serbian.title != english.title && serbian.body != english.body, "${notice.kind} is not translated")
            listOf(serbian, english).forEach { assertTrue("null" !in it.html && "\${" !in it.html, it.html) }
        }
    }

    @Test
    fun `a language there are no texts in is answered in English, and none at all in Serbian`() {
        assertEquals(Language.ENGLISH, Language.of("de"))
        assertEquals(Language.ENGLISH, Language.of("en-GB"))
        assertEquals(Language.SERBIAN, Language.of("sr-Latn"))
        assertEquals(Language.SERBIAN, Language.of(null))
    }
}
