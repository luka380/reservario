package com.reservario.identity.domain

import com.reservario.platform.core.error.DomainError

/**
 * What counts as an acceptable password.
 *
 * Length carries most of the strength, so the floor is generous and the ceiling exists
 * only to stop a megabyte of input reaching the hasher. Character-class rules are kept
 * light: they push people towards "Pa$$w0rd" rather than towards length.
 */
object PasswordPolicy {
    const val MIN_LENGTH = 10
    const val MAX_LENGTH = 200

    private val OBVIOUS =
        setOf(
            "password",
            "passw0rd",
            "12345678",
            "123456789",
            "1234567890",
            "qwertyuiop",
            "letmein123",
            "administrator",
            "reservario",
        )

    fun validate(password: String) {
        if (password.length < MIN_LENGTH) {
            throw DomainError.Invalid("password", "Lozinka mora imati bar $MIN_LENGTH znakova")
        }
        if (password.length > MAX_LENGTH) {
            throw DomainError.Invalid("password", "Lozinka može imati najviše $MAX_LENGTH znakova")
        }
        if (password.none(Char::isLetter)) {
            throw DomainError.Invalid("password", "Lozinka mora sadržati bar jedno slovo")
        }
        if (password.none(Char::isDigit)) {
            throw DomainError.Invalid("password", "Lozinka mora sadržati bar jednu cifru")
        }
        if (password.lowercase() in OBVIOUS) {
            throw DomainError.Invalid("password", "Lozinka je previše uobičajena")
        }
    }
}
