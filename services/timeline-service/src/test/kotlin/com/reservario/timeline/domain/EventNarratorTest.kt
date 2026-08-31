package com.reservario.timeline.domain

import com.fasterxml.jackson.databind.ObjectMapper
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EventNarratorTest {
    private val json = ObjectMapper()
    private val marko = Actor(UUID.randomUUID(), "Marko Petrović", "HOST")
    private val system = Actor(null, "", "")

    private fun node(raw: String) = json.readTree(raw)

    @Test
    fun `a confirmed reservation reads as a sentence`() {
        val payload =
            node(
                """
                {"reservation":{"code":"RSV-8F3K2","contactName":"Ana Jovanović","partySize":4,
                 "tableLabels":["T12"]}}
                """.trimIndent(),
            )

        val summary = EventNarrator.summarise("reservation.confirmed", marko, payload)

        assertEquals(
            "Marko Petrović je potvrdio rezervaciju RSV-8F3K2 — Ana Jovanović, 4 osobe, T12",
            summary,
        )
    }

    @Test
    fun `Serbian counts agree with the number of guests`() {
        val one = node("""{"reservation":{"code":"A","contactName":"Ana","partySize":1,"tableLabels":["T1"]}}""")
        val three = node("""{"reservation":{"code":"A","contactName":"Ana","partySize":3,"tableLabels":["T1"]}}""")
        val nine = node("""{"reservation":{"code":"A","contactName":"Ana","partySize":9,"tableLabels":["T1"]}}""")

        assertTrue(EventNarrator.summarise("reservation.confirmed", marko, one).contains("1 osoba"))
        assertTrue(EventNarrator.summarise("reservation.confirmed", marko, three).contains("3 osobe"))
        assertTrue(EventNarrator.summarise("reservation.confirmed", marko, nine).contains("9 osoba"))
    }

    @Test
    fun `a merge names both tables before and after`() {
        val payload = node("""{"previousLabels":["T5"],"newLabels":["T5","T6"]}""")

        val summary = EventNarrator.summarise("tables.merged", marko, payload)

        assertEquals("Marko Petrović je spojio stolove T5 + T6 (ranije T5)", summary)
    }

    /**
     * An evening at a table, in order.
     *
     * These read as raw event types for a while — "Ana Jovanović — order.lines.added" — which
     * is a log line, not history. A timeline only a developer can read defeats the point of
     * keeping one.
     */
    @Test
    fun `opening a table names the table and the party`() {
        val payload = node("""{"session":{"tableLabels":["S3"],"guestCount":4}}""")

        assertEquals("Marko Petrović je otvorio račun za S3 — 4 osobe", EventNarrator.summarise("session.opened", marko, payload))
    }

    @Test
    fun `closing and moving a table are their own events`() {
        val payload = node("""{"session":{"tableLabels":["S5","S6"],"guestCount":9}}""")

        assertEquals("Marko Petrović je zatvorio sto S5 + S6", EventNarrator.summarise("session.closed", marko, payload))
        assertEquals("Marko Petrović je premestio goste na S5 + S6", EventNarrator.summarise("session.moved", marko, payload))
    }

    @Test
    fun `an order names what was ordered and what it came to`() {
        val payload =
            node(
                """
                {"itemNames":["Ćevapi","Srpska salata"],
                 "total":{"amountMinor":"136000","currency":"RSD"}}
                """.trimIndent(),
            )

        assertEquals(
            "Marko Petrović je poručio Ćevapi, Srpska salata — 1.360,00 RSD",
            EventNarrator.summarise("order.lines.added", marko, payload),
        )
    }

    @Test
    fun `a void records its reason and who allowed it`() {
        val payload = node("""{"itemName":"Karađorđeva šnicla","reason":"gost se predomislio","authorisedBy":"Jelena Marković"}""")

        assertEquals(
            "Marko Petrović je stornirao Karađorđeva šnicla — gost se predomislio (odobrio Jelena Marković)",
            EventNarrator.summarise("order.line.voided", marko, payload),
        )
    }

    @Test
    fun `a payment says how it was paid`() {
        val cash = node("""{"method":"CASH","amount":{"amountMinor":"486000","currency":"RSD"}}""")
        val card = node("""{"method":"CARD","amount":{"amountMinor":"486000","currency":"RSD"}}""")

        assertEquals("Marko Petrović je naplatio 4.860,00 RSD — gotovina", EventNarrator.summarise("payment.taken", marko, cash))
        assertEquals("Marko Petrović je naplatio 4.860,00 RSD — kartica", EventNarrator.summarise("payment.taken", marko, card))
    }

    @Test
    fun `a receipt keeps its number and its total`() {
        val payload = node("""{"receiptNumber":"2026-000001","total":{"amountMinor":"112000","currency":"RSD"}}""")

        assertEquals(
            "Marko Petrović je izdao račun 2026-000001 na 1.120,00 RSD",
            EventNarrator.summarise("receipt.issued", marko, payload),
        )
    }

    @Test
    fun `a fired course says which one`() {
        assertEquals(
            "Marko Petrović je poslao 2. sled u kuhinju",
            EventNarrator.summarise("order.course.fired", marko, node("""{"courseNo":2}""")),
        )
    }

    @Test
    fun `an amount under a thousand is not grouped`() {
        val payload = node("""{"receiptNumber":"2026-000009","total":{"amountMinor":"48000","currency":"RSD"}}""")

        assertEquals(
            "Marko Petrović je izdao račun 2026-000009 na 480,00 RSD",
            EventNarrator.summarise("receipt.issued", marko, payload),
        )
    }

    @Test
    fun `an event with nobody behind it is attributed to the system`() {
        val payload = node("""{"day":{"date":{"year":2026,"month":9,"day":12}}}""")

        val summary = EventNarrator.summarise("businessday.materialized", system, payload)

        assertEquals("Raspored je generisan za 12.09.2026.", summary)
    }

    @Test
    fun `a retired table is named in the entry that retires it`() {
        val payload = node("""{"tableId":"x","tableLabel":"T99"}""")

        assertEquals(
            "Marko Petrović je povukao sto T99 iz upotrebe",
            EventNarrator.summarise("table.retired", marko, payload),
        )
    }

    @Test
    fun `an unknown event type still produces a usable line`() {
        val summary = EventNarrator.summarise("something.entirely.new", marko, node("{}"))

        // Losing history because the renderer has not caught up would defeat the purpose.
        assertEquals("Marko Petrović — something.entirely.new", summary)
    }

    @Test
    fun `a reservation with no table yet says so rather than reading oddly`() {
        val payload = node("""{"reservation":{"code":"RSV-1","contactName":"Ana","partySize":2,"tableLabels":[]}}""")

        assertTrue(EventNarrator.summarise("reservation.confirmed", marko, payload).endsWith("bez stola"))
    }

    @Test
    fun `a role grant names both people`() {
        val payload = node("""{"roleKey":"SERVER","userDisplayName":"Jelena Ilić"}""")

        assertEquals(
            "Marko Petrović je dodelio ulogu SERVER korisniku Jelena Ilić",
            EventNarrator.summarise("role.assigned", marko, payload),
        )
    }
}
