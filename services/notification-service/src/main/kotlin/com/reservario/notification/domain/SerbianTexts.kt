package com.reservario.notification.domain

import java.time.Instant
import java.time.ZoneId

internal object SerbianTexts {
    fun write(notice: Notice): Text =
        when (notice) {
            is BookingNotice -> booking(notice.kind, notice.reservation, notice.reason)
            is ReceiptNotice ->
                "Račun — ${notice.restaurantName}" to
                    listOf(
                        "Poštovani/a ${notice.guestName},",
                        "Hvala na poseti.",
                        "Broj računa: ${notice.receiptNumber}",
                        "Ukupno: ${notice.total}",
                    )
            is ShiftNotice -> shift(notice)
            is RoleNotice -> role(notice)
        }

    private fun booking(
        kind: NotificationKind,
        reservation: ReservationSummary,
        reason: String?,
    ): Text {
        val at = moment(reservation.seatingAt, reservation.timezone)
        val greeting = "Poštovani/a ${reservation.guestName},"
        val guests = "Broj gostiju: ${reservation.partySize} ${peopleWord(reservation.partySize)}"
        val tables = "Sto: ${reservation.tableLabels.joinToString(" + ").ifBlank { "—" }}"
        val code = "Šifra rezervacije: ${reservation.code}"
        val restaurant = "Restoran: ${reservation.restaurantName}"
        return when (kind) {
            NotificationKind.RESERVATION_CONFIRMED ->
                "Rezervacija potvrđena — ${reservation.restaurantName}" to
                    listOf(
                        greeting,
                        "Vaša rezervacija je potvrđena.",
                        restaurant,
                        "Datum: ${at.date} u ${at.time}",
                        guests,
                        tables,
                        code,
                        "Radujemo se Vašem dolasku.",
                    )
            NotificationKind.RESERVATION_REMINDER ->
                "Podsetnik — ${at.date} u ${at.time}, ${reservation.restaurantName}" to
                    listOf(
                        greeting,
                        "Podsećamo Vas na rezervaciju ${at.date} u ${at.time}.",
                        restaurant,
                        guests,
                        code,
                        "Ako ste sprečeni, molimo Vas da otkažete rezervaciju.",
                    )
            NotificationKind.RESERVATION_CANCELLED ->
                "Rezervacija otkazana — ${reservation.restaurantName}" to
                    listOfNotNull(
                        greeting,
                        "Vaša rezervacija ${reservation.code} za ${at.date} u ${at.time} je otkazana.",
                        reason?.let { "Razlog: $it" },
                        "Nadamo se da ćemo Vas ugostiti nekom drugom prilikom.",
                    )
            NotificationKind.RESERVATION_MODIFIED ->
                "Rezervacija izmenjena — ${reservation.restaurantName}" to
                    listOf(
                        greeting,
                        "Vaša rezervacija ${reservation.code} je izmenjena.",
                        "Termin: ${at.date} u ${at.time}",
                        guests,
                        tables,
                    )
            NotificationKind.TABLE_READY ->
                "Vaš sto je spreman — ${reservation.restaurantName}" to
                    listOf(greeting, "Vaš sto je spreman. Čekamo Vas.", tables, code)
            else -> error("not about a booking: $kind")
        }
    }

    private fun shift(notice: ShiftNotice): Text {
        val from = moment(notice.startsAt, notice.timezone)
        val to = moment(notice.endsAt, notice.timezone)
        val time = "${from.date} od ${from.time} do ${to.time}"
        return if (notice.kind == NotificationKind.SHIFT_CANCELLED) {
            "Smena otkazana — ${notice.restaurantName}" to listOf("Vaša smena $time je otkazana.")
        } else {
            "Nova smena — ${notice.restaurantName}" to listOf("Radite $time.")
        }
    }

    private fun role(notice: RoleNotice): Text {
        val role = ROLES[notice.roleKey] ?: notice.roleKey
        return if (notice.granted) {
            "Dobili ste ulogu — ${notice.restaurantName}" to listOf("Vaša uloga u restoranu ${notice.restaurantName}: $role.")
        } else {
            "Uloga ukinuta — ${notice.restaurantName}" to
                listOf("U restoranu ${notice.restaurantName} više nemate ulogu: $role.")
        }
    }

    private fun moment(
        at: Instant,
        zone: ZoneId,
    ) = LocalMoment(at, zone, Language.SERBIAN, "dd.MM.yyyy.")

    /** Serbian counts by the last digit: 21 osoba, 22 osobe, but 12 osoba. */
    private fun peopleWord(size: Int): String = if (size % TEN in FEW && size % HUNDRED !in TEENS) "osobe" else "osoba"

    private const val TEN = 10
    private const val HUNDRED = 100
    private val FEW = 2..4
    private val TEENS = 12..14

    private val ROLES =
        mapOf(
            "OWNER" to "vlasnik",
            "MANAGER" to "menadžer",
            "HOST" to "domaćin",
            "SERVER" to "konobar",
            "BARTENDER" to "šanker",
        )
}
