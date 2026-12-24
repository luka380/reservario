package com.reservario.platform.core.time

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A span of absolute time, `[start, endExclusive)`.
 *
 * Half-open like PostgreSQL's `tstzrange` with `[)` bounds, so a booking that ends at 20:45 does not
 * touch one that starts then, here or in the database.
 */
data class InstantRange(
    val start: Instant,
    val endExclusive: Instant,
) {
    init {
        require(endExclusive.isAfter(start)) { "range must move forward: $start..$endExclusive" }
    }

    fun overlaps(other: InstantRange): Boolean = start < other.endExclusive && other.start < endExclusive

    fun duration(): Duration = Duration.between(start, endExclusive)
}

/** When the first service of a day opens and the last one closes. Neither, on a day that is closed. */
data class DayHours(
    val opensAt: Instant? = null,
    val closesAt: Instant? = null,
)

/**
 * Every conversion between a restaurant's wall clock and absolute time.
 *
 * Nothing else in the codebase may call [ZoneId.systemDefault]: a server in UTC must
 * behave identically to a laptop in Belgrade, and "today" always means today *at the
 * restaurant*.
 */
class RestaurantClock(
    val zone: ZoneId,
) {
    fun at(
        date: LocalDate,
        time: LocalTime,
    ): Instant = ZonedDateTime.of(date, time, zone).toInstant()

    /** What the calendar on the wall says, which after midnight is not the evening being worked. */
    fun dateOf(instant: Instant): LocalDate = instant.atZone(zone).toLocalDate()

    /**
     * When business day [date] begins, and the one before it ends.
     *
     * That is five in the morning, when nobody is still paying for last night. It is later when last
     * night is still going on, and earlier when the new day has already opened. [hours] gives those
     * of any date, or null for one the restaurant never published: before its first day there was no
     * last night, and that day begins at midnight.
     *
     * Everything that belongs to a day goes by this: takings, receipts, the floor, the history and
     * what "today" means to whoever is working. The web page has the same rule in `lib/dates.ts`.
     */
    fun startOfBusiness(
        date: LocalDate,
        hours: (LocalDate) -> DayHours?,
    ): Instant {
        val lastNight = hours(date.minusDays(1)) ?: return startOfDay(date)
        val turn = at(date, TURN_OF_THE_DAY)
        val opened = hours(date)?.opensAt?.let { minOf(it, turn) } ?: turn
        return lastNight.closesAt?.let { maxOf(it, opened) } ?: opened
    }

    /** The evening a moment belongs to, by [startOfBusiness]. */
    fun businessDateOf(
        instant: Instant,
        hours: (LocalDate) -> DayHours?,
    ): LocalDate {
        val date = dateOf(instant)
        return if (instant < startOfBusiness(date, hours)) date.minusDays(1) else date
    }

    fun startOfDay(date: LocalDate): Instant = date.atStartOfDay(zone).toInstant()

    /** 23 hours on a spring-forward day, 25 on an autumn-back one. */
    fun dayLength(date: LocalDate): Duration = Duration.between(startOfDay(date), startOfDay(date.plusDays(1)))

    /**
     * Resolves a service window into absolute time. A window whose closing time is at or
     * before its opening time runs past midnight and belongs to the *opening* business date —
     * a kitchen closing at 02:00 is still working Saturday night, not Sunday morning.
     */
    fun window(
        date: LocalDate,
        opensAt: LocalTime,
        closesAt: LocalTime,
        crossesMidnight: Boolean,
    ): InstantRange {
        val endDate = if (crossesMidnight || closesAt <= opensAt) date.plusDays(1) else date
        return InstantRange(at(date, opensAt), at(endDate, closesAt))
    }

    /** Candidate seating times inside [window], every [intervalMinutes], no later than [lastSeating]. */
    fun slots(
        window: InstantRange,
        intervalMinutes: Int,
        lastSeating: Instant,
    ): List<Instant> {
        require(intervalMinutes > 0) { "slot interval must be positive, was $intervalMinutes" }
        val step = Duration.ofMinutes(intervalMinutes.toLong())
        return generateSequence(window.start) { it.plus(step) }
            .takeWhile { !it.isAfter(lastSeating) && it < window.endExclusive }
            .toList()
    }

    private companion object {
        val TURN_OF_THE_DAY: LocalTime = LocalTime.of(5, 0)
    }
}
