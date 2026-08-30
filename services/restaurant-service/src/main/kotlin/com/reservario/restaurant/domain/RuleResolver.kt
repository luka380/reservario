package com.reservario.restaurant.domain

import java.time.LocalDate

/**
 * Decides which rule governs a date.
 *
 * Order: the plan's priority, then the rule's, then how specific the recurrence is, and
 * finally the rule id. The last term exists so two equally-ranked rules always resolve the
 * same way — a schedule that changed depending on row order would be impossible to explain
 * to a manager looking at next Tuesday.
 *
 * A date no rule covers is **closed**. Silence means shut, never open: a restaurant that
 * accidentally accepted bookings for a day nobody scheduled would be far worse than one
 * that turned them away.
 */
object RuleResolver {
    fun resolve(
        date: LocalDate,
        rules: List<RuleSpec>,
    ): RuleSpec? =
        rules
            .filter { it.appliesTo(date) }
            .minWithOrNull(byPrecedence)

    /** Every rule that could have applied, strongest first. Used to explain a resolution. */
    fun candidates(
        date: LocalDate,
        rules: List<RuleSpec>,
    ): List<RuleSpec> = rules.filter { it.appliesTo(date) }.sortedWith(byPrecedence)

    private val byPrecedence =
        compareByDescending<RuleSpec> { it.planPriority }
            .thenByDescending { it.priority }
            .thenByDescending { it.recurrence.specificity }
            .thenBy { it.id }
}
