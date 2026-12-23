package com.reservario.restaurant.domain

import java.time.LocalDate

/**
 * Decides which rule governs a date: by the plan's priority, then the rule's, then how specific it
 * is, and at last by id, so that two equal rules always come out the same.
 *
 * A date no rule covers is closed.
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
