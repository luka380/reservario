package com.reservario.reservation.infrastructure

import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** A table somebody is filling in the form for. */
data class Hold(
    val unitId: UUID,
    val seatingAt: Instant,
)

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
            index(restaurantId, unitIds, seatingAt, token)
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

    /**
     * What is being held at a restaurant right now, so a search does not offer it to the next
     * guest and the floor can show it.
     *
     * Read from an index beside the holds themselves: finding them by key pattern would mean
     * scanning the whole of Redis on every search.
     */
    fun active(restaurantId: UUID): List<Hold> =
        try {
            redis
                .opsForZSet()
                .rangeByScore(indexKey(restaurantId), now().toDouble(), Double.MAX_VALUE)
                .orEmpty()
                .filterNotNull()
                .mapNotNull(::holdFrom)
        } catch (e: Exception) {
            log.warn("hold store unavailable; showing availability without holds", e)
            emptyList()
        }

    private fun index(
        restaurantId: UUID,
        unitIds: List<UUID>,
        seatingAt: Instant,
        token: String,
    ) {
        val key = indexKey(restaurantId)
        val entries = redis.opsForZSet()
        entries.removeRangeByScore(key, 0.0, now().toDouble())
        unitIds.forEach { entries.add(key, member(it, seatingAt, token), (now() + TTL.toMillis()).toDouble()) }
        redis.expire(key, TTL.multipliedBy(2))
    }

    fun release(
        restaurantId: UUID,
        unitIds: List<UUID>,
        seatingAt: Instant,
        token: String,
    ) {
        runCatching {
            unitIds
                .filter { redis.opsForValue().get(key(restaurantId, it, seatingAt)) == token }
                .forEach {
                    redis.delete(key(restaurantId, it, seatingAt))
                    redis.opsForZSet().remove(indexKey(restaurantId), member(it, seatingAt, token))
                }
        }.onFailure { log.warn("hold release failed", it) }
    }

    private fun key(
        restaurantId: UUID,
        unitId: UUID,
        seatingAt: Instant,
    ) = "hold:$restaurantId:$unitId:${seatingAt.epochSecond}"

    private fun indexKey(restaurantId: UUID) = "holds:$restaurantId"

    private fun member(
        unitId: UUID,
        seatingAt: Instant,
        token: String,
    ) = "$unitId|${seatingAt.epochSecond}|$token"

    private fun holdFrom(member: String): Hold? {
        val (unit, at) = member.split('|').takeIf { it.size == MEMBER_PARTS } ?: return null
        return Hold(UUID.fromString(unit), Instant.ofEpochSecond(at.toLong()))
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        private const val MEMBER_PARTS = 3
        const val TTL_SECONDS = 90
        val TTL: Duration = Duration.ofSeconds(TTL_SECONDS.toLong())
    }
}
