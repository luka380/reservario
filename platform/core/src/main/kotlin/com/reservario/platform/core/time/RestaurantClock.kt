package com.reservario.platform.core.time

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A half-open interval of absolute time, `[start, endExclusive)`.
 *
 * Half-open deliberately: a reservation ending at 20:45 and one starting at 20:45 do
 * not conflict, which is exactly how PostgreSQL's `tstzrange` with `[)` bounds behaves.
 * Keeping the two definitions identical means the in-memory check and the database
 * constraint can never disagree.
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

    fun businessDateOf(instant: Instant): LocalDate = instant.atZone(zone).toLocalDate()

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
}
