package com.reservario.restaurant.domain

import com.reservario.platform.core.time.RestaurantClock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class DayStatus { OPEN, CLOSED }

data class ResolvedWindow(
    val name: String,
    val opensAt: Instant,
    val closesAt: Instant,
    val lastSeatingAt: Instant,
    val slotMode: SlotMode,
    val slotIntervalMinutes: Int,
    val maxCoversPerInterval: Int?,
    val displayOrder: Int,
    val areaIds: List<UUID>,
)

data class ResolvedDay(
    val date: LocalDate,
    val status: DayStatus,
    val resolvedRuleId: UUID?,
    val resolvedFrom: String,
    val windows: List<ResolvedWindow>,
    val note: String? = null,
)

/**
 * Turns the winning rule into concrete instants.
 *
 * This is where wall-clock opening hours stop being ambiguous: 19:00 on a spring-forward
 * Sunday is a different number of hours after midnight than on any other day, and deciding
 * that once at materialisation means no read path has to think about it again.
 */
class BusinessDayMaterializer(
    private val clock: RestaurantClock,
) {
    fun materialize(
        date: LocalDate,
        rule: RuleSpec?,
    ): ResolvedDay {
        if (rule == null) {
            return ResolvedDay(date, DayStatus.CLOSED, null, "no rule", emptyList())
        }
        if (rule.isClosed) {
            return ResolvedDay(date, DayStatus.CLOSED, rule.id, describe(rule), emptyList(), rule.note)
        }

        val windows = windows(date, rule.windows)
        // A rule that is open but has no windows describes a day nobody can book, which is
        // a closed day however it was meant.
        val status = if (windows.isEmpty()) DayStatus.CLOSED else DayStatus.OPEN
        return ResolvedDay(date, status, rule.id, describe(rule), windows, rule.note)
    }

    /** Wall-clock services as the instants they are on [date]. */
    fun windows(
        date: LocalDate,
        specs: List<WindowSpec>,
    ): List<ResolvedWindow> = specs.sortedBy { it.displayOrder }.map { resolve(date, it) }

    private fun resolve(
        date: LocalDate,
        window: WindowSpec,
    ): ResolvedWindow {
        val span = clock.window(date, window.opensAt, window.closesAt, window.crossesMidnight)
        val lastSeating = span.endExclusive.minus(Duration.ofMinutes(window.lastSeatingMinutesBeforeClose.toLong()))
        return ResolvedWindow(
            name = window.name,
            opensAt = span.start,
            closesAt = span.endExclusive,
            // A last-seating offset longer than the service itself would put the last seating
            // before opening; clamping keeps the window valid and simply allows no bookings.
            lastSeatingAt = if (lastSeating.isBefore(span.start)) span.start else lastSeating,
            slotMode = window.slotMode,
            slotIntervalMinutes = window.slotIntervalMinutes,
            maxCoversPerInterval = window.maxCoversPerInterval,
            displayOrder = window.displayOrder,
            areaIds = window.areaIds,
        )
    }

    private fun describe(rule: RuleSpec): String = "${rule.planName} / ${rule.recurrence}"
}
