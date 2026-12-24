package com.reservario.notification.domain

import java.time.Instant
import java.time.ZoneId

internal object EnglishTexts {
    fun write(notice: Notice): Text =
        when (notice) {
            is BookingNotice -> booking(notice.kind, notice.reservation, notice.reason)
            is ReceiptNotice ->
                "Receipt — ${notice.restaurantName}" to
                    listOf(
                        "Dear ${notice.guestName},",
                        "Thank you for visiting.",
                        "Receipt number: ${notice.receiptNumber}",
                        "Total: ${notice.total}",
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
        val greeting = "Dear ${reservation.guestName},"
        val guests = "Party: ${reservation.partySize} ${if (reservation.partySize == 1) "person" else "people"}"
        val tables = "Table: ${reservation.tableLabels.joinToString(" + ").ifBlank { "—" }}"
        val code = "Booking code: ${reservation.code}"
        val restaurant = "Restaurant: ${reservation.restaurantName}"
        return when (kind) {
            NotificationKind.RESERVATION_CONFIRMED ->
                "Booking confirmed — ${reservation.restaurantName}" to
                    listOf(
                        greeting,
                        "Your table is booked.",
                        restaurant,
                        "Date: ${at.date} at ${at.time}",
                        guests,
                        tables,
                        code,
                        "We look forward to seeing you.",
                    )
            NotificationKind.RESERVATION_REMINDER ->
                "Reminder — ${at.date} at ${at.time}, ${reservation.restaurantName}" to
                    listOf(
                        greeting,
                        "This is a reminder of your booking on ${at.date} at ${at.time}.",
                        restaurant,
                        guests,
                        code,
                        "If you cannot make it, please cancel the booking.",
                    )
            NotificationKind.RESERVATION_CANCELLED ->
                "Booking cancelled — ${reservation.restaurantName}" to
                    listOfNotNull(
                        greeting,
                        "Your booking ${reservation.code} for ${at.date} at ${at.time} has been cancelled.",
                        reason?.let { "Reason: $it" },
                        "We hope to see you another time.",
                    )
            NotificationKind.RESERVATION_MODIFIED ->
                "Booking changed — ${reservation.restaurantName}" to
                    listOf(
                        greeting,
                        "Your booking ${reservation.code} has been changed.",
                        "When: ${at.date} at ${at.time}",
                        guests,
                        tables,
                    )
            NotificationKind.TABLE_READY ->
                "Your table is ready — ${reservation.restaurantName}" to
                    listOf(greeting, "Your table is ready. Please come in.", tables, code)
            else -> error("not about a booking: $kind")
        }
    }

    private fun shift(notice: ShiftNotice): Text {
        val from = moment(notice.startsAt, notice.timezone)
        val to = moment(notice.endsAt, notice.timezone)
        val time = "${from.date}, ${from.time} to ${to.time}"
        return if (notice.kind == NotificationKind.SHIFT_CANCELLED) {
            "Shift cancelled — ${notice.restaurantName}" to listOf("Your shift on $time has been cancelled.")
        } else {
            "New shift — ${notice.restaurantName}" to listOf("You are working on $time.")
        }
    }

    private fun role(notice: RoleNotice): Text {
        val role = notice.roleKey.lowercase()
        return if (notice.granted) {
            "You have a new role — ${notice.restaurantName}" to listOf("You are now $role at ${notice.restaurantName}.")
        } else {
            "Role removed — ${notice.restaurantName}" to listOf("You are no longer $role at ${notice.restaurantName}.")
        }
    }

    private fun moment(
        at: Instant,
        zone: ZoneId,
    ) = LocalMoment(at, zone, Language.ENGLISH, "d MMMM yyyy")
}
