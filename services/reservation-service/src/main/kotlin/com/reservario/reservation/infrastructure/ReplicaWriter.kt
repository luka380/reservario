package com.reservario.reservation.infrastructure

import com.reservario.contracts.restaurant.v1.Area
import com.reservario.contracts.restaurant.v1.BusinessDay
import com.reservario.contracts.restaurant.v1.Combination
import com.reservario.contracts.restaurant.v1.Restaurant
import com.reservario.contracts.restaurant.v1.Table
import com.reservario.contracts.restaurant.v1.TurnTimeBand
import com.reservario.platform.core.sql.SqlArrays
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The only writer of the `rep_*` tables.
 *
 * Every method is an upsert keyed on the owning service's id, so replaying the topic from the
 * beginning rebuilds the replica exactly — which is the repair procedure when a projection
 * drifts, and the reason no bespoke repair tooling is needed.
 */
@Repository
class ReplicaWriter(
    private val jdbc: JdbcClient,
) {
    fun upsertRestaurant(restaurant: Restaurant) {
        jdbc
            .sql(
                """
                INSERT INTO rep_restaurant (id, name, timezone, currency, booking_horizon_days,
                                            min_party_size, max_party_size, status, phone, updated_at)
                VALUES (:id, :name, :tz, :currency, :horizon, :minParty, :maxParty, :status, :phone, now())
                ON CONFLICT (id) DO UPDATE
                SET name = excluded.name, timezone = excluded.timezone, currency = excluded.currency,
                    booking_horizon_days = excluded.booking_horizon_days,
                    min_party_size = excluded.min_party_size, max_party_size = excluded.max_party_size,
                    status = excluded.status, phone = excluded.phone, updated_at = now()
                """.trimIndent(),
            ).param("id", uuid(restaurant.id.value))
            .param("name", restaurant.name)
            .param("tz", restaurant.timezone.ifBlank { "Europe/Belgrade" })
            .param("currency", restaurant.currency.ifBlank { "RSD" })
            .param("horizon", restaurant.bookingHorizonDays.takeIf { it > 0 } ?: DEFAULT_HORIZON)
            .param("minParty", restaurant.minPartySize.takeIf { it > 0 } ?: 1)
            .param("maxParty", restaurant.maxPartySize.takeIf { it > 0 } ?: DEFAULT_MAX_PARTY)
            .param("status", restaurant.status.ifBlank { "ACTIVE" })
            .param("phone", restaurant.phone.ifBlank { null })
            .update()
    }

    fun upsertArea(
        restaurantId: UUID,
        area: Area,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO rep_dining_area (id, restaurant_id, name, status)
                VALUES (:id, :restaurant, :name, :status)
                ON CONFLICT (id) DO UPDATE SET name = excluded.name, status = excluded.status
                """.trimIndent(),
            ).param("id", uuid(area.id.value))
            .param("restaurant", restaurantId)
            .param("name", area.name)
            .param("status", area.status.ifBlank { "ACTIVE" })
            .update()
    }

    /**
     * A table and its units arrive together.
     *
     * A split is one event, so the replica never sees a table whose halves do not yet exist —
     * which would look, for a moment, like a table nobody can book.
     */
    fun upsertTable(
        restaurantId: UUID,
        table: Table,
    ) {
        val tableId = uuid(table.id.value)
        jdbc
            .sql(
                """
                INSERT INTO rep_dining_table (id, restaurant_id, area_id, label, seats_min, seats_max,
                                              combinable, divisible, status)
                VALUES (:id, :restaurant, :area, :label, :seatsMin, :seatsMax, :combinable, :divisible, :status)
                ON CONFLICT (id) DO UPDATE
                SET area_id = excluded.area_id, label = excluded.label, seats_min = excluded.seats_min,
                    seats_max = excluded.seats_max, combinable = excluded.combinable,
                    divisible = excluded.divisible, status = excluded.status
                """.trimIndent(),
            ).param("id", tableId)
            .param("restaurant", restaurantId)
            .param(
                "area",
                table.areaId.value
                    .takeIf(String::isNotBlank)
                    ?.let(UUID::fromString),
            ).param("label", table.label)
            .param("seatsMin", table.seatsMin.takeIf { it > 0 } ?: 1)
            .param("seatsMax", table.seatsMax)
            .param("combinable", table.combinable)
            .param("divisible", table.divisible)
            .param("status", table.status.ifBlank { "ACTIVE" })
            .update()

        // Units missing from the event have been retired upstream; mark them so rather than
        // deleting, because a reservation still points at them.
        val present = table.unitsList.map { uuid(it.id.value) }
        jdbc
            .sql(
                """
                UPDATE rep_table_unit SET status = 'RETIRED'
                WHERE table_id = :table AND NOT (id = ANY(CAST(:present AS uuid[])))
                """.trimIndent(),
            ).param("table", tableId)
            .param("present", SqlArrays.uuids(present))
            .update()

        table.unitsList.forEach { unit ->
            jdbc
                .sql(
                    """
                    INSERT INTO rep_table_unit (id, table_id, restaurant_id, label, seats, status)
                    VALUES (:id, :table, :restaurant, :label, :seats, :status)
                    ON CONFLICT (id) DO UPDATE
                    SET label = excluded.label, seats = excluded.seats, status = excluded.status
                    """.trimIndent(),
                ).param("id", uuid(unit.id.value))
                .param("table", tableId)
                .param("restaurant", restaurantId)
                .param("label", unit.label)
                .param("seats", unit.seats)
                .param("status", unit.status.ifBlank { "ACTIVE" })
                .update()
        }
    }

    fun retireTable(tableId: UUID) {
        jdbc.sql("UPDATE rep_dining_table SET status = 'RETIRED' WHERE id = :id").param("id", tableId).update()
        jdbc.sql("UPDATE rep_table_unit SET status = 'RETIRED' WHERE table_id = :id").param("id", tableId).update()
    }

    fun upsertCombination(
        restaurantId: UUID,
        combination: Combination,
    ) {
        val id = uuid(combination.id.value)
        jdbc
            .sql(
                """
                INSERT INTO rep_table_combination (id, restaurant_id, label, seats_min, seats_max, auto_assignable, status)
                VALUES (:id, :restaurant, :label, :min, :max, :auto, :status)
                ON CONFLICT (id) DO UPDATE
                SET label = excluded.label, seats_min = excluded.seats_min, seats_max = excluded.seats_max,
                    auto_assignable = excluded.auto_assignable, status = excluded.status
                """.trimIndent(),
            ).param("id", id)
            .param("restaurant", restaurantId)
            .param("label", combination.label)
            .param("min", combination.seatsMin)
            .param("max", combination.seatsMax)
            .param("auto", combination.autoAssignable)
            .param("status", combination.status.ifBlank { "ACTIVE" })
            .update()

        jdbc.sql("DELETE FROM rep_table_combination_member WHERE combination_id = :id").param("id", id).update()
        combination.tableUnitIdsList.forEach { unitId ->
            jdbc
                .sql("INSERT INTO rep_table_combination_member (combination_id, table_unit_id) VALUES (:c, :u)")
                .param("c", id)
                .param("u", uuid(unitId.value))
                .update()
        }
    }

    fun replaceTurnTimes(
        restaurantId: UUID,
        bands: List<TurnTimeBand>,
    ) {
        jdbc.sql("DELETE FROM rep_turn_time_rule WHERE restaurant_id = :id").param("id", restaurantId).update()
        bands.forEach { band ->
            jdbc
                .sql(
                    """
                    INSERT INTO rep_turn_time_rule (restaurant_id, party_range, minutes)
                    VALUES (:restaurant, int4range(:min, :maxExclusive, '[)'), :minutes)
                    ON CONFLICT DO NOTHING
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .param("min", band.minParty)
                .param("maxExclusive", band.maxParty + 1)
                .param("minutes", band.minutes)
                .update()
        }
    }

    fun upsertBusinessDay(
        restaurantId: UUID,
        day: BusinessDay,
    ) {
        val id = uuid(day.id.value)
        val date = LocalDate.of(day.date.year, day.date.month, day.date.day)
        jdbc
            .sql(
                """
                INSERT INTO rep_business_day (id, restaurant_id, business_date, status)
                VALUES (:id, :restaurant, :date, :status)
                ON CONFLICT (restaurant_id, business_date) DO UPDATE SET status = excluded.status
                """.trimIndent(),
            ).param("id", id)
            .param("restaurant", restaurantId)
            .param("date", java.sql.Date.valueOf(date))
            .param("status", day.status)
            .update()

        val storedId =
            jdbc
                .sql("SELECT id FROM rep_business_day WHERE restaurant_id = :restaurant AND business_date = :date")
                .param("restaurant", restaurantId)
                .param("date", java.sql.Date.valueOf(date))
                .query(UUID::class.java)
                .single()

        replaceWindows(storedId, day)
        replaceExceptions(storedId, day)
    }

    private fun replaceWindows(
        storedId: UUID,
        day: BusinessDay,
    ) {
        jdbc.sql("DELETE FROM rep_business_day_window WHERE business_day_id = :id").param("id", storedId).update()
        day.windowsList.forEach { window ->
            val windowId = UUID.randomUUID()
            jdbc
                .sql(
                    """
                    INSERT INTO rep_business_day_window (id, business_day_id, name, opens_at, closes_at,
                                                         last_seating_at, slot_mode, slot_interval_minutes,
                                                         max_covers_per_interval)
                    VALUES (:id, :day, :name, :opens, :closes, :lastSeating, :mode, :interval, :covers)
                    """.trimIndent(),
                ).param("id", windowId)
                .param("day", storedId)
                .param("name", window.name)
                .param("opens", Timestamp.from(instant(window.opensAt.seconds, window.opensAt.nanos)))
                .param("closes", Timestamp.from(instant(window.closesAt.seconds, window.closesAt.nanos)))
                .param("lastSeating", Timestamp.from(instant(window.lastSeatingAt.seconds, window.lastSeatingAt.nanos)))
                .param("mode", window.slotMode.ifBlank { "FIXED" })
                .param("interval", window.slotIntervalMinutes.takeIf { it > 0 } ?: DEFAULT_INTERVAL)
                .param("covers", window.maxCoversPerInterval.takeIf { it > 0 })
                .update()
            window.areaIdsList.forEach { areaId ->
                jdbc
                    .sql("INSERT INTO rep_business_day_window_area (window_id, area_id) VALUES (:w, :a)")
                    .param("w", windowId)
                    .param("a", uuid(areaId.value))
                    .update()
            }
        }
    }

    private fun replaceExceptions(
        storedId: UUID,
        day: BusinessDay,
    ) {
        jdbc.sql("DELETE FROM rep_table_exception WHERE business_day_id = :id").param("id", storedId).update()
        day.exceptionsList.forEach { exception ->
            jdbc
                .sql(
                    """
                    INSERT INTO rep_table_exception (business_day_id, table_id, kind, effective_from)
                    VALUES (:day, :table, :kind, :from)
                    ON CONFLICT (business_day_id, table_id) DO UPDATE
                    SET kind = excluded.kind, effective_from = excluded.effective_from
                    """.trimIndent(),
                ).param("day", storedId)
                .param("table", uuid(exception.tableId.value))
                .param("kind", exception.kind)
                .param(
                    "from",
                    if (exception.hasEffectiveFrom()) {
                        Timestamp.from(instant(exception.effectiveFrom.seconds, exception.effectiveFrom.nanos))
                    } else {
                        null
                    },
                ).update()
        }
    }

    private fun uuid(value: String): UUID = UUID.fromString(value)

    private fun instant(
        seconds: Long,
        nanos: Int,
    ): Instant = Instant.ofEpochSecond(seconds, nanos.toLong())

    private companion object {
        const val DEFAULT_HORIZON = 60
        const val DEFAULT_MAX_PARTY = 20
        const val DEFAULT_INTERVAL = 30
    }
}
