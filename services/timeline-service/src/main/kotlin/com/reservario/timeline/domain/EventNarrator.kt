package com.reservario.timeline.domain

import tools.jackson.databind.JsonNode

/** One line of history, in the languages the app has. */
data class Sentence(
    val serbian: String,
    val english: String,
)

private typealias Phrase = (Facts) -> String

/**
 * Turns an event into a line a person can read.
 *
 * Written once, when the event arrives, and stored: an entry from last year should not change
 * its wording because this year's code renders it differently. That is also why the sentence
 * is built from the event's own snapshot rather than by looking anything up — the table it
 * names may since have been retired, and the server may have left.
 *
 * Who did it comes first and what was done after a colon, so that Serbian does not have to
 * guess whether Ana or Marko is a he.
 */
object EventNarrator {
    fun summarise(
        eventType: String,
        actor: Actor,
        payload: JsonNode,
    ): Sentence {
        val phrases = PHRASES[eventType]
        val serbian = Facts(payload, SerbianWords, actor.displayName)
        val english = Facts(payload, EnglishWords, actor.displayName)
        return Sentence(
            serbian = "${actor.displayName.ifBlank { "Sistem" }}: ${phrases?.first?.invoke(serbian) ?: eventType}",
            english = "${actor.displayName.ifBlank { "System" }}: ${phrases?.second?.invoke(english) ?: eventType}",
        )
    }

    /** Every event type there is a sentence for. */
    internal val phrased: Set<String> get() = PHRASES.keys

    /**
     * One entry per event type: Serbian, then English.
     *
     * A table rather than a chain of branches: the wording for an event should be findable by
     * searching for its type, and adding one should not make the others harder to read.
     */
    private val PHRASES: Map<String, Pair<Phrase, Phrase>> by lazy { reservations + restaurant + people + service + money }

    private infix fun Phrase.or(english: Phrase): Pair<Phrase, Phrase> = this to english

    private fun sr(phrase: Phrase): Phrase = phrase

    private val reservations =
        mapOf(
            "reservation.confirmed" to
                (
                    sr { "potvrđena rezervacija ${it.booking} — ${it.guest}, ${it.party}, ${it.bookedTables}" } or
                        { "confirmed booking ${it.booking} — ${it.guest}, ${it.party}, ${it.bookedTables}" }
                ),
            "reservation.modified" to
                (
                    sr { "izmenjena rezervacija ${it.booking} — ${it.party}, ${it.bookedTables}" } or
                        { "changed booking ${it.booking} — ${it.party}, ${it.bookedTables}" }
                ),
            "reservation.cancelled" to
                (sr { "otkazana rezervacija ${it.booking} — ${it.guest}" } or { "cancelled booking ${it.booking} — ${it.guest}" }),
            "reservation.seated" to
                (
                    sr { "gosti smešteni za ${it.bookedTables} — rezervacija ${it.booking}" } or
                        { "seated the party at ${it.bookedTables} — booking ${it.booking}" }
                ),
            "reservation.completed" to
                (
                    sr { "završena poseta ${it.booking} — ${it.bookedTables}" } or
                        { "finished the visit ${it.booking} — ${it.bookedTables}" }
                ),
            "reservation.no_show" to
                (
                    sr { "gosti se nisu pojavili — rezervacija ${it.booking}, ${it.guest}" } or
                        { "marked as a no-show — booking ${it.booking}, ${it.guest}" }
                ),
            "reservation.reinstated" to
                (
                    sr { "vraćena rezervacija ${it.booking} — ${it.guest}, ${it.bookedTables}" } or
                        { "brought back booking ${it.booking} — ${it.guest}, ${it.bookedTables}" }
                ),
            "reservation.table_ready" to
                (
                    sr { "gostima javljeno da je sto spreman — rezervacija ${it.booking}, ${it.guest}" } or
                        { "told the guests their table is ready — booking ${it.booking}, ${it.guest}" }
                ),
            "reservation.tables.assigned" to
                (
                    sr { "promena stola: ${it.labels("previousLabels")} → ${it.labels("newLabels")}" } or
                        { "changed tables: ${it.labels("previousLabels")} → ${it.labels("newLabels")}" }
                ),
            "tables.merged" to
                (
                    sr { "spojeni stolovi ${it.labels("newLabels")} (ranije ${it.labels("previousLabels")})" } or
                        { "joined tables ${it.labels("newLabels")} (was ${it.labels("previousLabels")})" }
                ),
            "table.divided" to
                (sr { "podeljen sto — sada ${it.labels("newLabels")}" } or { "divided the table — now ${it.labels("newLabels")}" }),
            "table.blocked" to
                (
                    sr { "zatvoren sto ${it.labels("tableLabels")} — ${it.reason}" } or
                        { "closed table ${it.labels("tableLabels")} — ${it.reason}" }
                ),
            "table.unblocked" to
                (sr { "ponovo otvoren sto ${it.labels("tableLabels")}" } or { "reopened table ${it.labels("tableLabels")}" }),
            "guest.upserted" to
                (
                    sr { "izmenjeni podaci gosta ${it.text("fullName", "guest")}" } or
                        { "changed the details of guest ${it.text("fullName", "guest")}" }
                ),
        )

    private val restaurant =
        mapOf(
            "restaurant.created" to (sr { "otvoren restoran ${it.text("name")}" } or { "opened the restaurant ${it.text("name")}" }),
            "restaurant.changed" to (sr { "izmenjeni podaci restorana" } or { "changed the restaurant's details" }),
            "area.upserted" to (sr { "izmenjen prostor ${it.text("name", "area")}" } or { "changed area ${it.text("name", "area")}" }),
            "area.retired" to
                (sr { "prostor ${it.text("name", "area")} više se ne koristi" } or { "retired area ${it.text("name", "area")}" }),
            "table.changed" to (sr { "izmenjen sto ${it.text("label", "table")}" } or { "changed table ${it.text("label", "table")}" }),
            "table.retired" to (sr { "sto ${it.text("tableLabel")} više se ne koristi" } or { "retired table ${it.text("tableLabel")}" }),
            "combination.defined" to
                (
                    sr { "određeno spajanje stolova ${it.text("label", "combination")}" } or
                        { "set up the combination ${it.text("label", "combination")}" }
                ),
            "combination.retired" to
                (
                    sr { "ukinuto spajanje stolova ${it.text("label", "combination")}" } or
                        { "removed the combination ${it.text("label", "combination")}" }
                ),
            "turntimes.changed" to
                (sr { "izmenjeno predviđeno trajanje posete" } or { "changed how long visits are expected to last" }),
            "businessday.materialized" to (sr { "napravljen raspored za ${it.day}" } or { "made the schedule for ${it.day}" }),
            "businessday.overridden" to (sr { "izmenjen raspored za ${it.day}" } or { "changed the schedule for ${it.day}" }),
            "businessday.today.edited" to (sr { "izmenjen današnji raspored" } or { "changed today's schedule" }),
        )

    private val people =
        mapOf(
            "shift.published" to (sr { "objavljene smene" } or { "published the shifts" }),
            "shift.cancelled" to
                (
                    sr { "otkazana smena — ${it.text("staffDisplayName", "shift")}" } or
                        { "cancelled a shift — ${it.text("staffDisplayName", "shift")}" }
                ),
            "assignment.changed" to
                (
                    sr { "${if (it.flag("removed")) "razduženje" else "zaduženje"} — ${it.text("staffDisplayName")}, ${it.scope}" } or
                        { "${if (it.flag("removed")) "relieved" else "assigned"} ${it.text("staffDisplayName")} — ${it.scope}" }
                ),
            "staff.deactivated" to
                (sr { "${it.text("displayName")} više ne radi ovde" } or { "${it.text("displayName")} no longer works here" }),
            "user.registered" to (sr { "nov nalog — ${it.text("displayName")}" } or { "new account — ${it.text("displayName")}" }),
            "role.assigned" to
                (
                    sr { "dodeljena uloga ${it.role} — ${it.text("userDisplayName")}" } or
                        { "gave the role ${it.role} to ${it.text("userDisplayName")}" }
                ),
            "role.revoked" to
                (
                    sr { "oduzeta uloga ${it.role} — ${it.text("userDisplayName")}" } or
                        { "took the role ${it.role} from ${it.text("userDisplayName")}" }
                ),
            "password.changed" to (sr { "promenjena lozinka" } or { "changed the password" }),
            "email.verified" to (sr { "potvrđena email adresa" } or { "confirmed the email address" }),
            "email.changed" to (sr { "nalog prešao na drugu email adresu" } or { "moved the account to another email address" }),
            "profile.changed" to (sr { "izmenjeni sopstveni podaci" } or { "changed their own details" }),
        )

    /** The event type carries the change: ordering-service publishes `session.opened`, not `session.changed`. */
    private val service =
        mapOf(
            "session.opened" to
                (sr { "otvoren sto ${it.sessionTables} — ${it.seated}" } or { "opened table ${it.sessionTables} — ${it.seated}" }),
            "session.moved" to
                (sr { "gosti premešteni za sto ${it.sessionTables}" } or { "moved the party to table ${it.sessionTables}" }),
            "session.closed" to (sr { "zatvoren sto ${it.sessionTables}" } or { "closed table ${it.sessionTables}" }),
            "session.bill_requested" to
                (sr { "sto ${it.sessionTables} traži račun" } or { "table ${it.sessionTables} asked for the bill" }),
            "session.bill_request_withdrawn" to
                (sr { "sto ${it.sessionTables} ipak ne traži račun" } or { "table ${it.sessionTables} is staying a little longer" }),
            "order.lines.added" to
                (sr { "poručeno ${it.items} — ${it.money("total")}" } or { "ordered ${it.items} — ${it.money("total")}" }),
            "order.line.changed" to
                (
                    sr { "promenjena količina — ${it.text("itemName")}: ${it.text("previousQuantity")} → ${it.text("quantity")}" } or
                        { "changed the quantity — ${it.text("itemName")}: ${it.text("previousQuantity")} → ${it.text("quantity")}" }
                ),
            "order.line.voided" to
                (
                    sr { "stornirano ${it.text("itemName")} — ${it.reason}${it.approval}" } or
                        { "voided ${it.text("itemName")} — ${it.reason}${it.approval}" }
                ),
            "order.course.fired" to
                (sr { "u kuhinju poslata ${it.number("courseNo")}. tura" } or { "sent course ${it.number("courseNo")} to the kitchen" }),
        )

    private val money =
        mapOf(
            "discount.applied" to
                (
                    sr { "odobren popust ${it.discount}${it.onItem} — ${it.reason}" } or
                        { "gave a discount of ${it.discount}${it.onItem} — ${it.reason}" }
                ),
            "discount.removed" to
                (sr { "ukinut popust ${it.discount}${it.onItem}" } or { "removed the discount of ${it.discount}${it.onItem}" }),
            "bill.opened" to (sr { "otvoren račun br. ${it.number("billNo")}" } or { "opened bill no. ${it.number("billNo")}" }),
            "bill.split" to
                (
                    sr { if (it.number("ways") == 1) "računi spojeni u jedan" else "račun podeljen na ${it.number("ways")}" } or
                        { if (it.number("ways") == 1) "put the bills back together" else "split the bill ${it.number("ways")} ways" }
                ),
            "bill.settled" to
                (
                    sr { "plaćen račun br. ${it.number("billNo")} — ${it.money("total")}" } or
                        { "bill no. ${it.number("billNo")} is paid — ${it.money("total")}" }
                ),
            "payment.taken" to
                (sr { "naplaćeno ${it.money("amount")} — ${it.method}" } or { "took ${it.money("amount")} — ${it.method}" }),
            "payment.refunded" to
                (
                    sr { "vraćeno gostu ${it.money("amount")} — ${it.method}, ${it.reason}" } or
                        { "refunded ${it.money("amount")} — ${it.method}, ${it.reason}" }
                ),
            "receipt.issued" to
                (
                    sr { "izdat račun ${it.text("receiptNumber")} na ${it.money("total")}" } or
                        { "issued receipt ${it.text("receiptNumber")} for ${it.money("total")}" }
                ),
            "receipt.reprinted" to
                (
                    sr { "ponovo odštampan račun ${it.text("receiptNumber")}" } or
                        { "printed receipt ${it.text("receiptNumber")} again" }
                ),
        )
}
