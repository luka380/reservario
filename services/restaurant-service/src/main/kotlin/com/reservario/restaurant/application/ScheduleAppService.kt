package com.reservario.restaurant.application

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.time.RestaurantClock
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.restaurant.domain.BusinessDayMaterializer
import com.reservario.restaurant.domain.DayStatus
import com.reservario.restaurant.domain.PlanSpec
import com.reservario.restaurant.domain.ResolvedDay
import com.reservario.restaurant.domain.ResolvedWindow
import com.reservario.restaurant.domain.RuleResolver
import com.reservario.restaurant.domain.RuleSpec
import com.reservario.restaurant.domain.WindowSpec
import com.reservario.restaurant.infrastructure.BusinessDayRepository
import com.reservario.restaurant.infrastructure.DaySource
import com.reservario.restaurant.infrastructure.RestaurantRepository
import com.reservario.restaurant.infrastructure.ScheduleEventPublisher
import com.reservario.restaurant.infrastructure.ScheduleRepository
import com.reservario.restaurant.infrastructure.StoredDay
import com.reservario.restaurant.infrastructure.TableExceptionRow
import com.reservario.restaurant.infrastructure.TurnTimeBand
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class DayPreview(
    val date: LocalDate,
    val status: DayStatus,
    val resolvedFrom: String,
    val changes: Boolean,
    val protectedByHumanEdit: Boolean,
)

data class MaterializationResult(
    val created: Int,
    val updated: Int,
    val skippedHumanEdits: Int,
)

@Service
class ScheduleAppService(
    private val restaurants: RestaurantRepository,
    private val schedules: ScheduleRepository,
    private val businessDays: BusinessDayRepository,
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
        restaurantId: UUID,
        planId: UUID,
        name: String,
        priority: Int,
        activeFrom: LocalDate?,
        activeTo: LocalDate?,
        status: String,
    ): UUID {
        permissions.require(caller, "schedule:write:template", restaurantId)
        restaurants.require(restaurantId)
        return schedules.upsertPlan(restaurantId, planId, name, priority, activeFrom, activeTo, status)
    }

    @Transactional
    fun upsertRule(
        caller: AccessToken,
        restaurantId: UUID,
        planId: UUID,
        rule: RuleSpec,
    ): UUID {
        permissions.require(caller, "schedule:write:template", restaurantId)
        if (!schedules.planBelongsTo(restaurantId, planId)) {
            throw DomainError.NotFound("schedule plan", planId.toString())
        }
        validate(rule)
        return schedules.upsertRule(planId, rule)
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

    @Transactional
    fun setTurnTimes(
        caller: AccessToken,
        restaurantId: UUID,
        bands: List<TurnTimeBand>,
    ) {
        permissions.require(caller, "schedule:write:template", restaurantId)
        restaurants.require(restaurantId)
        schedules.replaceTurnTimes(restaurantId, bands)
        events.turnTimesChanged(restaurantId, bands)
    }

    private fun validate(rule: RuleSpec) {
        rule.windows.forEach { window ->
            if (!window.crossesMidnight && window.closesAt <= window.opensAt) {
                throw DomainError.Invalid(
                    "windows",
                    "Termin '${window.name}' se zatvara pre nego što se otvori; označite prelazak ponoći",
                )
            }
        }
        val names = rule.windows.map { it.name }
        if (names.size != names.toSet().size) {
            throw DomainError.Invalid("windows", "Termini u istom pravilu moraju imati različita imena")
        }
    }

    // ---- resolution --------------------------------------------------------

    @Transactional(readOnly = true)
    fun preview(
        caller: AccessToken,
        restaurantId: UUID,
        days: Int,
    ): List<DayPreview> {
        permissions.require(caller, "schedule:read", restaurantId)
        val restaurant = restaurants.require(restaurantId)
        val materializer = materializerFor(restaurant.timezone)
        val rules = schedules.loadRules(restaurantId)
        val today = todayAt(restaurant.timezone)
        val horizon = days.coerceIn(1, restaurant.bookingHorizonDays)
        val stored = businessDays.list(restaurantId, today, today.plusDays(horizon.toLong() - 1)).associateBy { it.date }

        return (0 until horizon).map { offset ->
            val date = today.plusDays(offset.toLong())
            val resolved = materializer.materialize(date, RuleResolver.resolve(date, rules))
            val existing = stored[date]
            DayPreview(
                date = date,
                status = resolved.status,
                resolvedFrom = resolved.resolvedFrom,
                changes = existing == null || differs(existing, resolved),
                protectedByHumanEdit = existing?.source?.isHumanEdit == true,
            )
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
        val horizon = days ?: restaurant.bookingHorizonDays

        var created = 0
        var updated = 0
        var skipped = 0
        for (offset in 0 until horizon) {
            val date = today.plusDays(offset.toLong())
            when (materializeDay(restaurantId, date, materializer, rules)) {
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
        date: LocalDate,
        materializer: BusinessDayMaterializer,
        rules: List<RuleSpec>,
    ): DayOutcome {
        val existing = businessDays.find(restaurantId, date)
        if (existing?.source?.isHumanEdit == true) return DayOutcome.PROTECTED

        val resolved = materializer.materialize(date, RuleResolver.resolve(date, rules))
        if (existing != null && !differs(existing, resolved)) return DayOutcome.UNCHANGED

        businessDays.saveMaterialized(restaurantId, resolved)
        events.dayMaterialized(restaurantId, businessDays.find(restaurantId, date)!!)
        return if (existing == null) DayOutcome.CREATED else DayOutcome.UPDATED
    }

    @Transactional(readOnly = true)
    fun day(
        restaurantId: UUID,
        date: LocalDate,
    ): StoredDay = businessDays.find(restaurantId, date) ?: throw DomainError.NotFound("business day", date.toString())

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
        permissions.require(caller, "schedule:override:future", restaurantId)
        val restaurant = restaurants.require(restaurantId)
        val today = todayAt(restaurant.timezone)
        if (date.isBefore(today)) {
            throw DomainError.Invalid("date", "Prošli dani se ne mogu menjati")
        }
        val resolved = resolveWindows(restaurant.timezone, date, windows)
        val saved =
            businessDays.saveHumanEdit(restaurantId, date, DaySource.OVERRIDE, status, note, resolved, caller.subject)
        events.dayOverridden(restaurantId, saved, "MANAGER")
        return saved
    }

    /**
     * A staff edit, restricted to today.
     *
     * "Today" is the restaurant's today, not the server's: at 23:50 in Belgrade a server
     * must still be able to close a broken table, even though a UTC server already thinks
     * it is tomorrow.
     */
    @Transactional
    fun editToday(
        caller: AccessToken,
        restaurantId: UUID,
        status: DayStatus?,
        note: String?,
        windows: List<WindowSpec>,
        exceptions: List<TableExceptionRow>,
    ): StoredDay {
        permissions.require(caller, "schedule:write:today", restaurantId)
        val restaurant = restaurants.require(restaurantId)
        val today = todayAt(restaurant.timezone)

        val existing = businessDays.find(restaurantId, today)
        val effectiveStatus = status ?: existing?.status ?: DayStatus.OPEN
        val resolvedWindows =
            if (windows.isEmpty()) existing?.windows.orEmpty() else resolveWindows(restaurant.timezone, today, windows)

        val saved =
            businessDays.saveHumanEdit(
                restaurantId,
                today,
                DaySource.TODAY_EDIT,
                effectiveStatus,
                note,
                resolvedWindows,
                caller.subject,
            )
        exceptions.forEach { businessDays.upsertException(saved.id, it, caller.subject) }
        val withExceptions = businessDays.find(restaurantId, today)!!
        events.dayOverridden(restaurantId, withExceptions, "STAFF")
        return withExceptions
    }

    /** Rejects an attempt to edit any day other than the restaurant's today. */
    fun requireToday(
        restaurantId: UUID,
        date: LocalDate,
    ) {
        val restaurant = restaurants.require(restaurantId)
        val today = todayAt(restaurant.timezone)
        if (date != today) throw DomainError.NotToday(date.toString())
    }

    fun todayAt(timezone: String): LocalDate = RestaurantClock(ZoneId.of(timezone)).businessDateOf(Instant.now(clock))

    private fun materializerFor(timezone: String) = BusinessDayMaterializer(RestaurantClock(ZoneId.of(timezone)))

    private fun resolveWindows(
        timezone: String,
        date: LocalDate,
        windows: List<WindowSpec>,
    ): List<ResolvedWindow> {
        val restaurantClock = RestaurantClock(ZoneId.of(timezone))
        return windows.sortedBy { it.displayOrder }.map { window ->
            val span = restaurantClock.window(date, window.opensAt, window.closesAt, window.crossesMidnight)
            val lastSeating = span.endExclusive.minus(Duration.ofMinutes(window.lastSeatingMinutesBeforeClose.toLong()))
            ResolvedWindow(
                name = window.name,
                opensAt = span.start,
                closesAt = span.endExclusive,
                lastSeatingAt = if (lastSeating.isBefore(span.start)) span.start else lastSeating,
                slotMode = window.slotMode,
                slotIntervalMinutes = window.slotIntervalMinutes,
                maxCoversPerInterval = window.maxCoversPerInterval,
                displayOrder = window.displayOrder,
                areaIds = window.areaIds,
            )
        }
    }

    private fun differs(
        stored: StoredDay,
        resolved: ResolvedDay,
    ): Boolean {
        if (stored.status != resolved.status) return true
        if (stored.windows.size != resolved.windows.size) return true
        return stored.windows.sortedBy { it.displayOrder }.zip(resolved.windows.sortedBy { it.displayOrder }).any { (a, b) ->
            a.name != b.name ||
                a.opensAt != b.opensAt ||
                a.closesAt != b.closesAt ||
                a.lastSeatingAt != b.lastSeatingAt ||
                a.slotMode != b.slotMode ||
                a.slotIntervalMinutes != b.slotIntervalMinutes ||
                a.maxCoversPerInterval != b.maxCoversPerInterval
        }
    }
}
