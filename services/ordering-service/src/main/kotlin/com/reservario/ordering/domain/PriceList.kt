package com.reservario.ordering.domain

import com.reservario.platform.core.error.DomainError
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID

/**
 * A set of prices and when it is in force.
 *
 * Several can be at once — the regular one, a lunch menu, a happy hour — and the highest
 * priority wins. All of it in the restaurant's own wall-clock time.
 */
data class PriceList(
    val id: UUID,
    val name: String,
    val priority: Int = 0,
    val activeFrom: LocalDate? = null,
    val activeTo: LocalDate? = null,
    /** One bit for each day from Monday. Null is every day. */
    val weekdayMask: Int? = null,
    val startsAt: LocalTime? = null,
    val endsAt: LocalTime? = null,
    val status: String = ACTIVE,
) {
    fun validate() {
        requireField(name.isNotBlank() && name.length <= MAX_NAME, "name", "Ime cenovnika je obavezno")
        requireField(activeFrom == null || activeTo == null || !activeTo.isBefore(activeFrom), "activeTo", "Kraj je pre početka")
        requireField(weekdayMask == null || weekdayMask in WEEKDAY_MASKS, "weekdayMask", "Izaberite bar jedan dan")
        requireField((startsAt == null) == (endsAt == null), "endsAt", "Navedite i početak i kraj, ili nijedno")
        requireField(startsAt == null || startsAt != endsAt, "endsAt", "Početak i kraj ne mogu biti isti")
        requireField(status in STATUSES, "status", "Nepoznat status: $status")
    }

    fun isInForce(at: LocalDateTime): Boolean {
        if (status != ACTIVE) return false
        val today = at.toLocalDate()
        if (startsAt == null || endsAt == null) return coversDay(today)
        val now = at.toLocalTime()
        return if (startsAt < endsAt) {
            now >= startsAt && now < endsAt && coversDay(today)
        } else {
            // Past midnight it is still last night's happy hour.
            (now >= startsAt && coversDay(today)) || (now < endsAt && coversDay(today.minusDays(1)))
        }
    }

    /** The next moment this list could start or stop applying. */
    fun nextBoundary(after: LocalDateTime): LocalDateTime =
        listOfNotNull(startsAt, endsAt)
            .map { after.toLocalDate().atTime(it) }
            .filter { it.isAfter(after) }
            .minOrNull() ?: after.toLocalDate().plusDays(1).atStartOfDay()

    private fun coversDay(day: LocalDate): Boolean =
        (activeFrom == null || !day.isBefore(activeFrom)) &&
            (activeTo == null || !day.isAfter(activeTo)) &&
            (weekdayMask == null || weekdayMask and (1 shl (day.dayOfWeek.value - 1)) != 0)

    companion object {
        const val ACTIVE = "ACTIVE"
        private const val MAX_NAME = 80
        private val WEEKDAY_MASKS = 1..127
        private val STATUSES = setOf(ACTIVE, "ARCHIVED")

        /** Those that apply at a moment, the one that wins first. */
        fun inForce(
            lists: List<PriceList>,
            at: LocalDateTime,
        ): List<PriceList> = lists.filter { it.isInForce(at) }.sortedWith(compareByDescending<PriceList> { it.priority }.thenBy { it.name })
    }
}

/** Refuses the request, naming the field, unless [valid]. */
internal fun requireField(
    valid: Boolean,
    field: String,
    message: String,
) {
    if (!valid) throw DomainError.Invalid(field, message)
}
