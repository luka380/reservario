package com.reservario.timeline.domain

import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EventNarratorTest {
    private val json = ObjectMapper()
    private val marko = Actor(UUID.randomUUID(), "Marko Petrović", "HOST")
    private val system = Actor(null, "", "")

    private fun summarise(
        type: String,
        actor: Actor,
        payload: JsonNode,
    ): String = EventNarrator.summarise(type, actor, payload).serbian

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

        val summary = summarise("reservation.confirmed", marko, payload)

        assertEquals(
            "Marko Petrović: potvrđena rezervacija RSV-8F3K2 — Ana Jovanović, 4 osobe, T12",
            summary,
        )
    }

    @Test
    fun `Serbian counts agree with the number of guests`() {
        val one = node("""{"reservation":{"code":"A","contactName":"Ana","partySize":1,"tableLabels":["T1"]}}""")
        val three = node("""{"reservation":{"code":"A","contactName":"Ana","partySize":3,"tableLabels":["T1"]}}""")
        val nine = node("""{"reservation":{"code":"A","contactName":"Ana","partySize":9,"tableLabels":["T1"]}}""")

        assertTrue(summarise("reservation.confirmed", marko, one).contains("1 osoba"))
        assertTrue(summarise("reservation.confirmed", marko, three).contains("3 osobe"))
        assertTrue(summarise("reservation.confirmed", marko, nine).contains("9 osoba"))
    }

    @Test
    fun `a merge names both tables before and after`() {
        val payload = node("""{"previousLabels":["T5"],"newLabels":["T5","T6"]}""")

        val summary = summarise("tables.merged", marko, payload)

        assertEquals("Marko Petrović: spojeni stolovi T5 + T6 (ranije T5)", summary)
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

        assertEquals("Marko Petrović: otvoren sto S3 — 4 osobe", summarise("session.opened", marko, payload))
    }

    @Test
    fun `closing and moving a table are their own events`() {
        val payload = node("""{"session":{"tableLabels":["S5","S6"],"guestCount":9}}""")

        assertEquals("Marko Petrović: zatvoren sto S5 + S6", summarise("session.closed", marko, payload))
        assertEquals("Marko Petrović: gosti premešteni za sto S5 + S6", summarise("session.moved", marko, payload))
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
            "Marko Petrović: poručeno Ćevapi, Srpska salata — 1.360,00 RSD",
            summarise("order.lines.added", marko, payload),
        )
    }

    @Test
    fun `a void records its reason and who allowed it`() {
        val payload = node("""{"itemName":"Karađorđeva šnicla","reason":"gost se predomislio","authorisedBy":"Jelena Marković"}""")

        assertEquals(
            "Marko Petrović: stornirano Karađorđeva šnicla — gost se predomislio (uz odobrenje: Jelena Marković)",
            summarise("order.line.voided", marko, payload),
        )
    }

    @Test
    fun `a payment says how it was paid`() {
        val cash = node("""{"method":"CASH","amount":{"amountMinor":"486000","currency":"RSD"}}""")
        val card = node("""{"method":"CARD","amount":{"amountMinor":"486000","currency":"RSD"}}""")

        assertEquals("Marko Petrović: naplaćeno 4.860,00 RSD — gotovina", summarise("payment.taken", marko, cash))
        assertEquals("Marko Petrović: naplaćeno 4.860,00 RSD — kartica", summarise("payment.taken", marko, card))
    }

    @Test
    fun `a receipt keeps its number and its total`() {
        val payload = node("""{"receiptNumber":"2026-000001","total":{"amountMinor":"112000","currency":"RSD"}}""")

        assertEquals(
            "Marko Petrović: izdat račun 2026-000001 na 1.120,00 RSD",
            summarise("receipt.issued", marko, payload),
        )
    }

    @Test
    fun `a fired course says which one`() {
        assertEquals(
            "Marko Petrović: u kuhinju poslata 2. tura",
            summarise("order.course.fired", marko, node("""{"courseNo":2}""")),
        )
    }

    @Test
    fun `an amount under a thousand is not grouped`() {
        val payload = node("""{"receiptNumber":"2026-000009","total":{"amountMinor":"48000","currency":"RSD"}}""")

        assertEquals(
            "Marko Petrović: izdat račun 2026-000009 na 480,00 RSD",
            summarise("receipt.issued", marko, payload),
        )
    }

    @Test
    fun `an event with nobody behind it is attributed to the system`() {
        val payload = node("""{"day":{"date":{"year":2026,"month":9,"day":12}}}""")

        val summary = summarise("businessday.materialized", system, payload)

        assertEquals("Sistem: napravljen raspored za 12.09.2026.", summary)
    }

    @Test
    fun `a retired table is named in the entry that retires it`() {
        val payload = node("""{"tableId":"x","tableLabel":"T99"}""")

        assertEquals(
            "Marko Petrović: sto T99 više se ne koristi",
            summarise("table.retired", marko, payload),
        )
    }

    @Test
    fun `an unknown event type still produces a usable line`() {
        val summary = summarise("something.entirely.new", marko, node("{}"))

        // Losing history because the renderer has not caught up would defeat the purpose.
        assertEquals("Marko Petrović: something.entirely.new", summary)
    }

    @Test
    fun `a reservation with no table yet says so rather than reading oddly`() {
        val payload = node("""{"reservation":{"code":"RSV-1","contactName":"Ana","partySize":2,"tableLabels":[]}}""")

        assertTrue(summarise("reservation.confirmed", marko, payload).endsWith("bez stola"))
    }

    @Test
    fun `a role grant names both people`() {
        val payload = node("""{"roleKey":"SERVER","userDisplayName":"Jelena Ilić"}""")

        assertEquals(
            "Marko Petrović: dodeljena uloga konobar — Jelena Ilić",
            summarise("role.assigned", marko, payload),
        )
    }

    /**
     * What every service puts in its outbox. A type missing here reads as "Marko — order.line.changed".
     */
    @Test
    fun `there is a sentence for everything that is published`() {
        val published =
            listOf(
                "reservation.confirmed reservation.modified reservation.cancelled reservation.seated reservation.completed",
                "reservation.no_show reservation.reinstated reservation.table_ready reservation.tables.assigned",
                "tables.merged table.divided table.blocked table.unblocked guest.upserted",
                "restaurant.created restaurant.changed area.upserted area.retired table.changed table.retired",
                "combination.defined combination.retired turntimes.changed businessday.materialized",
                "businessday.overridden businessday.today.edited shift.published shift.cancelled assignment.changed",
                "staff.deactivated user.registered role.assigned role.revoked password.changed email.verified",
                "email.changed profile.changed",
                "session.opened session.moved session.closed session.bill_requested session.bill_request_withdrawn",
                "order.lines.added order.line.changed order.line.voided order.course.fired discount.applied",
                "discount.removed bill.opened bill.split bill.settled payment.taken payment.refunded receipt.issued receipt.reprinted",
            ).flatMap { it.split(" ") }

        assertEquals(emptyList(), published.filterNot { it in EventNarrator.phrased })
    }

    @Test
    fun `money coming off a bill says how much, off what and why`() {
        val payload = node("""{"kind":"PERCENT","value":"10","reason":"Hladno","itemName":"Pljeskavica"}""")

        assertEquals(
            "Marko Petrović: odobren popust 10% na Pljeskavica — Hladno",
            summarise("discount.applied", marko, payload),
        )
        assertEquals(
            "Marko Petrović: ukinut popust 10% na Pljeskavica",
            summarise("discount.removed", marko, payload),
        )
    }

    @Test
    fun `somebody taken off a table is not said to have been put on it`() {
        val payload = node("""{"staffDisplayName":"Ana","scopeType":"SECTION","removed":true}""")

        assertEquals("Marko Petrović: razduženje — Ana, reon", summarise("assignment.changed", marko, payload))
    }

    @Test
    fun `the same line is there in English, with English numbers`() {
        val payload = node("""{"itemNames":["Ćevapi"],"total":{"amountMinor":"136050","currency":"RSD"}}""")

        assertEquals("Marko Petrović: ordered Ćevapi — 1,360.50 RSD", EventNarrator.summarise("order.lines.added", marko, payload).english)
        assertEquals("System: made the schedule for —", EventNarrator.summarise("businessday.materialized", system, node("{}")).english)
    }
}
