package com.reservario.reservation.domain

import java.time.Duration
import java.time.Instant
import java.util.UUID

/** One service — lunch, dinner — as far as seating people is concerned. */
data class ServiceWindow(
    val opensAt: Instant,
    val lastSeatingAt: Instant,
    val slotMode: String,
    val slotIntervalMinutes: Int,
    val maxCoversPerInterval: Int? = null,
    /** The rooms this service uses. Empty means all of them. */
    val areaIds: Set<UUID> = emptySet(),
) {
    private val interval: Duration get() = Duration.ofMinutes(slotIntervalMinutes.toLong())

    fun seatsAt(at: Instant): Boolean = !at.isBefore(opensAt) && !at.isAfter(lastSeatingAt)

    /** The times a guest is offered, from the first sitting to the last. */
    fun times(): List<Instant> = generateSequence(opensAt) { it.plus(interval) }.takeWhile { !it.isAfter(lastSeatingAt) }.toList()

    /** A restaurant with fixed sittings takes guests at those times only; a flexible one takes any. */
    fun offers(at: Instant): Boolean =
        seatsAt(at) && (slotMode != FIXED || Duration.between(opensAt, at).toMillis() % interval.toMillis() == 0L)

    fun uses(areaId: UUID?): Boolean = areaIds.isEmpty() || areaId in areaIds

    /** The stretch of arrivals [at] belongs to, which is what the kitchen's cap is counted over. */
    fun pacingInterval(at: Instant): Pair<Instant, Instant> {
        val steps = Duration.between(opensAt, at).toMillis() / interval.toMillis()
        val start = opensAt.plus(interval.multipliedBy(steps))
        return start to start.plus(interval)
    }

    /** Whether the kitchen can take [partySize] more at [at], given who already arrives then. */
    fun hasRoomFor(
        partySize: Int,
        at: Instant,
        arrivals: List<Arrival>,
    ): Boolean {
        val cap = maxCoversPerInterval ?: return true
        val (from, to) = pacingInterval(at)
        return arrivals.filter { !it.at.isBefore(from) && it.at.isBefore(to) }.sumOf { it.covers } + partySize <= cap
    }

    private companion object {
        const val FIXED = "FIXED"
    }
}

/** A party due at a moment, for counting against the pace of a service. */
data class Arrival(
    val at: Instant,
    val covers: Int,
)
