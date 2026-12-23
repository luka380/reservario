package com.reservario.restaurant.domain

import java.util.UUID

/** An edit to the schedule that has not been saved, for showing what it would do. */
sealed interface ScheduleChange {
    fun applyTo(plans: List<PlanSpec>): List<PlanSpec>

    data class SavePlan(
        val plan: PlanSpec,
    ) : ScheduleChange {
        override fun applyTo(plans: List<PlanSpec>): List<PlanSpec> {
            plan.validate()
            val rules = plans.firstOrNull { it.id == plan.id }?.rules.orEmpty()
            return plans.filter { it.id != plan.id } + plan.copy(rules = rules)
        }
    }

    data class SaveRule(
        val rule: RuleSpec,
    ) : ScheduleChange {
        override fun applyTo(plans: List<PlanSpec>): List<PlanSpec> {
            rule.validate()
            return DeleteRule(rule.id).applyTo(plans).map { if (it.id == rule.planId) it.copy(rules = it.rules + rule) else it }
        }
    }

    data class DeleteRule(
        val ruleId: UUID,
    ) : ScheduleChange {
        override fun applyTo(plans: List<PlanSpec>): List<PlanSpec> =
            plans.map { plan -> plan.copy(rules = plan.rules.filter { it.id != ruleId }) }
    }
}
