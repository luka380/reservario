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
