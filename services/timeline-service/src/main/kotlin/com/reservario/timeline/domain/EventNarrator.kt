package com.reservario.timeline.domain

import com.fasterxml.jackson.databind.JsonNode

/**
 * Turns an event into a line a person can read.
 *
 * Written once, when the event arrives, and stored: an entry from last year should not change
 * its wording because this year's code renders it differently. That is also why the sentence
 * is built from the event's own snapshot rather than by looking anything up — the table it
 * names may since have been retired, and the server may have left.
 */
object EventNarrator {
    fun summarise(
        eventType: String,
        actor: Actor,
        payload: JsonNode,
    ): String {
        val who = actor.label()
        return when (eventType) {
            // ---- reservations ----
            "reservation.confirmed" ->
                "$who je potvrdio rezervaciju ${code(payload)} — ${guest(payload)}, ${party(payload)}, ${tables(payload)}"
            "reservation.modified" ->
                "$who je izmenio rezervaciju ${code(payload)} — ${party(payload)}, ${tables(payload)}"
            "reservation.cancelled" ->
                "$who je otkazao rezervaciju ${code(payload)} — ${guest(payload)}"
            "reservation.seated" ->
                "$who je smestio goste za ${tables(payload)} — rezervacija ${code(payload)}"
            "reservation.completed" ->
                "$who je zatvorio rezervaciju ${code(payload)} — ${tables(payload)}"
            "reservation.no_show" ->
                "Gost se nije pojavio — rezervacija ${code(payload)}, ${guest(payload)}"
            "tables.merged" ->
                "$who je spojio stolove ${labels(payload, "newLabels")} (ranije ${labels(payload, "previousLabels")})"
            "table.divided" ->
                "$who je podelio sto — sada ${labels(payload, "newLabels")}"
            "reservation.tables.assigned" ->
                "$who je promenio stolove sa ${labels(payload, "previousLabels")} na ${labels(payload, "newLabels")}"
            "table.blocked" ->
                "$who je zatvorio ${labels(payload, "tableLabels")} — ${text(payload, "reason", "bez razloga")}"

            // ---- floor plan and schedule ----
            "restaurant.changed" -> "$who je izmenio podatke restorana"
            "area.upserted" -> "$who je izmenio prostor ${text(payload.path("area"), "name", "")}"
            "table.changed" -> "$who je izmenio sto ${text(payload.path("table"), "label", "")}"
            "table.retired" -> "$who je povukao sto ${text(payload, "tableLabel", "")} iz upotrebe"
            "combination.defined" ->
                "$who je definisao spajanje ${text(payload.path("combination"), "label", "")}"
            "turntimes.changed" -> "$who je izmenio trajanje obroka"
            "businessday.materialized" -> "Raspored je generisan za ${date(payload)}"
            "businessday.overridden" -> "$who je promenio raspored za ${date(payload)}"
            "businessday.today.edited" -> "$who je izmenio današnji raspored"
            "shift.published" -> "$who je objavio smene"
            "assignment.changed" ->
                "$who je zadužio ${text(payload, "staffDisplayName", "konobara")} za ${text(payload, "scopeType", "")}"

            // ---- identity ----
            "user.registered" -> "Novi nalog: ${text(payload, "displayName", "")}"
            "role.assigned" ->
                "$who je dodelio ulogu ${text(payload, "roleKey", "")} korisniku ${text(payload, "userDisplayName", "")}"
            "role.revoked" ->
                "$who je oduzeo ulogu ${text(payload, "roleKey", "")} korisniku ${text(payload, "userDisplayName", "")}"

            "guest.upserted" -> "$who je izmenio podatke gosta ${text(payload.path("guest"), "fullName", "")}"

            // An event this build has no wording for is still worth recording; the payload is
            // there, and a reader can see what happened even if the sentence is plain.
            else -> "$who — $eventType"
        }
    }

    private fun reservation(payload: JsonNode): JsonNode = if (payload.has("reservation")) payload.path("reservation") else payload

    private fun code(payload: JsonNode): String = text(reservation(payload), "code", "")

    private fun guest(payload: JsonNode): String = text(reservation(payload), "contactName", "gost")

    private fun party(payload: JsonNode): String {
        val size = reservation(payload).path("partySize").asInt(0)
        return if (size > 0) "$size ${peopleWord(size)}" else "gosti"
    }

    /** Serbian counts: 1 osoba, 2-4 osobe, 5+ osoba. */
    private fun peopleWord(size: Int): String =
        when {
            size == 1 -> "osoba"
            size in 2..4 -> "osobe"
            else -> "osoba"
        }

    private fun tables(payload: JsonNode): String {
        val labels = reservation(payload).path("tableLabels").mapNotNull { it.asText().takeIf(String::isNotBlank) }
        return if (labels.isEmpty()) "bez stola" else labels.joinToString(" + ")
    }

    private fun labels(
        payload: JsonNode,
        field: String,
    ): String {
        val values = payload.path(field).mapNotNull { it.asText().takeIf(String::isNotBlank) }
        return if (values.isEmpty()) "—" else values.joinToString(" + ")
    }

    private fun date(payload: JsonNode): String {
        val day = payload.path("day").path("date")
        if (day.isMissingNode) return "—"
        return "%02d.%02d.%d.".format(day.path("day").asInt(), day.path("month").asInt(), day.path("year").asInt())
    }

    private fun text(
        payload: JsonNode,
        field: String,
        fallback: String,
    ): String = payload.path(field).asText("").ifBlank { fallback }
}
