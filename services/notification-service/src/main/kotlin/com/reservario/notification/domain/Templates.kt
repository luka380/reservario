package com.reservario.notification.domain

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class NotificationKind {
    RESERVATION_CONFIRMED,
    RESERVATION_REMINDER,
    RESERVATION_CANCELLED,
    RESERVATION_MODIFIED,
    TABLE_READY,
    RECEIPT_ISSUED,
    SHIFT_PUBLISHED,
    SYSTEM,
}

data class ReservationSummary(
    val code: String,
    val guestName: String,
    val restaurantName: String,
    val seatingAt: Instant,
    val partySize: Int,
    val tableLabels: List<String>,
    val timezone: String = "Europe/Belgrade",
)

data class RenderedMessage(
    val title: String,
    val body: String,
    val html: String,
)

/**
 * What a guest actually reads.
 *
 * Serbian, in the restaurant's own timezone: a guest booking a table in Belgrade should be
 * told 19:00, whatever the server's clock or their browser thinks. Rendering happens once,
 * when the message is queued, so a template change never rewrites an email already sent.
 */
object Templates {
    private val DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy.", Locale.forLanguageTag("sr"))
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.forLanguageTag("sr"))

    private data class Rendered(
        val date: String,
        val time: String,
        val guests: String,
        val tables: String,
    )

    fun render(
        kind: NotificationKind,
        reservation: ReservationSummary,
    ): RenderedMessage {
        val local = reservation.seatingAt.atZone(ZoneId.of(reservation.timezone))
        val parts =
            Rendered(
                date = DATE.format(local),
                time = TIME.format(local),
                guests = "${reservation.partySize} ${peopleWord(reservation.partySize)}",
                tables = reservation.tableLabels.joinToString(" + ").ifBlank { "—" },
            )
        return when (kind) {
            NotificationKind.RESERVATION_CONFIRMED, NotificationKind.RESERVATION_REMINDER,
            NotificationKind.RESERVATION_CANCELLED, NotificationKind.RESERVATION_MODIFIED,
            -> reservationMessage(kind, reservation, parts)
            else -> otherMessage(kind, reservation, parts)
        }
    }

    private fun reservationMessage(
        kind: NotificationKind,
        reservation: ReservationSummary,
        parts: Rendered,
    ): RenderedMessage {
        val date = parts.date
        val time = parts.time
        val guests = parts.guests
        val tables = parts.tables
        return when (kind) {
            NotificationKind.RESERVATION_CONFIRMED ->
                message(
                    title = "Rezervacija potvrđena — ${reservation.restaurantName}",
                    lines =
                        listOf(
                            "Poštovani/a ${reservation.guestName},",
                            "Vaša rezervacija je potvrđena.",
                            "Restoran: ${reservation.restaurantName}",
                            "Datum: $date u $time",
                            "Broj gostiju: $guests",
                            "Sto: $tables",
                            "Šifra rezervacije: ${reservation.code}",
                            "Radujemo se Vašem dolasku.",
                        ),
                )

            NotificationKind.RESERVATION_REMINDER ->
                message(
                    title = "Podsetnik — danas u $time, ${reservation.restaurantName}",
                    lines =
                        listOf(
                            "Poštovani/a ${reservation.guestName},",
                            "Podsećamo Vas na rezervaciju danas u $time.",
                            "Restoran: ${reservation.restaurantName}",
                            "Broj gostiju: $guests",
                            "Šifra rezervacije: ${reservation.code}",
                            "Ako ste sprečeni, molimo Vas da otkažete rezervaciju.",
                        ),
                )

            NotificationKind.RESERVATION_CANCELLED ->
                message(
                    title = "Rezervacija otkazana — ${reservation.restaurantName}",
                    lines =
                        listOf(
                            "Poštovani/a ${reservation.guestName},",
                            "Vaša rezervacija ${reservation.code} za $date u $time je otkazana.",
                            "Nadamo se da ćemo Vas ugostiti nekom drugom prilikom.",
                        ),
                )

            NotificationKind.RESERVATION_MODIFIED ->
                message(
                    title = "Rezervacija izmenjena — ${reservation.restaurantName}",
                    lines =
                        listOf(
                            "Poštovani/a ${reservation.guestName},",
                            "Vaša rezervacija ${reservation.code} je izmenjena.",
                            "Novi termin: $date u $time",
                            "Broj gostiju: $guests",
                            "Sto: $tables",
                        ),
                )

            else -> error("not a reservation message: $kind")
        }
    }

    private fun otherMessage(
        kind: NotificationKind,
        reservation: ReservationSummary,
        parts: Rendered,
    ): RenderedMessage {
        val date = parts.date
        val tables = parts.tables
        return when (kind) {
            NotificationKind.TABLE_READY ->
                message(
                    title = "Vaš sto je spreman",
                    lines = listOf("Poštovani/a ${reservation.guestName},", "Vaš sto $tables je spreman."),
                )

            NotificationKind.RECEIPT_ISSUED ->
                message(
                    title = "Račun — ${reservation.restaurantName}",
                    lines = listOf("Poštovani/a ${reservation.guestName},", "Hvala na poseti. Račun je u prilogu."),
                )

            NotificationKind.SHIFT_PUBLISHED ->
                message(
                    title = "Raspored smena je objavljen",
                    lines = listOf("Raspored smena za $date je objavljen."),
                )

            else ->
                message(title = reservation.restaurantName, lines = listOf(reservation.code))
        }
    }

    /** Serbian counts: 1 osoba, 2–4 osobe, 5 and above osoba. */
    private fun peopleWord(size: Int): String = if (size in FEW_RANGE) "osobe" else "osoba"

    private val FEW_RANGE = 2..4

    private fun message(
        title: String,
        lines: List<String>,
    ): RenderedMessage =
        RenderedMessage(
            title = title,
            body = lines.joinToString("\n"),
            html =
                buildString {
                    append("<html lang=\"sr\"><body style=\"font-family:sans-serif;line-height:1.5\">")
                    append("<h2>").append(escape(title)).append("</h2>")
                    lines.forEach { append("<p>").append(escape(it)).append("</p>") }
                    append("</body></html>")
                },
        )

    private fun escape(value: String): String =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
}
