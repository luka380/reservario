package com.reservario.identity.domain

import com.reservario.platform.core.error.DomainError

/** What an account may be called and reached at, the same when it is opened and when it is changed. */
object AccountDetails {
    private const val MAX_NAME_LENGTH = 120
    private const val MAX_EMAIL_LENGTH = 254
    private const val MAX_PHONE_LENGTH = 30
    private val EMAIL = Regex("^[^@\\s]+@[^@\\s.]+(\\.[^@\\s.]+)+$")

    fun normalise(email: String) = email.trim().lowercase()

    fun requireValidEmail(email: String) {
        if (email.length > MAX_EMAIL_LENGTH || !EMAIL.matches(email)) throw DomainError.Invalid("email", "Neispravna email adresa")
    }

    fun validate(
        displayName: String,
        phone: String?,
    ) {
        if (displayName.isBlank()) throw DomainError.Invalid("displayName", "Ime je obavezno")
        if (displayName.length > MAX_NAME_LENGTH) throw DomainError.Invalid("displayName", "Ime je predugačko")
        if (phone.orEmpty().length > MAX_PHONE_LENGTH) throw DomainError.Invalid("phone", "Broj telefona je predugačak")
    }
}
