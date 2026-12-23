package com.reservario.platform.grpc

import com.reservario.platform.core.error.DomainError
import java.time.DateTimeException
import java.time.LocalDate
import java.util.UUID

/** Reads values a caller sent. Nonsense is their mistake and says so, rather than being a fault of ours. */
object WireValues {
    /** Null for an empty value, which on the wire is the same as one that was not sent. */
    fun uuidOrNull(raw: String): UUID? {
        if (raw.isBlank()) return null
        return try {
            UUID.fromString(raw)
        } catch (_: IllegalArgumentException) {
            throw DomainError.Invalid("id", "Neispravan identifikator")
        }
    }

    fun dateOrNull(
        year: Int,
        month: Int,
        day: Int,
    ): LocalDate? {
        if (year == 0) return null
        return try {
            LocalDate.of(year, month, day)
        } catch (_: DateTimeException) {
            throw DomainError.Invalid("date", "Datum ne postoji")
        }
    }
}
