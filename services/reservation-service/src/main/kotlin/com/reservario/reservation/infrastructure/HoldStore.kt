package com.reservario.reservation.infrastructure

import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Short-lived claims on a table while a guest completes the booking form.
 *
 * Deliberately advisory. Correctness belongs to the exclusion constraint, so if Redis is
 * unavailable this degrades to "no holds" and booking carries on — the worst case is two
 * guests filling in the same form and one of them losing at the last step, which is exactly
 * what would happen without holds at all.
 */
@Component
class HoldStore(
    private val redis: StringRedisTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Returns a token when every unit was free to hold, or null when one was already held. */
    fun hold(
        restaurantId: UUID,
        unitIds: List<UUID>,
        seatingAt: Instant,
    ): String? {
        val token = UUID.randomUUID().toString()
        val taken = mutableListOf<String>()
        return try {
            unitIds.forEach { unitId ->
                val key = key(restaurantId, unitId, seatingAt)
                val acquired = redis.opsForValue().setIfAbsent(key, token, TTL) == true
                if (!acquired) {
                    // All or nothing: half a merge is no use to anyone.
                    taken.forEach(redis::delete)
                    return null
                }
                taken += key
            }
            token
        } catch (e: Exception) {
            log.warn("hold store unavailable; continuing without holds", e)
            token
        }
    }

    /**
     * Whether [token] is the live hold on every one of [unitIds] at that moment.
     *
     * What tells a guest accepting the table they were offered apart from someone naming a
     * table of their own choosing. The first is the booking flow working as designed; the
     * second is a staff action.
     *
     * Answers `true` when the store is unreachable, for the same reason [hold] hands out a
     * token then: holds are advisory, correctness belongs to the exclusion constraint, and
     * a Redis outage should cost holds rather than cost every guest their booking.
     */
    fun covers(
        restaurantId: UUID,
        unitIds: List<UUID>,
        seatingAt: Instant,
        token: String,
    ): Boolean {
        if (token.isBlank() || unitIds.isEmpty()) return false
        return try {
            unitIds.all { redis.opsForValue().get(key(restaurantId, it, seatingAt)) == token }
        } catch (e: Exception) {
            log.warn("hold store unavailable; accepting the offer unverified", e)
            true
        }
    }

    fun release(
        restaurantId: UUID,
        unitIds: List<UUID>,
        seatingAt: Instant,
        token: String,
    ) {
        runCatching {
            unitIds
                .map { key(restaurantId, it, seatingAt) }
                .filter { redis.opsForValue().get(it) == token }
                .forEach(redis::delete)
        }.onFailure { log.warn("hold release failed", it) }
    }

    private fun key(
        restaurantId: UUID,
        unitId: UUID,
        seatingAt: Instant,
    ) = "hold:$restaurantId:$unitId:${seatingAt.epochSecond}"

    companion object {
        const val TTL_SECONDS = 90
        val TTL: Duration = Duration.ofSeconds(TTL_SECONDS.toLong())
    }
}
