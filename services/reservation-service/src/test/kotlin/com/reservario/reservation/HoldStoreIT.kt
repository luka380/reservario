package com.reservario.reservation

import com.reservario.platform.testing.Containers
import com.reservario.reservation.infrastructure.HoldStore
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.data.redis.connection.RedisStandaloneConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Instant
import java.util.UUID
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The hold, and what it is allowed to stand for.
 *
 * `covers` decides whether a caller naming tables is *accepting an offer* or *assigning* —
 * the difference between a guest tapping a time and a host moving a party. Requiring the
 * assign permission for both made the guest booking flow impossible to complete, which the
 * end-to-end suite found and no unit test would have.
 */
@Tag("integration")
class HoldStoreIT {
    private val redis =
        StringRedisTemplate(
            LettuceConnectionFactory(RedisStandaloneConfiguration(Containers.redisHost(), Containers.redisPort()))
                .also { it.afterPropertiesSet() },
        ).also { it.afterPropertiesSet() }

    private val holds = HoldStore(redis)
    private val restaurantId = UUID.randomUUID()
    private val seatingAt: Instant = Instant.parse("2026-09-12T18:30:00Z")

    @BeforeEach
    fun clean() {
        redis.connectionFactory?.connection?.use { it.serverCommands().flushAll() }
    }

    @Test
    fun `a live hold covers exactly the units it was taken on`() {
        val units = listOf(UUID.randomUUID(), UUID.randomUUID())
        val token = holds.hold(restaurantId, units, seatingAt)
        assertNotNull(token)

        assertTrue(holds.covers(restaurantId, units, seatingAt, token))
    }

    @Test
    fun `a hold does not cover a unit it was not taken on`() {
        val held = listOf(UUID.randomUUID())
        val token = holds.hold(restaurantId, held, seatingAt)!!

        // Otherwise a guest could hold the smallest table and book the largest.
        assertFalse(holds.covers(restaurantId, held + UUID.randomUUID(), seatingAt, token))
    }

    @Test
    fun `a hold does not cover another time`() {
        val units = listOf(UUID.randomUUID())
        val token = holds.hold(restaurantId, units, seatingAt)!!

        assertFalse(holds.covers(restaurantId, units, seatingAt.plusSeconds(1800), token))
    }

    @Test
    fun `someone else's token does not cover your hold`() {
        val units = listOf(UUID.randomUUID())
        holds.hold(restaurantId, units, seatingAt)

        assertFalse(holds.covers(restaurantId, units, seatingAt, UUID.randomUUID().toString()))
    }

    @Test
    fun `no token covers nothing`() {
        assertFalse(holds.covers(restaurantId, listOf(UUID.randomUUID()), seatingAt, ""))
    }

    @Test
    fun `a released hold no longer covers`() {
        val units = listOf(UUID.randomUUID())
        val token = holds.hold(restaurantId, units, seatingAt)!!

        holds.release(restaurantId, units, seatingAt, token)

        assertFalse(holds.covers(restaurantId, units, seatingAt, token))
    }

    @Test
    fun `a second hold on the same unit is refused, all or nothing`() {
        val shared = UUID.randomUUID()
        val other = UUID.randomUUID()
        holds.hold(restaurantId, listOf(shared), seatingAt)

        assertNull(holds.hold(restaurantId, listOf(other, shared), seatingAt))
        // The half it managed to take is given back: half a merge is no use to anyone.
        assertNotNull(holds.hold(restaurantId, listOf(other), seatingAt))
    }
}
