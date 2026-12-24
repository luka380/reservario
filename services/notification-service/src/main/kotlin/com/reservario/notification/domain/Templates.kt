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
    SHIFT_CANCELLED,
    SYSTEM,
}

/** The languages there are texts in. */
enum class Language(
    val code: String,
) {
    SERBIAN("sr"),
    ENGLISH("en"),
    ;

    companion object {
        /** Serbian when nobody has said, English for a language there are no texts in. */
        fun of(code: String?): Language =
            when {
                code.isNullOrBlank() -> SERBIAN
                else -> entries.firstOrNull { it.code == code.lowercase().substringBefore('-') } ?: ENGLISH
            }
    }
}

/** What there is to say, before it is said in anybody's language. */
sealed interface Notice {
    val kind: NotificationKind
    val restaurantName: String
}

data class BookingNotice(
    override val kind: NotificationKind,
    val reservation: ReservationSummary,
    /** Why it was cancelled, in the words of whoever did it. */
    val reason: String? = null,
) : Notice {
    override val restaurantName: String get() = reservation.restaurantName
}

data class ReceiptNotice(
    override val restaurantName: String,
    val guestName: String,
    val receiptNumber: String,
    /** Already with its currency. */
    val total: String,
) : Notice {
    override val kind = NotificationKind.RECEIPT_ISSUED
}

data class ShiftNotice(
    override val kind: NotificationKind,
    override val restaurantName: String,
    val startsAt: Instant,
    val endsAt: Instant,
    val timezone: ZoneId,
) : Notice

data class RoleNotice(
    override val restaurantName: String,
    val roleKey: String,
    val granted: Boolean,
) : Notice {
    override val kind = NotificationKind.SYSTEM
}

data class ReservationSummary(
    val code: String,
    val guestName: String,
    val restaurantName: String,
    val seatingAt: Instant,
    val partySize: Int,
    val tableLabels: List<String>,
    val timezone: ZoneId = ZoneId.of("Europe/Belgrade"),
)

data class RenderedMessage(
    val title: String,
    val body: String,
    val html: String,
)

/**
 * What a person actually reads.
 *
 * In the restaurant's own timezone: a guest booking a table in Belgrade should be told 19:00,
 * whatever the server's clock or their browser thinks. Rendering happens once, when the
 * message is queued, so a template change never rewrites an email already sent.
 */
object Templates {
    /** [link] is the full address of the page the message is about, for the email's button. */
    fun render(
        notice: Notice,
        language: Language = Language.SERBIAN,
        link: String? = null,
    ): RenderedMessage {
        val (title, lines) =
            when (language) {
                Language.SERBIAN -> SerbianTexts.write(notice)
                Language.ENGLISH -> EnglishTexts.write(notice)
            }
        return RenderedMessage(title, lines.joinToString("\n"), html(language, title, lines, link))
    }

    private fun html(
        language: Language,
        title: String,
        lines: List<String>,
        link: String?,
    ): String =
        buildString {
            append("<html lang=\"").append(language.code).append("\"><body style=\"font-family:sans-serif;line-height:1.5\">")
            append("<h2>").append(escape(title)).append("</h2>")
            lines.forEach { append("<p>").append(escape(it)).append("</p>") }
            if (link != null) {
                val label = if (language == Language.SERBIAN) "Otvori u aplikaciji" else "Open in the app"
                append("<p><a href=\"")
                    .append(escape(link))
                    .append("\">")
                    .append(label)
                    .append("</a></p>")
            }
            append("</body></html>")
        }

    private fun escape(value: String): String =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
}

/** A title, and the lines under it. */
internal typealias Text = Pair<String, List<String>>

internal class LocalMoment(
    at: Instant,
    zone: ZoneId,
    language: Language,
    datePattern: String,
) {
    private val local = at.atZone(zone)
    val date: String = DateTimeFormatter.ofPattern(datePattern, Locale.forLanguageTag(language.code)).format(local)
    val time: String = DateTimeFormatter.ofPattern("HH:mm").format(local)
}
