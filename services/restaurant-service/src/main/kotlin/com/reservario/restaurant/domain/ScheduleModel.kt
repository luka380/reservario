package com.reservario.restaurant.domain

import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

enum class SlotMode { FIXED, FLEXIBLE }

/**
 * How a rule repeats, and how specific it is.
 *
 * Specificity is what makes a special day work without a special mechanism: a rule naming
 * 31 December beats the weekly pattern for that date and nothing else.
 */
enum class Recurrence(
    val specificity: Int,
) {
    DAILY(0),
    WEEKLY(1),
    DATE_RANGE(2),
    DATE(3),
}

data class WindowSpec(
    val id: UUID,
    val name: String,
    val opensAt: LocalTime,
    val closesAt: LocalTime,
    val crossesMidnight: Boolean = false,
    val slotMode: SlotMode = SlotMode.FIXED,
    val slotIntervalMinutes: Int = 30,
    val lastSeatingMinutesBeforeClose: Int = 60,
    val maxCoversPerInterval: Int? = null,
    val displayOrder: Int = 0,
    val areaIds: List<UUID> = emptyList(),
)

/**
 * A plan and the rules under it.
 *
 * Kept separate from [RuleSpec] because a plan exists before it has any rules — a manager
 * creates one and then adds to it. Deriving the list of plans from the rules made a new
 * plan invisible until its first rule, so a manager who created one saw an empty list and
 * created it again.
 */
data class PlanSpec(
    val id: UUID,
    val restaurantId: UUID,
    val name: String,
    val priority: Int,
    val activeFrom: LocalDate? = null,
    val activeTo: LocalDate? = null,
    val status: String = "ACTIVE",
    val rules: List<RuleSpec> = emptyList(),
)

data class RuleSpec(
    val id: UUID,
    val planId: UUID,
    val planName: String,
    val planPriority: Int,
    val planActiveFrom: LocalDate? = null,
    val planActiveTo: LocalDate? = null,
    val recurrence: Recurrence,
    val weekdayMask: Int? = null,
    val specificDate: LocalDate? = null,
    val rangeFrom: LocalDate? = null,
    val rangeTo: LocalDate? = null,
    val priority: Int = 0,
    val isClosed: Boolean = false,
    val note: String? = null,
    val windows: List<WindowSpec> = emptyList(),
) {
    /** Whether this rule has anything to say about [date]. */
    fun appliesTo(date: LocalDate): Boolean = planCovers(date) && recurrenceMatches(date)

    private fun planCovers(date: LocalDate): Boolean =
        (planActiveFrom == null || !date.isBefore(planActiveFrom)) &&
            (planActiveTo == null || !date.isAfter(planActiveTo))

    private fun recurrenceMatches(date: LocalDate): Boolean =
        when (recurrence) {
            Recurrence.DAILY -> true
            Recurrence.WEEKLY -> weekdayMask != null && weekdayMask and (1 shl (date.dayOfWeek.value - 1)) != 0
            Recurrence.DATE -> specificDate == date
            Recurrence.DATE_RANGE ->
                rangeFrom != null && rangeTo != null && !date.isBefore(rangeFrom) && !date.isAfter(rangeTo)
        }
}
