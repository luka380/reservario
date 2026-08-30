package com.reservario.restaurant

import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.postgresql.util.PSQLException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The constraints are the design; they get tested like any other behaviour. */
@Tag("integration")
class RestaurantSchemaIT {
    private val jdbc =
        JdbcClient.create(
            Containers.migrated("restaurant_schema_it", "classpath:db/shared", "classpath:db/migration"),
        )

    private val restaurantId = newRestaurant()

    private fun newRestaurant(): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO restaurant (id, slug, name, owner_user_id)
                VALUES (:id, :slug, 'Test', :owner)
                """.trimIndent(),
            ).param("id", id)
            // The leading characters of a v7 uuid are its millisecond timestamp, so they are
            // not distinct enough for a slug; the trailing characters are the random part.
            .param("slug", "test-" + id.toString().takeLast(8))
            .param("owner", UUID.randomUUID())
            .update()
        return id
    }

    private fun newTable(
        label: String,
        seats: Int = 4,
        divisible: Boolean = false,
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO dining_table (id, restaurant_id, label, seats_min, seats_max, divisible)
                VALUES (:id, :restaurant, :label, 1, :seats, :divisible)
                """.trimIndent(),
            ).param("id", id)
            .param("restaurant", restaurantId)
            .param("label", label)
            .param("seats", seats)
            .param("divisible", divisible)
            .update()
        return id
    }

    private fun newUnit(
        tableId: UUID,
        label: String = "whole",
        seats: Int = 4,
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO table_unit (id, table_id, restaurant_id, label, seats)
                VALUES (:id, :table, :restaurant, :label, :seats)
                """.trimIndent(),
            ).param("id", id)
            .param("table", tableId)
            .param("restaurant", restaurantId)
            .param("label", label)
            .param("seats", seats)
            .update()
        return id
    }

    private fun newStaff(): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO staff_member (id, restaurant_id, user_id, display_name, position)
                VALUES (:id, :restaurant, :user, 'Marko Petrović', 'SERVER')
                """.trimIndent(),
            ).param("id", id)
            .param("restaurant", restaurantId)
            .param("user", UUID.randomUUID())
            .update()
        return id
    }

    private fun newShift(
        staffId: UUID,
        from: String,
        to: String,
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO shift (id, restaurant_id, staff_id, business_date, period, position)
                VALUES (:id, :restaurant, :staff, DATE '2026-09-12',
                        tstzrange(CAST(:from AS timestamptz), CAST(:to AS timestamptz), '[)'), 'SERVER')
                """.trimIndent(),
            ).param("id", id)
            .param("restaurant", restaurantId)
            .param("staff", staffId)
            .param("from", from)
            .param("to", to)
            .update()
        return id
    }

    private fun assertViolates(
        constraint: String,
        block: () -> Unit,
    ) {
        val failure = assertFailsWith<DataIntegrityViolationException> { block() }
        val psql =
            generateSequence(failure as Throwable) { it.cause }
                .filterIsInstance<PSQLException>()
                .firstOrNull()
        val actual = psql?.serverErrorMessage?.constraint ?: failure.message.orEmpty()
        assertTrue(actual.contains(constraint), "expected '$constraint' to reject the write, got '$actual'")
    }

    // ---- floor plan --------------------------------------------------------

    @Test
    fun `table labels are unique within a restaurant`() {
        newTable("T12")

        assertViolates("dining_table_restaurant_id_label_key") { newTable("T12") }
    }

    @Test
    fun `a table cannot seat fewer than its minimum`() {
        assertViolates("ck_seats") {
            jdbc
                .sql(
                    """
                    INSERT INTO dining_table (id, restaurant_id, label, seats_min, seats_max)
                    VALUES (:id, :restaurant, 'BAD', 8, 4)
                    """.trimIndent(),
                ).param("id", Uuid7.generate())
                .param("restaurant", restaurantId)
                .update()
        }
    }

    @Test
    fun `unit labels are unique within a table`() {
        val table = newTable("T20", seats = 12, divisible = true)
        newUnit(table, "A", 6)

        assertViolates("table_unit_table_id_label_key") { newUnit(table, "A", 6) }
    }

    @Test
    fun `a divided table keeps both halves`() {
        val table = newTable("T21", seats = 12, divisible = true)
        newUnit(table, "A", 6)
        newUnit(table, "B", 6)

        val seats =
            jdbc
                .sql("SELECT coalesce(sum(seats), 0) FROM table_unit WHERE table_id = :id")
                .param("id", table)
                .query(Int::class.java)
                .single()
        assertEquals(12, seats)
    }

    @Test
    fun `a combination may declare more seats than its parts`() {
        val t5 = newTable("T5")
        val t6 = newTable("T6")
        val combination = Uuid7.generate()

        // Two four-tops pushed together seat ten, not eight; that is the whole point.
        jdbc
            .sql(
                """
                INSERT INTO table_combination (id, restaurant_id, label, seats_min, seats_max)
                VALUES (:id, :restaurant, 'T5+T6', 5, 10)
                """.trimIndent(),
            ).param("id", combination)
            .param("restaurant", restaurantId)
            .update()
        listOf(newUnit(t5), newUnit(t6)).forEach { unit ->
            jdbc
                .sql("INSERT INTO table_combination_member (combination_id, table_unit_id) VALUES (:c, :u)")
                .param("c", combination)
                .param("u", unit)
                .update()
        }

        val members =
            jdbc
                .sql("SELECT count(*) FROM table_combination_member WHERE combination_id = :id")
                .param("id", combination)
                .query(Int::class.java)
                .single()
        assertEquals(2, members)
    }

    // ---- staff -------------------------------------------------------------

    @Test
    fun `one person cannot work two overlapping shifts`() {
        val staff = newStaff()
        newShift(staff, "2026-09-12 16:00+02", "2026-09-12 23:00+02")

        assertViolates("ex_no_double_shift") {
            newShift(staff, "2026-09-12 18:00+02", "2026-09-13 01:00+02")
        }
    }

    @Test
    fun `back-to-back shifts are fine`() {
        val staff = newStaff()
        newShift(staff, "2026-09-12 08:00+02", "2026-09-12 16:00+02")

        newShift(staff, "2026-09-12 16:00+02", "2026-09-12 23:00+02")
    }

    @Test
    fun `two servers cannot cover the same table at the same time`() {
        val table = newTable("T30")
        val shiftA = newShift(newStaff(), "2026-09-12 16:00+02", "2026-09-12 23:00+02")
        val shiftB = newShift(newStaff(), "2026-09-12 16:00+02", "2026-09-12 23:00+02")
        assign(shiftA, "TABLE", table, "2026-09-12 16:00+02", "2026-09-12 23:00+02")

        assertViolates("ex_one_server_per_scope") {
            assign(shiftB, "TABLE", table, "2026-09-12 18:00+02", "2026-09-12 20:00+02")
        }
    }

    @Test
    fun `a table can change hands between shifts`() {
        val table = newTable("T31")
        val shiftA = newShift(newStaff(), "2026-09-12 08:00+02", "2026-09-12 16:00+02")
        val shiftB = newShift(newStaff(), "2026-09-12 16:00+02", "2026-09-12 23:00+02")

        assign(shiftA, "TABLE", table, "2026-09-12 08:00+02", "2026-09-12 16:00+02")
        assign(shiftB, "TABLE", table, "2026-09-12 16:00+02", "2026-09-12 23:00+02")
    }

    private fun assign(
        shiftId: UUID,
        scopeType: String,
        scopeId: UUID,
        from: String,
        to: String,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO staff_assignment (id, restaurant_id, shift_id, scope_type, scope_id, period, created_by)
                VALUES (:id, :restaurant, :shift, :scopeType, :scopeId,
                        tstzrange(CAST(:from AS timestamptz), CAST(:to AS timestamptz), '[)'), :by)
                """.trimIndent(),
            ).param("id", Uuid7.generate())
            .param("restaurant", restaurantId)
            .param("shift", shiftId)
            .param("scopeType", scopeType)
            .param("scopeId", scopeId)
            .param("from", from)
            .param("to", to)
            .param("by", UUID.randomUUID())
            .update()
    }

    // ---- schedule ----------------------------------------------------------

    private fun newPlan(name: String): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql("INSERT INTO schedule_plan (id, restaurant_id, name) VALUES (:id, :restaurant, :name)")
            .param("id", id)
            .param("restaurant", restaurantId)
            .param("name", name)
            .update()
        return id
    }

    @Test
    fun `a weekly rule may not name a single date`() {
        val plan = newPlan("weekly-shape")

        assertViolates("ck_recurrence_shape") {
            jdbc
                .sql(
                    """
                    INSERT INTO schedule_rule (id, plan_id, recurrence, weekday_mask, specific_date)
                    VALUES (:id, :plan, 'WEEKLY', 31, DATE '2026-12-31')
                    """.trimIndent(),
                ).param("id", Uuid7.generate())
                .param("plan", plan)
                .update()
        }
    }

    @Test
    fun `a date range must move forward`() {
        val plan = newPlan("range-shape")

        assertViolates("ck_recurrence_shape") {
            jdbc
                .sql(
                    """
                    INSERT INTO schedule_rule (id, plan_id, recurrence, range_from, range_to)
                    VALUES (:id, :plan, 'DATE_RANGE', DATE '2026-09-30', DATE '2026-09-01')
                    """.trimIndent(),
                ).param("id", Uuid7.generate())
                .param("plan", plan)
                .update()
        }
    }

    @Test
    fun `turn time bands may not overlap`() {
        insertBand(1, 4, 90)

        assertViolates("ex_no_overlapping_bands") { insertBand(3, 6, 120) }
    }

    @Test
    fun `adjacent turn time bands are fine`() {
        insertBand(1, 2, 90)

        insertBand(3, 6, 120)
    }

    private fun insertBand(
        minParty: Int,
        maxParty: Int,
        minutes: Int,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO turn_time_rule (id, restaurant_id, party_range, minutes)
                VALUES (:id, :restaurant, int4range(:min, :maxExclusive, '[)'), :minutes)
                """.trimIndent(),
            ).param("id", Uuid7.generate())
            .param("restaurant", restaurantId)
            .param("min", minParty)
            .param("maxExclusive", maxParty + 1)
            .param("minutes", minutes)
            .update()
    }

    @Test
    fun `a business day window cannot close before it opens`() {
        val day = newBusinessDay()

        assertViolates("ck_window_bounds") {
            jdbc
                .sql(
                    """
                    INSERT INTO business_day_window
                        (id, business_day_id, name, opens_at, closes_at, last_seating_at, slot_mode, slot_interval_minutes)
                    VALUES (:id, :day, 'Bad', CAST(:opens AS timestamptz), CAST(:closes AS timestamptz),
                            CAST(:closes AS timestamptz), 'FIXED', 30)
                    """.trimIndent(),
                ).param("id", Uuid7.generate())
                .param("day", day)
                .param("opens", "2026-09-12 22:00+02")
                .param("closes", "2026-09-12 18:00+02")
                .update()
        }
    }

    @Test
    fun `a restaurant has at most one row per business date`() {
        newBusinessDay()

        assertViolates("business_day_restaurant_id_business_date_key") { newBusinessDay() }
    }

    private fun newBusinessDay(): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO business_day (id, restaurant_id, business_date, source, status)
                VALUES (:id, :restaurant, DATE '2026-09-12', 'MATERIALIZED', 'OPEN')
                """.trimIndent(),
            ).param("id", id)
            .param("restaurant", restaurantId)
            .update()
        return id
    }
}
