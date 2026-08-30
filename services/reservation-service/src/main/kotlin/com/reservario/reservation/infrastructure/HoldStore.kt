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
