package com.reservario.reservation

import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.SQLException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The exclusion constraint, tested directly.
 *
 * Everything else in this service is built on the assumption that the database will refuse
 * an overlapping booking, so that assumption is checked against a real PostgreSQL rather
 * than trusted.
 */
@Tag("integration")
class OccupancySchemaIT {
    private val jdbc =
        JdbcClient.create(
            Containers.migrated("occupancy_schema_it", "classpath:db/shared", "classpath:db/migration"),
        )

    private val restaurantId = UUID.randomUUID()

    private fun occupy(
        unitId: UUID,
        from: String,
        to: String,
        state: String = "ACTIVE",
        kind: String = "RESERVATION",
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO table_occupancy (id, restaurant_id, table_unit_id, period, kind, state)
                VALUES (:id, :restaurant, :unit,
                        tstzrange(CAST(:from AS timestamptz), CAST(:to AS timestamptz), '[)'), :kind, :state)
                """.trimIndent(),
            ).param("id", id)
            .param("restaurant", restaurantId)
            .param("unit", unitId)
            .param("from", from)
            .param("to", to)
            .param("kind", kind)
            .param("state", state)
            .update()
        return id
    }

    private fun assertExclusionViolation(block: () -> Unit) {
        val failure = assertFailsWith<DataIntegrityViolationException> { block() }
        val sqlState =
            generateSequence(failure as Throwable) { it.cause }
                .filterIsInstance<SQLException>()
                .firstOrNull()
                ?.sqlState
        assertEquals("23P01", sqlState, "expected exclusion_violation, got $sqlState")
    }

    @Test
    fun `two overlapping bookings on one unit cannot both exist`() {
        val unit = UUID.randomUUID()
        occupy(unit, "2026-09-12 19:00+02", "2026-09-12 20:45+02")

        assertExclusionViolation { occupy(unit, "2026-09-12 20:00+02", "2026-09-12 21:00+02") }
    }

    @Test
    fun `a booking that merely touches another is fine`() {
        val unit = UUID.randomUUID()
        occupy(unit, "2026-09-12 18:00+02", "2026-09-12 19:45+02")

        // 19:45 to 21:30 starts exactly when the previous booking ends. Half-open ranges make
        // this the common case, not an edge case: tables turn over.
        occupy(unit, "2026-09-12 19:45+02", "2026-09-12 21:30+02")

        assertEquals(2, activeCount(unit))
    }

    @Test
    fun `overlapping bookings on different units are fine`() {
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()

        occupy(first, "2026-09-12 19:00+02", "2026-09-12 20:45+02")
        occupy(second, "2026-09-12 19:00+02", "2026-09-12 20:45+02")

        assertEquals(1, activeCount(first))
        assertEquals(1, activeCount(second))
    }

    @Test
    fun `a released booking does not block a new one`() {
        val unit = UUID.randomUUID()
        val cancelled = occupy(unit, "2026-09-12 19:00+02", "2026-09-12 20:45+02")
        jdbc
            .sql("UPDATE table_occupancy SET state = 'RELEASED', released_at = now() WHERE id = :id")
            .param("id", cancelled)
            .update()

        // Cancelling frees the table immediately; the row stays for the history.
        occupy(unit, "2026-09-12 19:30+02", "2026-09-12 21:15+02")

        assertEquals(1, activeCount(unit))
        assertEquals(2, totalCount(unit))
    }

    @Test
    fun `a maintenance block stops a booking just as a reservation would`() {
        val unit = UUID.randomUUID()
        occupy(unit, "2026-09-12 18:00+02", "2026-09-12 23:00+02", kind = "BLOCK")

        assertExclusionViolation { occupy(unit, "2026-09-12 19:00+02", "2026-09-12 20:45+02") }
    }

    @Test
    fun `a booking that ends before it starts is refused`() {
        val unit = UUID.randomUUID()

        // PostgreSQL refuses this while building the range, before ck_period_forward is ever
        // consulted; the check constraint still guards a range assembled some other way.
        val failure =
            assertFailsWith<DataAccessException> {
                occupy(unit, "2026-09-12 21:00+02", "2026-09-12 19:00+02")
            }

        assertTrue(
            failure.message.orEmpty().contains("lower bound must be less than or equal to range upper bound") ||
                failure.message.orEmpty().contains("ck_period_forward"),
            "unexpected rejection: ${failure.message}",
        )
    }

    @Test
    fun `the check constraint refuses a backwards range built without the constructor`() {
        val unit = UUID.randomUUID()

        val failure =
            assertFailsWith<DataIntegrityViolationException> {
                jdbc
                    .sql(
                        """
                        INSERT INTO table_occupancy (id, restaurant_id, table_unit_id, period, kind)
                        VALUES (:id, :restaurant, :unit, 'empty'::tstzrange, 'RESERVATION')
                        """.trimIndent(),
                    ).param("id", Uuid7.generate())
                    .param("restaurant", restaurantId)
                    .param("unit", unit)
                    .update()
            }

        assertTrue(failure.message.orEmpty().contains("ck_period_forward"))
    }

    @Test
    fun `a booking wholly inside another is refused`() {
        val unit = UUID.randomUUID()
        occupy(unit, "2026-09-12 18:00+02", "2026-09-12 23:00+02")

        assertExclusionViolation { occupy(unit, "2026-09-12 19:00+02", "2026-09-12 20:00+02") }
    }

    @Test
    fun `a booking that wholly contains another is refused`() {
        val unit = UUID.randomUUID()
        occupy(unit, "2026-09-12 19:00+02", "2026-09-12 20:00+02")

        assertExclusionViolation { occupy(unit, "2026-09-12 18:00+02", "2026-09-12 23:00+02") }
    }

    @Test
    fun `the same party may hold two units at once, which is what a merge is`() {
        val t5 = UUID.randomUUID()
        val t6 = UUID.randomUUID()

        occupy(t5, "2026-09-12 19:00+02", "2026-09-12 21:00+02")
        occupy(t6, "2026-09-12 19:00+02", "2026-09-12 21:00+02")

        assertEquals(1, activeCount(t5))
        assertEquals(1, activeCount(t6))
    }

    @Test
    fun `two parties may hold different halves of one divided table`() {
        val halfA = UUID.randomUUID()
        val halfB = UUID.randomUUID()

        occupy(halfA, "2026-09-12 19:00+02", "2026-09-12 21:00+02")
        occupy(halfB, "2026-09-12 19:00+02", "2026-09-12 21:00+02")

        // Dividing needs no new mechanism: the halves are simply different units.
        assertEquals(1, activeCount(halfA))
        assertEquals(1, activeCount(halfB))
    }

    private fun activeCount(unit: UUID) =
        jdbc
            .sql("SELECT count(*) FROM table_occupancy WHERE table_unit_id = :id AND state = 'ACTIVE'")
            .param("id", unit)
            .query(Int::class.java)
            .single()

    private fun totalCount(unit: UUID) =
        jdbc
            .sql("SELECT count(*) FROM table_occupancy WHERE table_unit_id = :id")
            .param("id", unit)
            .query(Int::class.java)
            .single()
}
