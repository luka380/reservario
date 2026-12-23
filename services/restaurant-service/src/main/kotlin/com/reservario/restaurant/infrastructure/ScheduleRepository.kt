package com.reservario.restaurant.infrastructure

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.restaurant.domain.PlanSpec
import com.reservario.restaurant.domain.Recurrence
import com.reservario.restaurant.domain.RuleSpec
import com.reservario.restaurant.domain.SlotMode
import com.reservario.restaurant.domain.WindowSpec
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.util.UUID

data class TurnTimeBand(
    val minParty: Int,
    val maxParty: Int,
    val minutes: Int,
)

@Repository
class ScheduleRepository(
    private val jdbc: JdbcClient,
) {
    /**
     * Every rule that could govern a date, with its plan's ranking and its windows.
     *
     * Loaded in three queries rather than one join so the window and area lists do not
     * multiply rows against each other — the classic cartesian trap when an aggregate has
     * two collections.
     */
    fun loadRules(
        restaurantId: UUID,
        onlyActivePlans: Boolean = true,
    ): List<RuleSpec> {
        val rules = loadBareRules(restaurantId, onlyActivePlans)
        if (rules.isEmpty()) return emptyList()
        val windows = loadWindows(restaurantId, loadWindowAreas(restaurantId))
        return rules.map { it.copy(windows = windows[it.id].orEmpty()) }
    }

    private fun loadBareRules(
        restaurantId: UUID,
        onlyActivePlans: Boolean,
    ): List<RuleSpec> =
        jdbc
            .sql(
                """
                SELECT r.*, p.name AS plan_name, p.priority AS plan_priority,
                       p.active_from AS plan_active_from, p.active_to AS plan_active_to
                FROM schedule_rule r
                JOIN schedule_plan p ON p.id = r.plan_id
                WHERE p.restaurant_id = :restaurant
                  AND (:onlyActive = false OR p.status = 'ACTIVE')
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("onlyActive", onlyActivePlans)
            .query { rs, _ ->
                RuleSpec(
                    id = rs.getObject("id", UUID::class.java),
                    planId = rs.getObject("plan_id", UUID::class.java),
                    planName = rs.getString("plan_name"),
                    planPriority = rs.getInt("plan_priority"),
                    planActiveFrom = rs.getDate("plan_active_from")?.toLocalDate(),
                    planActiveTo = rs.getDate("plan_active_to")?.toLocalDate(),
                    recurrence = Recurrence.valueOf(rs.getString("recurrence")),
                    weekdayMask = rs.getObject("weekday_mask")?.let { (it as Number).toInt() },
                    specificDate = rs.getDate("specific_date")?.toLocalDate(),
                    rangeFrom = rs.getDate("range_from")?.toLocalDate(),
                    rangeTo = rs.getDate("range_to")?.toLocalDate(),
                    priority = rs.getInt("priority"),
                    isClosed = rs.getBoolean("is_closed"),
                    note = rs.getString("note"),
                )
            }.list()

    private fun loadWindowAreas(restaurantId: UUID): Map<UUID, List<UUID>> =
        jdbc
            .sql(
                """
                SELECT wa.window_id, wa.area_id FROM service_window_area wa
                JOIN service_window w ON w.id = wa.window_id
                JOIN schedule_rule r ON r.id = w.rule_id
                JOIN schedule_plan p ON p.id = r.plan_id
                WHERE p.restaurant_id = :restaurant
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .query { rs, _ -> rs.getObject("window_id", UUID::class.java) to rs.getObject("area_id", UUID::class.java) }
            .list()
            .groupBy({ it.first }, { it.second })

    private fun loadWindows(
        restaurantId: UUID,
        areasByWindow: Map<UUID, List<UUID>>,
    ): Map<UUID, List<WindowSpec>> =
        jdbc
            .sql(
                """
                SELECT w.* FROM service_window w
                JOIN schedule_rule r ON r.id = w.rule_id
                JOIN schedule_plan p ON p.id = r.plan_id
                WHERE p.restaurant_id = :restaurant
                ORDER BY w.display_order, w.opens_at
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                rs.getObject("rule_id", UUID::class.java) to
                    WindowSpec(
                        id = id,
                        name = rs.getString("name"),
                        opensAt = rs.getTime("opens_at").toLocalTime(),
                        closesAt = rs.getTime("closes_at").toLocalTime(),
                        crossesMidnight = rs.getBoolean("crosses_midnight"),
                        slotMode = SlotMode.valueOf(rs.getString("slot_mode")),
                        slotIntervalMinutes = rs.getInt("slot_interval_minutes"),
                        lastSeatingMinutesBeforeClose = rs.getInt("last_seating_minutes_before_close"),
                        maxCoversPerInterval = rs.getObject("max_covers_per_interval")?.let { (it as Number).toInt() },
                        displayOrder = rs.getInt("display_order"),
                        areaIds = areasByWindow[id].orEmpty(),
                    )
            }.list()
            .groupBy({ it.first }, { it.second })

    fun upsertPlan(
        restaurantId: UUID,
        id: UUID,
        name: String,
        priority: Int,
        activeFrom: LocalDate?,
        activeTo: LocalDate?,
        status: String,
    ): UUID {
        val written =
            jdbc
                .sql(
                    """
                    INSERT INTO schedule_plan (id, restaurant_id, name, priority, active_from, active_to, status)
                    VALUES (:id, :restaurant, :name, :priority, :from, :to, :status)
                    ON CONFLICT (id) DO UPDATE
                    SET name = excluded.name, priority = excluded.priority, active_from = excluded.active_from,
                        active_to = excluded.active_to, status = excluded.status, version = schedule_plan.version + 1
                    WHERE schedule_plan.restaurant_id = excluded.restaurant_id
                    """.trimIndent(),
                ).param("id", id)
                .param("restaurant", restaurantId)
                .param("name", name)
                .param("priority", priority)
                .param("from", activeFrom?.let(java.sql.Date::valueOf))
                .param("to", activeTo?.let(java.sql.Date::valueOf))
                .param("status", status)
                .update()
        // Nothing written means the id exists and belongs to another restaurant.
        if (written == 0) throw DomainError.NotFound("schedule plan", id.toString())
        return id
    }

    /**
     * Every plan at a restaurant, each with its rules.
     *
     * Driven from `schedule_plan`, not from a join through `schedule_rule`: a plan with no
     * rules yet is still a plan, and a list that hides it leads a manager to create the same
     * one twice and meet a unique constraint instead of their schedule.
     *
     * Includes inactive plans, because the screen that lists them is the screen that
     * reactivates them.
     */
    fun plansWithRules(restaurantId: UUID): List<PlanSpec> {
        val plans =
            jdbc
                .sql(
                    """
                    SELECT id, restaurant_id, name, priority, active_from, active_to, status
                    FROM schedule_plan
                    WHERE restaurant_id = :restaurant
                    ORDER BY priority DESC, name
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .query { rs, _ ->
                    PlanSpec(
                        id = rs.getObject("id", UUID::class.java),
                        restaurantId = rs.getObject("restaurant_id", UUID::class.java),
                        name = rs.getString("name"),
                        priority = rs.getInt("priority"),
                        activeFrom = rs.getDate("active_from")?.toLocalDate(),
                        activeTo = rs.getDate("active_to")?.toLocalDate(),
                        status = rs.getString("status"),
                    )
                }.list()
        if (plans.isEmpty()) return emptyList()

        val rulesByPlan = loadRules(restaurantId, onlyActivePlans = false).groupBy { it.planId }
        return plans.map { it.copy(rules = rulesByPlan[it.id].orEmpty()) }
    }

    fun planBelongsTo(
        restaurantId: UUID,
        planId: UUID,
    ): Boolean =
        jdbc
            .sql("SELECT count(*) FROM schedule_plan WHERE id = :id AND restaurant_id = :restaurant")
            .param("id", planId)
            .param("restaurant", restaurantId)
            .query(Int::class.java)
            .single() > 0

    /** Replaces the rule and its windows wholesale: a partial update of a recurrence is meaningless. */
    fun upsertRule(
        planId: UUID,
        rule: RuleSpec,
    ): UUID {
        val written =
            jdbc
                .sql(
                    """
                    INSERT INTO schedule_rule (id, plan_id, recurrence, weekday_mask, specific_date,
                                               range_from, range_to, priority, is_closed, note)
                    VALUES (:id, :plan, :recurrence, :mask, :specific, :from, :to, :priority, :closed, :note)
                    ON CONFLICT (id) DO UPDATE
                    SET recurrence = excluded.recurrence, weekday_mask = excluded.weekday_mask,
                        specific_date = excluded.specific_date, range_from = excluded.range_from,
                        range_to = excluded.range_to, priority = excluded.priority,
                        is_closed = excluded.is_closed, note = excluded.note
                    WHERE EXISTS (SELECT 1 FROM schedule_plan theirs
                                  JOIN schedule_plan ours ON ours.restaurant_id = theirs.restaurant_id
                                  WHERE theirs.id = schedule_rule.plan_id AND ours.id = excluded.plan_id)
                    """.trimIndent(),
                ).param("id", rule.id)
                .param("plan", planId)
                .param("recurrence", rule.recurrence.name)
                .param("mask", rule.weekdayMask)
                .param("specific", rule.specificDate?.let(java.sql.Date::valueOf))
                .param("from", rule.rangeFrom?.let(java.sql.Date::valueOf))
                .param("to", rule.rangeTo?.let(java.sql.Date::valueOf))
                .param("priority", rule.priority)
                .param("closed", rule.isClosed)
                .param("note", rule.note)
                .update()
        // Nothing written means the id exists and belongs to another restaurant.
        if (written == 0) throw DomainError.NotFound("schedule rule", rule.id.toString())

        jdbc.sql("DELETE FROM service_window WHERE rule_id = :id").param("id", rule.id).update()
        rule.windows.forEach { insertWindow(rule.id, it) }
        return rule.id
    }

    private fun insertWindow(
        ruleId: UUID,
        window: WindowSpec,
    ) {
        val windowId = if (window.id.version() == 0) Uuid7.generate() else window.id
        jdbc
            .sql(
                """
                INSERT INTO service_window (id, rule_id, name, opens_at, closes_at, crosses_midnight,
                                            slot_mode, slot_interval_minutes,
                                            last_seating_minutes_before_close, max_covers_per_interval, display_order)
                VALUES (:id, :rule, :name, :opens, :closes, :crosses, :mode, :interval, :lastSeating, :covers, :order)
                """.trimIndent(),
            ).param("id", windowId)
            .param("rule", ruleId)
            .param("name", window.name)
            .param("opens", java.sql.Time.valueOf(window.opensAt))
            .param("closes", java.sql.Time.valueOf(window.closesAt))
            .param("crosses", window.crossesMidnight)
            .param("mode", window.slotMode.name)
            .param("interval", window.slotIntervalMinutes)
            .param("lastSeating", window.lastSeatingMinutesBeforeClose)
            .param("covers", window.maxCoversPerInterval)
            .param("order", window.displayOrder)
            .update()
        window.areaIds.forEach { areaId ->
            jdbc
                .sql("INSERT INTO service_window_area (window_id, area_id) VALUES (:w, :a)")
                .param("w", windowId)
                .param("a", areaId)
                .update()
        }
    }

    fun deleteRule(
        restaurantId: UUID,
        ruleId: UUID,
    ) {
        val deleted =
            jdbc
                .sql(
                    """
                    DELETE FROM schedule_rule r
                    USING schedule_plan p
                    WHERE r.id = :id AND r.plan_id = p.id AND p.restaurant_id = :restaurant
                    """.trimIndent(),
                ).param("id", ruleId)
                .param("restaurant", restaurantId)
                .update()
        if (deleted == 0) throw DomainError.NotFound("schedule rule", ruleId.toString())
    }

    // ---- turn times --------------------------------------------------------

    fun replaceTurnTimes(
        restaurantId: UUID,
        bands: List<TurnTimeBand>,
    ) {
        jdbc.sql("DELETE FROM turn_time_rule WHERE restaurant_id = :restaurant").param("restaurant", restaurantId).update()
        bands.forEach { band ->
            if (band.maxParty < band.minParty) {
                throw DomainError.Invalid("bands", "Opseg ${band.minParty}-${band.maxParty} nije ispravan")
            }
            jdbc
                .sql(
                    """
                    INSERT INTO turn_time_rule (id, restaurant_id, party_range, minutes)
                    VALUES (:id, :restaurant, int4range(:min, :maxExclusive, '[)'), :minutes)
                    """.trimIndent(),
                ).param("id", Uuid7.generate())
                .param("restaurant", restaurantId)
                .param("min", band.minParty)
                .param("maxExclusive", band.maxParty + 1)
                .param("minutes", band.minutes)
                .update()
        }
    }

    fun turnTimes(restaurantId: UUID): List<TurnTimeBand> =
        jdbc
            .sql(
                """
                SELECT lower(party_range) AS min_party, upper(party_range) - 1 AS max_party, minutes
                FROM turn_time_rule WHERE restaurant_id = :restaurant ORDER BY lower(party_range)
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .query { rs, _ -> TurnTimeBand(rs.getInt("min_party"), rs.getInt("max_party"), rs.getInt("minutes")) }
            .list()
}
