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
 * Keeps a table for a guest while they fill in the form.
 *
 * Advisory: the exclusion constraint decides who gets the table. Without Redis there are no holds,
 * and one of two guests after the same table finds out at the last step.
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
     * Whether [token] is the live hold on every one of [unitIds] at that moment, which tells a guest
     * taking the table they were offered from one who names a table of their own.
     *
     * True when Redis cannot be reached, as [hold] gives out tokens then too.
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
