package com.reservario.timeline.domain

import tools.jackson.databind.JsonNode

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
            // ---- service at the table ----
            //
            // Half a timeline is not a timeline. Without these the evening read as
            // "Ana Jovanović — order.lines.added", which is a log line, not a history —
            // and history that only a developer can read defeats the point of keeping it.
            // The event type carries the change: ordering-service publishes `session.opened`,
            // `session.moved` and `session.closed`, not one `session.changed`.
            "session.opened" to { _, a, p ->
                "${a.label()} je otvorio račun za ${sessionTables(p)} — ${guests(p.path("session"))}"
            },
            "session.moved" to { _, a, p -> "${a.label()} je premestio goste na ${sessionTables(p)}" },
            "session.closed" to { _, a, p -> "${a.label()} je zatvorio sto ${sessionTables(p)}" },
            "order.lines.added" to { _, a, p ->
                "${a.label()} je poručio ${items(p)} — ${money(p.path("total"))}"
            },
            "order.line.voided" to { _, a, p ->
                "${a.label()} je stornirao ${text(p, "itemName", "stavku")} — ${text(p, "reason", "bez razloga")}" +
                    authorisedBy(p)
            },
            "order.course.fired" to { _, a, p -> "${a.label()} je poslao ${course(p)} u kuhinju" },
            "discount.applied" to { _, a, p ->
                "${a.label()} je odobrio popust ${discount(p)} — ${text(p, "reason", "bez razloga")}"
            },
            "payment.taken" to { _, a, p ->
                "${a.label()} je naplatio ${money(p.path("amount"))} — ${paymentMethod(p)}"
            },
            "receipt.issued" to { _, a, p ->
                "${a.label()} je izdao račun ${text(p, "receiptNumber", "")} na ${money(p.path("total"))}"
            },
        )

    private fun sessionTables(payload: JsonNode): String = labels(payload.path("session"), "tableLabels")

    /** The items ordered, as a person would list them. */
    private fun items(payload: JsonNode): String {
        val names = payload.path("itemNames").mapNotNull { it.asString().takeIf(String::isNotBlank) }
        return if (names.isEmpty()) "stavke" else names.joinToString(", ")
    }

    private fun guests(session: JsonNode): String {
        val count = session.path("guestCount").asInt(0)
        return if (count > 0) "$count ${peopleWord(count)}" else "gosti"
    }

    private fun course(payload: JsonNode): String {
        val number = payload.path("courseNo").asInt(0)
        return if (number > 0) "$number. sled" else "sled"
    }

    private fun discount(payload: JsonNode): String {
        val value = text(payload, "value", "")
        return if (text(payload, "kind", "") == "PERCENT") "$value%" else value
    }

    private fun authorisedBy(payload: JsonNode): String =
        text(payload, "authorisedBy", "").takeIf(String::isNotBlank)?.let { " (odobrio $it)" } ?: ""

    private fun paymentMethod(payload: JsonNode): String =
        when (text(payload, "method", "")) {
            "CASH" -> "gotovina"
            "CARD" -> "kartica"
            "VOUCHER" -> "vaučer"
            else -> "plaćanje"
        }

    /**
     * Money as it was recorded, in the currency it was recorded in.
     *
     * Formatted here rather than in the client because the sentence is written once and
     * stored: a receipt from two years ago must still say what it said then.
     */
    private fun money(node: JsonNode): String {
        val minor = node.path("amountMinor").asString("0").toLongOrNull() ?: 0L
        val currency = text(node, "currency", "RSD")
        val whole = minor / MINOR_UNITS
        val cents = (if (minor < 0) -minor else minor) % MINOR_UNITS
        // Serbian groups thousands with a dot and decimalises with a comma.
        val grouped =
            whole
                .toString()
                .reversed()
                .chunked(GROUP_SIZE)
                .joinToString(".")
                .reversed()
        return "$grouped,${cents.toString().padStart(CENT_DIGITS, '0')} $currency"
    }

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

    private const val MINOR_UNITS = 100L
    private const val GROUP_SIZE = 3
    private const val CENT_DIGITS = 2

    private fun tables(payload: JsonNode): String {
        val labels = reservation(payload).path("tableLabels").mapNotNull { it.asString().takeIf(String::isNotBlank) }
        return if (labels.isEmpty()) "bez stola" else labels.joinToString(" + ")
    }

    private fun labels(
        payload: JsonNode,
        field: String,
    ): String {
        val values = payload.path(field).mapNotNull { it.asString().takeIf(String::isNotBlank) }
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
    ): String = payload.path(field).asString("").ifBlank { fallback }
}
