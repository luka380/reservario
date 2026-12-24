package com.reservario.reservation.domain

import com.reservario.platform.core.error.DomainError
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class ReservationStatus {
    REQUESTED,
    CONFIRMED,
    SEATED,
    COMPLETED,
    CANCELLED,
    NO_SHOW,
    ;

    /** As it is said to a person. */
    val label: String
        get() =
            when (this) {
                REQUESTED -> "na čekanju"
                CONFIRMED -> "potvrđena"
                SEATED -> "u toku"
                COMPLETED -> "završena"
                CANCELLED -> "otkazana"
                NO_SHOW -> "označena kao nedolazak"
            }

    val isOpen: Boolean get() = this == REQUESTED || this == CONFIRMED || this == SEATED

    /**
     * The lifecycle, stated once.
     *
     * Keeping it here rather than scattering `if (status == ...)` through the service means a
     * new state cannot be added without deciding what may follow it.
     */
    fun canTransitionTo(next: ReservationStatus): Boolean =
        when (this) {
            REQUESTED -> next in setOf(CONFIRMED, CANCELLED, SEATED, NO_SHOW)
            CONFIRMED -> next in setOf(SEATED, CANCELLED, NO_SHOW)
            SEATED -> next in setOf(COMPLETED, CANCELLED)
            // They came after all, or somebody pressed the wrong button.
            NO_SHOW -> next == CONFIRMED
            COMPLETED, CANCELLED -> false
        }

    fun require(next: ReservationStatus) {
        if (!canTransitionTo(next)) {
            throw DomainError.Conflict("Rezervacija je $label")
        }
    }
}

data class Guest(
    val id: UUID,
    val userId: UUID? = null,
    val fullName: String,
    val phone: String? = null,
    val email: String? = null,
    val tags: List<String> = emptyList(),
    val note: String? = null,
    val visitsCount: Int = 0,
    val noShowCount: Int = 0,
)

data class ReservationTable(
    val unitId: UUID,
    val tableLabel: String,
    val unitLabel: String,
) {
    fun label(): String = if (unitLabel == "whole") tableLabel else "$tableLabel/$unitLabel"
}

data class Reservation(
    val id: UUID,
    val restaurantId: UUID,
    val code: String,
    val businessDate: LocalDate,
    val seatingAt: Instant,
    val endsAt: Instant,
    val partySize: Int,
    val turnMinutes: Int,
    val status: ReservationStatus,
    val source: String,
    val guestId: UUID? = null,
    val contactName: String,
    val contactPhone: String? = null,
    val contactEmail: String? = null,
    val occasion: String? = null,
    val guestNote: String? = null,
    val staffNote: String? = null,
    val tables: List<ReservationTable> = emptyList(),
    val version: Int = 0,
    val language: String = "sr",
    /** When the guest was told that their table is ready. */
    val tableReadyAt: Instant? = null,
    val cancelReason: String? = null,
    val seatedAt: Instant? = null,
    /**
     * Until when nobody else can have their tables. Not [endsAt] once they have sat down: a party
     * comes early, stays on, or is moved to a table the next one needs.
     */
    val heldUntil: Instant? = null,
) {
    /**
     * Whether [contact] is this booking's email, or enough of its phone number.
     *
     * People write the same number with and without the country code, so numbers are compared
     * from the end. Four digits is what a guest can be asked for without it being a chore.
     */
    fun isContactedBy(contact: String): Boolean {
        val given = contact.trim()
        if ('@' in given) return contactEmail?.trim().equals(given, ignoreCase = true)
        val digits = given.filter(Char::isDigit).takeLast(COMPARED_DIGITS)
        val phone = contactPhone.orEmpty().filter(Char::isDigit)
        return digits.length >= MIN_DIGITS && phone.endsWith(digits)
    }

    private companion object {
        const val MIN_DIGITS = 4
        const val COMPARED_DIGITS = 8
    }
}

/**
 * Human-readable booking references.
 *
 * Guests read these out over the phone, so the alphabet leaves out characters that are heard
 * or written wrongly: no O against 0, no I or 1, no S against 5.
 */
object ReservationCode {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRTUVWXY2346789"
    private const val LENGTH = 5
    private val random = SecureRandom()

    /** The code as it is stored, however it was typed; null when it cannot be one. */
    fun normalise(typed: String): String? {
        val letters =
            typed
                .trim()
                .uppercase()
                .removePrefix("RSV")
                .trimStart('-', ' ')
        return "RSV-$letters".takeIf { letters.length == LENGTH && letters.all { it in ALPHABET } }
    }

    fun generate(): String = "RSV-" + (1..LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
}
