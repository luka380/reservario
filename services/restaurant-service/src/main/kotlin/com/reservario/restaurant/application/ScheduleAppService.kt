package com.reservario.restaurant.application

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.sql.ConstraintViolations
import com.reservario.platform.core.time.DayHours
import com.reservario.platform.core.time.RestaurantClock
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.restaurant.domain.BusinessDayMaterializer
import com.reservario.restaurant.domain.DayStatus
import com.reservario.restaurant.domain.PlanSpec
import com.reservario.restaurant.domain.ResolvedDay
import com.reservario.restaurant.domain.ResolvedWindow
import com.reservario.restaurant.domain.Restaurant
import com.reservario.restaurant.domain.RuleResolver
import com.reservario.restaurant.domain.RuleSpec
import com.reservario.restaurant.domain.ScheduleChange
import com.reservario.restaurant.domain.TurnTimeBand
import com.reservario.restaurant.domain.WindowSpec
import com.reservario.restaurant.infrastructure.BusinessDayRepository
import com.reservario.restaurant.infrastructure.DaySource
import com.reservario.restaurant.infrastructure.FloorPlanRepository
import com.reservario.restaurant.infrastructure.RestaurantRepository
import com.reservario.restaurant.infrastructure.ScheduleEventPublisher
import com.reservario.restaurant.infrastructure.ScheduleRepository
import com.reservario.restaurant.infrastructure.StoredDay
import com.reservario.restaurant.infrastructure.TableExceptionRow
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class DayPreview(
    val date: LocalDate,
    val status: DayStatus,
    val resolvedFrom: String,
    val alsoMatched: List<String>,
    val windows: List<ResolvedWindow>,
    val current: StoredDay?,
    val changes: Boolean,
    val protectedByHumanEdit: Boolean,
)

data class MaterializationResult(
    val created: Int,
    val updated: Int,
    val skippedHumanEdits: Int,
)

/** What staff may change about today. Anything left out stays as it is. */
data class TodayEdit(
    val status: DayStatus? = null,
    val keepNote: Boolean = true,
    val note: String? = null,
    val windows: List<WindowSpec> = emptyList(),
    val exceptions: List<TableExceptionRow> = emptyList(),
    val clearedTableIds: List<UUID> = emptyList(),
)

@Service
class ScheduleAppService(
    private val restaurants: RestaurantRepository,
    private val schedules: ScheduleRepository,
    private val businessDays: BusinessDayRepository,
    private val floorPlan: FloorPlanRepository,
    private val permissions: PermissionEvaluator,
    private val events: ScheduleEventPublisher,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // ---- rules -------------------------------------------------------------

    /** Every plan at a restaurant, with its rules, for the manager's schedule screen. */
    @Transactional(readOnly = true)
    fun plans(
        caller: AccessToken,
        restaurantId: UUID,
    ): List<PlanSpec> {
        permissions.require(caller, "schedule:read", restaurantId)
        restaurants.require(restaurantId)
        return schedules.plansWithRules(restaurantId)
    }

    @Transactional
    fun upsertPlan(
        caller: AccessToken,
        plan: PlanSpec,
    ): PlanSpec {
        permissions.require(caller, "schedule:write:template", plan.restaurantId)
        restaurants.require(plan.restaurantId)
        plan.validate()
        ConstraintViolations.translating("schedule_plan_restaurant_id_name_key", "Raspored '${plan.name}' već postoji") {
            schedules.upsertPlan(plan)
        }
        return schedules.plansWithRules(plan.restaurantId).single { it.id == plan.id }
    }

    @Transactional
    fun upsertRule(
        caller: AccessToken,
        restaurantId: UUID,
        planId: UUID,
        rule: RuleSpec,
    ): RuleSpec {
        permissions.require(caller, "schedule:write:template", restaurantId)
        if (!schedules.planBelongsTo(restaurantId, planId)) {
            throw DomainError.NotFound("schedule plan", planId.toString())
        }
        rule.validate()
        requireAreas(restaurantId, rule.windows)
        schedules.upsertRule(planId, rule)
        return schedules.loadRules(restaurantId, onlyActivePlans = false).single { it.id == rule.id }
    }

    /** Areas named in a service have to be rooms of this restaurant that are still in use. */
    private fun requireAreas(
        restaurantId: UUID,
        windows: List<WindowSpec>,
    ) {
        val named = windows.flatMap { it.areaIds }.toSet()
        if (named.isEmpty()) return
        val here = floorPlan.areas(restaurantId, includeRetired = false).map { it.id }.toSet()
        if (!here.containsAll(named)) {
            throw DomainError.Invalid("areaIds", "Izabrani prostor ne postoji u ovom restoranu")
        }
    }

    @Transactional
    fun deleteRule(
        caller: AccessToken,
        restaurantId: UUID,
        ruleId: UUID,
    ) {
        permissions.require(caller, "schedule:write:template", restaurantId)
        schedules.deleteRule(restaurantId, ruleId)
    }

    @Transactional(readOnly = true)
    fun turnTimes(
        caller: AccessToken,
        restaurantId: UUID,
    ): List<TurnTimeBand> {
        permissions.require(caller, "schedule:read", restaurantId)
        return schedules.turnTimes(restaurantId)
    }

    @Transactional
    fun setTurnTimes(
        caller: AccessToken,
        restaurantId: UUID,
        bands: List<TurnTimeBand>,
    ) {
        permissions.require(caller, "schedule:write:template", restaurantId)
        restaurants.lock(restaurantId)
        TurnTimeBand.validateAll(bands)
        schedules.replaceTurnTimes(restaurantId, bands)
        events.turnTimesChanged(restaurantId, bands)
    }

    // ---- resolution --------------------------------------------------------

    /**
     * What every day of the horizon would become, without writing anything.
     *
     * With a [change] it answers for the rules as they would be once that change is saved, so a
     * manager sees which evenings it touches before deciding.
     */
    @Transactional(readOnly = true)
    fun preview(
        caller: AccessToken,
        restaurantId: UUID,
        days: Int,
        change: ScheduleChange? = null,
    ): List<DayPreview> {
        permissions.require(caller, "schedule:read", restaurantId)
        val restaurant = restaurants.require(restaurantId)
        val materializer = materializerFor(restaurant.timezone)
        val rules = rulesWith(restaurantId, change)
        val today = todayAt(restaurant.timezone)
        val horizon = days.coerceIn(1, restaurant.bookingHorizonDays)
        val stored = businessDays.list(restaurantId, today, today.plusDays(horizon.toLong() - 1)).associateBy { it.date }

        return (0 until horizon).map { offset ->
            val date = today.plusDays(offset.toLong())
            val matching = RuleResolver.candidates(date, rules)
            val resolved = materializer.materialize(date, matching.firstOrNull())
            val existing = stored[date]
            DayPreview(
                date = date,
                status = resolved.status,
                resolvedFrom = resolved.resolvedFrom,
                alsoMatched = matching.drop(1).map { it.planName }.distinct(),
                windows = resolved.windows,
                current = existing,
                changes = existing == null || differs(existing, resolved),
                protectedByHumanEdit = existing?.source?.isHumanEdit == true,
            )
        }
    }

    private fun rulesWith(
        restaurantId: UUID,
        change: ScheduleChange?,
    ): List<RuleSpec> {
        if (change == null) return schedules.loadRules(restaurantId)
        val plans = change.applyTo(schedules.plansWithRules(restaurantId))
        return plans.filter { it.status == "ACTIVE" }.flatMap { plan ->
            // A rule ranks by its plan, so it has to carry the plan as it would be.
            plan.rules.map {
                it.copy(
                    planName = plan.name,
                    planPriority = plan.priority,
                    planActiveFrom = plan.activeFrom,
                    planActiveTo = plan.activeTo,
                )
            }
        }
    }

    /**
     * Writes the resolved days for the horizon.
     *
     * Idempotent, and it never touches a day a person decided on — a manager's override and a
     * staff edit to today both survive tonight's run.
     */
    @Transactional
    fun materialize(
        caller: AccessToken,
        restaurantId: UUID,
        days: Int?,
    ): MaterializationResult {
        permissions.require(caller, "schedule:write:template", restaurantId)
        return materialize(restaurantId, days)
    }

    /** The nightly run, which nobody asked for and so has no caller to check. */
    @Transactional
    fun materialize(
        restaurantId: UUID,
        days: Int? = null,
    ): MaterializationResult {
        val restaurant = restaurants.require(restaurantId)
        val materializer = materializerFor(restaurant.timezone)
        val rules = schedules.loadRules(restaurantId)
        val today = todayAt(restaurant.timezone)
        val horizon = (days ?: restaurant.bookingHorizonDays).coerceIn(1, restaurant.bookingHorizonDays)
        val stored = businessDays.list(restaurantId, today, today.plusDays(horizon.toLong() - 1)).associateBy { it.date }

        var created = 0
        var updated = 0
        var skipped = 0
        for (offset in 0 until horizon) {
            val date = today.plusDays(offset.toLong())
            when (materializeDay(restaurantId, stored[date], materializer.materialize(date, RuleResolver.resolve(date, rules)))) {
                DayOutcome.CREATED -> created++
                DayOutcome.UPDATED -> updated++
                DayOutcome.PROTECTED -> skipped++
                DayOutcome.UNCHANGED -> Unit
            }
        }
        log.info(
            "materialised {} days for {}: {} created, {} updated, {} left to human edits",
            horizon,
            restaurantId,
            created,
            updated,
            skipped,
        )
        return MaterializationResult(created, updated, skipped)
    }

    private enum class DayOutcome { CREATED, UPDATED, PROTECTED, UNCHANGED }

    private fun materializeDay(
        restaurantId: UUID,
        existing: StoredDay?,
        resolved: ResolvedDay,
    ): DayOutcome {
        if (existing?.source?.isHumanEdit == true) return DayOutcome.PROTECTED
        if (existing != null && !differs(existing, resolved)) return DayOutcome.UNCHANGED

        // Asked again as it writes, because somebody may have edited the day in the meantime.
        val saved = businessDays.saveMaterialized(restaurantId, resolved) ?: return DayOutcome.PROTECTED
        events.dayMaterialized(restaurantId, saved)
        return if (existing == null) DayOutcome.CREATED else DayOutcome.UPDATED
    }

    @Transactional(readOnly = true)
    fun day(
        restaurantId: UUID,
        date: LocalDate,
    ): StoredDay = businessDays.require(restaurantId, date)

    @Transactional(readOnly = true)
    fun days(
        restaurantId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): List<StoredDay> = businessDays.list(restaurantId, from, to)

    // ---- human edits -------------------------------------------------------

    /** A manager replacing a specific future date. */
    @Transactional
    fun overrideDay(
        caller: AccessToken,
        restaurantId: UUID,
        date: LocalDate,
        status: DayStatus,
        note: String?,
        windows: List<WindowSpec>,
    ): StoredDay {
        val restaurant = requireOverridable(caller, restaurantId, date)
        requireBookable(restaurantId, status, windows)
        val resolved = materializerFor(restaurant.timezone).windows(date, windows)
        val saved =
            businessDays.saveHumanEdit(restaurantId, date, DaySource.OVERRIDE, status, note, resolved, caller.subject)
        events.dayOverridden(restaurantId, saved, "MANAGER")
        return saved
    }

    /** A day that is not over, asked for by somebody allowed to decide about any day. */
    private fun requireOverridable(
        caller: AccessToken,
        restaurantId: UUID,
        date: LocalDate,
    ): Restaurant {
        // A host who may change today and tries another day is told that, rather than just "no".
        if (!permissions.has(caller, "schedule:override:future", restaurantId) &&
            permissions.has(caller, "schedule:write:today", restaurantId)
        ) {
            throw DomainError.NotToday(date.toString())
        }
        permissions.require(caller, "schedule:override:future", restaurantId)
        val restaurant = restaurants.require(restaurantId)
        if (date.isBefore(todayAt(restaurant.timezone))) {
            throw DomainError.Invalid("date", "Prošli dani se ne mogu menjati")
        }
        return restaurant
    }

    private fun requireBookable(
        restaurantId: UUID,
        status: DayStatus,
        windows: List<WindowSpec>,
    ) {
        if (status == DayStatus.OPEN && windows.isEmpty()) {
            throw DomainError.Invalid("windows", "Dan kada radite mora imati bar jedan termin")
        }
        WindowSpec.validateAll(windows)
        requireAreas(restaurantId, windows)
    }

    /** Undoes a person's decision about a day; the rules decide again, as if nobody had touched it. */
    @Transactional
    fun resetDay(
        caller: AccessToken,
        restaurantId: UUID,
        date: LocalDate,
    ): StoredDay {
        val restaurant = requireOverridable(caller, restaurantId, date)
        businessDays.find(restaurantId, date) ?: throw DomainError.NotFound("business day", date.toString())
        businessDays.release(restaurantId, date)
        val rules = schedules.loadRules(restaurantId)
        val resolved = materializerFor(restaurant.timezone).materialize(date, RuleResolver.resolve(date, rules))
        val saved =
            checkNotNull(businessDays.saveMaterialized(restaurantId, resolved)) { "a released day can be written" }
        events.dayMaterialized(restaurantId, saved)
        return saved
    }

    /**
     * A staff edit, restricted to the day the restaurant is working on by its own clock.
     *
     * After midnight that is still yesterday, until the business day turns.
     */
    @Transactional
    fun editToday(
        caller: AccessToken,
        restaurantId: UUID,
        edit: TodayEdit,
    ): StoredDay {
        permissions.require(caller, "schedule:write:today", restaurantId)
        val restaurant = restaurants.require(restaurantId)
        val today = serviceDateAt(restaurantId, restaurant.timezone)
        val existing = businessDays.find(restaurantId, today)

        val status = edit.status ?: existing?.status ?: DayStatus.OPEN
        val windows =
            if (edit.windows.isEmpty()) {
                existing?.windows.orEmpty()
            } else {
                WindowSpec.validateAll(edit.windows)
                requireAreas(restaurantId, edit.windows)
                materializerFor(restaurant.timezone).windows(today, edit.windows)
            }
        if (status == DayStatus.OPEN && windows.isEmpty()) {
            throw DomainError.Invalid("windows", "Dan kada radite mora imati bar jedan termin")
        }
        requireTables(restaurantId, edit.exceptions)
        val saved =
            businessDays.saveHumanEdit(
                restaurantId,
                today,
                DaySource.TODAY_EDIT,
                status,
                if (edit.keepNote) existing?.note else edit.note,
                windows,
                caller.subject,
            )
        businessDays.clearExceptions(saved.id, edit.clearedTableIds)
        edit.exceptions.forEach { businessDays.upsertException(saved.id, it, caller.subject) }

        val withExceptions = businessDays.require(restaurantId, today)
        events.dayOverridden(restaurantId, withExceptions, "STAFF")
        return withExceptions
    }

    private fun requireTables(
        restaurantId: UUID,
        exceptions: List<TableExceptionRow>,
    ) {
        if (exceptions.isEmpty()) return
        val here = floorPlan.tables(restaurantId, includeRetired = false).map { it.id }.toSet()
        exceptions.forEach {
            if (it.tableId !in here) throw DomainError.Invalid("exceptions", "Sto ne postoji u ovom restoranu")
            if (it.kind !in EXCEPTION_KINDS) throw DomainError.Invalid("exceptions", "Sto se za danas zatvara ili dodaje")
        }
    }

    private fun todayAt(timezone: String): LocalDate = RestaurantClock(ZoneId.of(timezone)).dateOf(Instant.now(clock))

    private fun serviceDateAt(
        restaurantId: UUID,
        timezone: String,
    ): LocalDate =
        RestaurantClock(ZoneId.of(timezone)).businessDateOf(Instant.now(clock)) { date ->
            businessDays.find(restaurantId, date)?.let { day ->
                val windows = day.windows.takeIf { day.status == DayStatus.OPEN }.orEmpty()
                DayHours(windows.minOfOrNull { it.opensAt }, windows.maxOfOrNull { it.closesAt })
            }
        }

    private fun materializerFor(timezone: String) = BusinessDayMaterializer(RestaurantClock(ZoneId.of(timezone)))

    private fun differs(
        stored: StoredDay,
        resolved: ResolvedDay,
    ): Boolean {
        if (stored.status != resolved.status || stored.note.orEmpty() != resolved.note.orEmpty()) return true
        if (stored.windows.size != resolved.windows.size) return true
        return stored.windows.sortedBy { it.displayOrder }.zip(resolved.windows.sortedBy { it.displayOrder }).any { (a, b) ->
            a.name != b.name ||
                a.opensAt != b.opensAt ||
                a.closesAt != b.closesAt ||
                a.lastSeatingAt != b.lastSeatingAt ||
                a.slotMode != b.slotMode ||
                a.slotIntervalMinutes != b.slotIntervalMinutes ||
                a.maxCoversPerInterval != b.maxCoversPerInterval ||
                a.areaIds.toSet() != b.areaIds.toSet()
        }
    }

    private companion object {
        /** Taken out of use for the day, or put into it although it normally is not. */
        val EXCEPTION_KINDS = setOf("CLOSED", "ADDED")
    }
}
