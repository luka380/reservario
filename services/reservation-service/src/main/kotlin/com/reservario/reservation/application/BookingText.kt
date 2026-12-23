package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError

/** What people may write in a booking. Long enough for anybody's name, short enough for a list. */
internal object BookingText {
    fun name(value: String?) = limit("contactName", value, MAX_NAME)

    fun phone(value: String?) {
        if (value.isNullOrBlank()) return
        limit("contactPhone", value, MAX_PHONE)
        val digits = value.count(Char::isDigit)
        if (digits < MIN_DIGITS || value.any { !it.isDigit() && it !in PHONE_SIGNS }) {
            throw DomainError.Invalid("contactPhone", "Broj telefona nije ispravan")
        }
    }

    fun email(value: String?) {
        if (value.isNullOrBlank()) return
        limit("contactEmail", value, MAX_EMAIL)
        if (!EMAIL.matches(value.trim())) throw DomainError.Invalid("contactEmail", "Email adresa nije ispravna")
    }

    fun occasion(value: String?) = limit("occasion", value, MAX_NAME)

    fun note(
        field: String,
        value: String?,
    ) = limit(field, value, MAX_NOTE)

    private fun limit(
        field: String,
        value: String?,
        most: Int,
    ) {
        if (value != null && value.length > most) throw DomainError.Invalid(field, "Najviše $most znakova")
    }

    private const val MAX_NAME = 120
    private const val MAX_PHONE = 30
    private const val MAX_EMAIL = 254
    private const val MAX_NOTE = 500
    private const val MIN_DIGITS = 6
    private const val PHONE_SIGNS = "+-/() ."
    private val EMAIL = Regex("""[^\s@<>"]+@[^\s@<>"]+\.[^\s@<>"]+""")
}
