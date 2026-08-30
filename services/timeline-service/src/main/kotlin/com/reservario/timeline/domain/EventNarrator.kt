package com.reservario.timeline.domain

import com.fasterxml.jackson.databind.JsonNode

private typealias Render = (String, Actor, JsonNode) -> String

/**
 * Turns an event into a line a person can read.
 *
 * Written once, when the event arrives, and stored: an entry from last year should not change
 * its wording because this year's code renders it differently. That is also why the sentence
 * is built from the event's own snapshot rather than by looking anything up — the table it
 * names may since have been retired, and the server may have left.
 */
object EventNarrator {
    /**
     * One entry per event type this build knows how to phrase.
     *
     * A table rather than a chain of branches: the wording for an event should be findable by
     * searching for its type, and adding one should not make the others harder to read.
     */
    private val RENDERERS: Map<String, Render> by lazy { buildRenderers() }

    private val DEFAULT: Render = { type, actor, _ -> "${actor.label()} — $type" }

    @Suppress("LongMethod")
    private fun buildRenderers(): Map<String, Render> =
        mapOf(
            // ---- reservations ----
            "reservation.confirmed" to { _, a, p ->
                "${a.label()} je potvrdio rezervaciju ${code(p)} — ${guest(p)}, ${party(p)}, ${tables(p)}"
            },
            "reservation.modified" to { _, a, p ->
                "${a.label()} je izmenio rezervaciju ${code(p)} — ${party(p)}, ${tables(p)}"
            },
            "reservation.cancelled" to { _, a, p -> "${a.label()} je otkazao rezervaciju ${code(p)} — ${guest(p)}" },
            "reservation.seated" to { _, a, p ->
                "${a.label()} je smestio goste za ${tables(p)} — rezervacija ${code(p)}"
            },
            "reservation.completed" to { _, a, p -> "${a.label()} je zatvorio rezervaciju ${code(p)} — ${tables(p)}" },
            "reservation.no_show" to { _, _, p -> "Gost se nije pojavio — rezervacija ${code(p)}, ${guest(p)}" },
            "tables.merged" to { _, a, p ->
                "${a.label()} je spojio stolove ${labels(p, "newLabels")} (ranije ${labels(p, "previousLabels")})"
            },
            "table.divided" to { _, a, p -> "${a.label()} je podelio sto — sada ${labels(p, "newLabels")}" },
            "reservation.tables.assigned" to { _, a, p ->
                "${a.label()} je promenio stolove sa ${labels(p, "previousLabels")} na ${labels(p, "newLabels")}"
            },
            "table.blocked" to { _, a, p ->
                "${a.label()} je zatvorio ${labels(p, "tableLabels")} — ${text(p, "reason", "bez razloga")}"
            },
            // ---- floor plan and schedule ----
            "restaurant.changed" to { _, a, _ -> "${a.label()} je izmenio podatke restorana" },
            "area.upserted" to { _, a, p -> "${a.label()} je izmenio prostor ${text(p.path("area"), "name", "")}" },
            "table.changed" to { _, a, p -> "${a.label()} je izmenio sto ${text(p.path("table"), "label", "")}" },
            "table.retired" to { _, a, p -> "${a.label()} je povukao sto ${text(p, "tableLabel", "")} iz upotrebe" },
            "combination.defined" to { _, a, p ->
                "${a.label()} je definisao spajanje ${text(p.path("combination"), "label", "")}"
            },
            "turntimes.changed" to { _, a, _ -> "${a.label()} je izmenio trajanje obroka" },
            "businessday.materialized" to { _, _, p -> "Raspored je generisan za ${date(p)}" },
            "businessday.overridden" to { _, a, p -> "${a.label()} je promenio raspored za ${date(p)}" },
            "businessday.today.edited" to { _, a, _ -> "${a.label()} je izmenio današnji raspored" },
            "shift.published" to { _, a, _ -> "${a.label()} je objavio smene" },
            "assignment.changed" to { _, a, p ->
                "${a.label()} je zadužio ${text(p, "staffDisplayName", "konobara")} za ${text(p, "scopeType", "")}"
            },
            // ---- identity ----
            "user.registered" to { _, _, p -> "Novi nalog: ${text(p, "displayName", "")}" },
            "role.assigned" to { _, a, p ->
                "${a.label()} je dodelio ulogu ${text(p, "roleKey", "")} korisniku ${text(p, "userDisplayName", "")}"
            },
            "role.revoked" to { _, a, p ->
                "${a.label()} je oduzeo ulogu ${text(p, "roleKey", "")} korisniku ${text(p, "userDisplayName", "")}"
            },
            "guest.upserted" to { _, a, p ->
                "${a.label()} je izmenio podatke gosta ${text(p.path("guest"), "fullName", "")}"
            },
        )

    fun summarise(
        eventType: String,
        actor: Actor,
        payload: JsonNode,
    ): String {
        val render = RENDERERS[eventType] ?: DEFAULT
        return render(eventType, actor, payload)
    }

    private fun reservation(payload: JsonNode): JsonNode = if (payload.has("reservation")) payload.path("reservation") else payload

    private fun code(payload: JsonNode): String = text(reservation(payload), "code", "")

    private fun guest(payload: JsonNode): String = text(reservation(payload), "contactName", "gost")

    private fun party(payload: JsonNode): String {
        val size = reservation(payload).path("partySize").asInt(0)
        return if (size > 0) "$size ${peopleWord(size)}" else "gosti"
    }

    /** Serbian counts: 1 osoba, 2-4 osobe, 5+ osoba. */
    private val FEW = 2..4

    private fun peopleWord(size: Int): String = if (size in FEW) "osobe" else "osoba"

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
