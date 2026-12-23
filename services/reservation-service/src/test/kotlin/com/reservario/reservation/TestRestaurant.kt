package com.reservario.reservation

import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Seeds the replica the way the Kafka consumer would.
 *
 * reservation-service never writes these tables in production, so a test that wants a
 * restaurant to book against has to put one there directly — which is also a fair
 * reproduction of the service starting up with a replica already populated.
 */
class TestRestaurant(
    private val jdbc: JdbcClient,
    val timezone: String = "Europe/Belgrade",
    val date: LocalDate = LocalDate.now(ZoneId.of(timezone)).plusDays(1),
) {
    val id: UUID = UUID.randomUUID()
    val areaId: UUID = UUID.randomUUID()
    val seatingAt: Instant = date.atTime(19, 0).atZone(ZoneId.of(timezone)).toInstant()

    private val units = mutableMapOf<String, UUID>()

    fun unit(label: String): UUID = units.getValue(label)

    /** Set once the day exists, so a test can hang another service off it. */
    var businessDayId: UUID = UUID.randomUUID()
        private set

    /**
     * Adds another service to the day — lunch before the seeded dinner, say.
     *
     * A restaurant that serves twice has far more slots than one that serves once, which is
     * the case where a cap on candidate times starts deciding what a guest may book.
     */
    fun addWindow(
        name: String,
        opensAt: java.time.Instant,
        lastSeatingAt: java.time.Instant,
        slotIntervalMinutes: Int,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO rep_business_day_window (id, business_day_id, name, opens_at, closes_at,
                                                     last_seating_at, slot_mode, slot_interval_minutes)
                VALUES (:id, :day, :name, :opens, :closes, :lastSeating, 'FIXED', :interval)
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("day", businessDayId)
            .param("name", name)
            .param("opens", java.sql.Timestamp.from(opensAt))
            .param("closes", java.sql.Timestamp.from(lastSeatingAt.plus(Duration.ofHours(1))))
            .param("lastSeating", java.sql.Timestamp.from(lastSeatingAt))
            .param("interval", slotIntervalMinutes)
            .update()
    }

    fun seed() {
        jdbc
            .sql(
                """
                INSERT INTO rep_restaurant (id, name, timezone, booking_horizon_days, min_party_size, max_party_size)
                VALUES (:id, 'Kafana Tri Šešira', :tz, 60, 1, 20)
                """.trimIndent(),
            ).param("id", id)
            .param("tz", timezone)
            .update()
        jdbc
            .sql("INSERT INTO rep_dining_area (id, restaurant_id, name) VALUES (:id, :restaurant, 'Sala')")
            .param("id", areaId)
            .param("restaurant", id)
            .update()

        addTable("T1", seats = 2)
        addTable("T5", seats = 4)
        addTable("T6", seats = 4)
        addDividedTable("T20", halves = listOf("A" to 6, "B" to 6))
        addCombination("T5+T6", listOf("T5", "T6"), seatsMin = 5, seatsMax = 10)

        addDay(date)

        jdbc
            .sql(
                """
                INSERT INTO rep_turn_time_rule (restaurant_id, party_range, minutes) VALUES
                    (:restaurant, int4range(1, 3, '[)'), 90),
                    (:restaurant, int4range(3, 5, '[)'), 105),
                    (:restaurant, int4range(5, 21, '[)'), 120)
                """.trimIndent(),
            ).param("restaurant", id)
            .update()
    }

    /** Opens another evening like the first, and says when dinner is. */
    fun addDay(on: LocalDate): Instant {
        val dinner = on.atTime(19, 0).atZone(ZoneId.of(timezone)).toInstant()
        val dayId = UUID.randomUUID()
        jdbc
            .sql(
                """
                INSERT INTO rep_business_day (id, restaurant_id, business_date, status)
                VALUES (:id, :restaurant, :date, 'OPEN')
                """.trimIndent(),
            ).param("id", dayId)
            .param("restaurant", id)
            .param("date", java.sql.Date.valueOf(on))
            .update()
        jdbc
            .sql(
                """
                INSERT INTO rep_business_day_window (id, business_day_id, name, opens_at, closes_at,
                                                     last_seating_at, slot_mode, slot_interval_minutes)
                VALUES (:id, :day, 'Večera', :opens, :closes, :lastSeating, 'FIXED', 30)
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("day", dayId)
            .param("opens", java.sql.Timestamp.from(dinner.minus(Duration.ofHours(2))))
            .param("closes", java.sql.Timestamp.from(dinner.plus(Duration.ofHours(5))))
            .param("lastSeating", java.sql.Timestamp.from(dinner.plus(Duration.ofHours(4))))
            .update()
        if (on == date) businessDayId = dayId
        return dinner
    }

    private fun addTable(
        label: String,
        seats: Int,
    ) {
        val tableId = UUID.randomUUID()
        insertTable(tableId, label, seats, divisible = false)
        val unitId = UUID.randomUUID()
        insertUnit(unitId, tableId, "whole", seats)
        units[label] = unitId
    }

    private fun addDividedTable(
        label: String,
        halves: List<Pair<String, Int>>,
    ) {
        val tableId = UUID.randomUUID()
        insertTable(tableId, label, halves.sumOf { it.second }, divisible = true)
        halves.forEach { (unitLabel, seats) ->
            val unitId = UUID.randomUUID()
            insertUnit(unitId, tableId, unitLabel, seats)
            units["$label/$unitLabel"] = unitId
        }
    }

    private fun addCombination(
        label: String,
        tableLabels: List<String>,
        seatsMin: Int,
        seatsMax: Int,
    ) {
        val combinationId = UUID.randomUUID()
        jdbc
            .sql(
                """
                INSERT INTO rep_table_combination (id, restaurant_id, label, seats_min, seats_max)
                VALUES (:id, :restaurant, :label, :min, :max)
                """.trimIndent(),
            ).param("id", combinationId)
            .param("restaurant", id)
            .param("label", label)
            .param("min", seatsMin)
            .param("max", seatsMax)
            .update()
        tableLabels.forEach { tableLabel ->
            jdbc
                .sql("INSERT INTO rep_table_combination_member (combination_id, table_unit_id) VALUES (:c, :u)")
                .param("c", combinationId)
                .param("u", units.getValue(tableLabel))
                .update()
        }
    }

    private fun insertTable(
        tableId: UUID,
        label: String,
        seats: Int,
        divisible: Boolean,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO rep_dining_table (id, restaurant_id, area_id, label, seats_min, seats_max, divisible)
                VALUES (:id, :restaurant, :area, :label, 1, :seats, :divisible)
                """.trimIndent(),
            ).param("id", tableId)
            .param("restaurant", id)
            .param("area", areaId)
            .param("label", label)
            .param("seats", seats)
            .param("divisible", divisible)
            .update()
    }

    private fun insertUnit(
        unitId: UUID,
        tableId: UUID,
        label: String,
        seats: Int,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO rep_table_unit (id, table_id, restaurant_id, label, seats)
                VALUES (:id, :table, :restaurant, :label, :seats)
                """.trimIndent(),
            ).param("id", unitId)
            .param("table", tableId)
            .param("restaurant", id)
            .param("label", label)
            .param("seats", seats)
            .update()
    }

    companion object {
        val TABLES = listOf("T1", "T5", "T6", "T20/A", "T20/B")

        fun truncate(jdbc: JdbcClient) {
            jdbc
                .sql(
                    """
                    TRUNCATE table_occupancy, reservation_table_unit, reservation, guest, outbox_event,
                             rep_business_day_window_area, rep_business_day_window, rep_business_day,
                             rep_table_unit, rep_dining_table, rep_dining_area, rep_restaurant,
                             rep_turn_time_rule, rep_table_combination_member, rep_table_combination CASCADE
                    """.trimIndent(),
                ).update()
        }
    }
}
