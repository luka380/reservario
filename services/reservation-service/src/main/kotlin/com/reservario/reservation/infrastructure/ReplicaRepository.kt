package com.reservario.reservation.infrastructure

import com.reservario.platform.core.sql.SqlArrays
import com.reservario.reservation.domain.BookableCombination
import com.reservario.reservation.domain.BookableUnit
import com.reservario.reservation.domain.ServiceWindow
import com.reservario.reservation.domain.TurnTime
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class ReplicaRestaurant(
    val id: UUID,
    val name: String,
    val timezone: String,
    val bookingHorizonDays: Int,
    val minPartySize: Int,
    val maxPartySize: Int,
    val status: String,
    val phone: String?,
) {
    val takesBookings get() = status == "ACTIVE"
}

data class ReplicaWindow(
    val name: String,
    val opensAt: Instant,
    val closesAt: Instant,
    val lastSeatingAt: Instant,
    val slotMode: String,
    val slotIntervalMinutes: Int,
    val maxCoversPerInterval: Int?,
    val areaIds: List<UUID>,
) {
    fun toService() = ServiceWindow(opensAt, lastSeatingAt, slotMode, slotIntervalMinutes, maxCoversPerInterval, areaIds.toSet())
}

data class ReplicaDay(
    val id: UUID,
    val date: LocalDate,
    val status: String,
    val windows: List<ReplicaWindow>,
    /** Tables out of service that day, and from when. */
    val closures: Map<UUID, Instant?>,
    /** Tables normally out of service that were brought back for that day. */
    val openedTables: Set<UUID> = emptySet(),
) {
    /** The tables that cannot be used at any point before [until]. */
    fun closedTablesBefore(until: Instant): Set<UUID> = closures.filterValues { it == null || it.isBefore(until) }.keys
}

/**
 * Reads the replica of restaurant-service's data.
 *
 * Read-only by design: only the Kafka consumer writes these tables, so a request handler can
 * never quietly diverge from the restaurant that owns the data.
 */
@Repository
class ReplicaRepository(
    private val jdbc: JdbcClient,
) {
    fun restaurant(id: UUID): ReplicaRestaurant? = find("SELECT * FROM rep_restaurant WHERE id = :id", id)

    /**
     * For a transaction that is about to add something here. News that the restaurant has closed
     * waits for it, and then finds what was added. Nobody else waits.
     */
    fun restaurantForChange(id: UUID): ReplicaRestaurant? = find("SELECT * FROM rep_restaurant WHERE id = :id FOR SHARE", id)

    /** Waits for everybody who is adding something at this restaurant, and keeps others from it. */
    fun lockRestaurant(id: UUID) {
        find("SELECT * FROM rep_restaurant WHERE id = :id FOR UPDATE", id)
    }

    private fun find(
        query: String,
        id: UUID,
    ): ReplicaRestaurant? =
        jdbc
            .sql(query)
            .param("id", id)
            .query { rs, _ ->
                ReplicaRestaurant(
                    id = rs.getObject("id", UUID::class.java),
                    name = rs.getString("name"),
                    timezone = rs.getString("timezone"),
                    bookingHorizonDays = rs.getInt("booking_horizon_days"),
                    minPartySize = rs.getInt("min_party_size"),
                    maxPartySize = rs.getInt("max_party_size"),
                    status = rs.getString("status"),
                    phone = rs.getString("phone"),
                )
            }.optional()
            .orElse(null)

    fun day(
        restaurantId: UUID,
        date: LocalDate,
    ): ReplicaDay? {
        val day =
            jdbc
                .sql("SELECT * FROM rep_business_day WHERE restaurant_id = :restaurant AND business_date = :date")
                .param("restaurant", restaurantId)
                .param("date", java.sql.Date.valueOf(date))
                .query { rs, _ ->
                    Triple(
                        rs.getObject("id", UUID::class.java),
                        rs.getDate("business_date").toLocalDate(),
                        rs.getString("status"),
                    )
                }.optional()
                .orElse(null) ?: return null

        val areas =
            jdbc
                .sql(
                    """
                    SELECT wa.window_id, wa.area_id FROM rep_business_day_window_area wa
                    JOIN rep_business_day_window w ON w.id = wa.window_id
                    WHERE w.business_day_id = :id
                    """.trimIndent(),
                ).param("id", day.first)
                .query { rs, _ -> rs.getObject("window_id", UUID::class.java) to rs.getObject("area_id", UUID::class.java) }
                .list()
                .groupBy({ it.first }, { it.second })

        val windows =
            jdbc
                .sql("SELECT * FROM rep_business_day_window WHERE business_day_id = :id ORDER BY opens_at")
                .param("id", day.first)
                .query { rs, _ ->
                    ReplicaWindow(
                        name = rs.getString("name"),
                        opensAt = rs.getTimestamp("opens_at").toInstant(),
                        closesAt = rs.getTimestamp("closes_at").toInstant(),
                        lastSeatingAt = rs.getTimestamp("last_seating_at").toInstant(),
                        slotMode = rs.getString("slot_mode"),
                        slotIntervalMinutes = rs.getInt("slot_interval_minutes"),
                        maxCoversPerInterval = rs.getObject("max_covers_per_interval")?.let { (it as Number).toInt() },
                        areaIds = areas[rs.getObject("id", UUID::class.java)].orEmpty(),
                    )
                }.list()

        val exceptions = exceptionsOn(day.first)
        return ReplicaDay(
            id = day.first,
            date = day.second,
            status = day.third,
            windows = windows,
            closures = exceptions.filter { it.kind == "CLOSED" }.associate { it.tableId to it.from },
            openedTables = exceptions.filter { it.kind == "ADDED" }.map { it.tableId }.toSet(),
        )
    }

    private data class TableExceptionRow(
        val tableId: UUID,
        val kind: String,
        val from: Instant?,
    )

    private fun exceptionsOn(dayId: UUID): List<TableExceptionRow> =
        jdbc
            .sql("SELECT table_id, kind, effective_from FROM rep_table_exception WHERE business_day_id = :id")
            .param("id", dayId)
            .query { rs, _ ->
                TableExceptionRow(
                    tableId = rs.getObject("table_id", UUID::class.java),
                    kind = rs.getString("kind"),
                    from = rs.getTimestamp("effective_from")?.toInstant(),
                )
            }.list()

    /** Makes bookings for one service take turns, for as long as this transaction lasts. */
    fun lockService(
        restaurantId: UUID,
        opensAt: Instant,
    ) {
        jdbc
            .sql(
                """
                SELECT w.id FROM rep_business_day_window w
                JOIN rep_business_day d ON d.id = w.business_day_id
                WHERE d.restaurant_id = :restaurant AND w.opens_at = :opens
                FOR UPDATE OF w
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("opens", java.sql.Timestamp.from(opensAt))
            .query(UUID::class.java)
            .list()
    }

    /**
     * Units with nothing active overlapping [from, to).
     *
     * This is the anti-join the availability projection is built from, and the fallback when
     * the projection is cold. The GiST index turns the overlap test into an index probe
     * rather than a scan.
     *
     * A table that was divided or put back together after it was booked still has its booking on
     * a piece that no longer exists, and that booking takes the whole table.
     */
    fun availableUnits(
        restaurantId: UUID,
        from: Instant,
        to: Instant,
        excludedTableIds: Set<UUID> = emptySet(),
        openedTableIds: Set<UUID> = emptySet(),
    ): List<BookableUnit> =
        jdbc
            .sql(
                """
                $UNITS
                  AND NOT (t.id = ANY(CAST(:excluded AS uuid[])))
                  AND NOT EXISTS (
                      SELECT 1 FROM table_occupancy o
                      JOIN rep_table_unit taken ON taken.id = o.table_unit_id
                      WHERE taken.table_id = u.table_id
                        AND (taken.id = u.id OR taken.status = 'RETIRED')
                        AND o.state = 'ACTIVE'
                        AND o.period && tstzrange(:from, :to, '[)')
                  )
                ORDER BY u.seats, t.label
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("opened", SqlArrays.uuids(openedTableIds))
            .param("from", java.sql.Timestamp.from(from))
            .param("to", java.sql.Timestamp.from(to))
            .param("excluded", SqlArrays.uuids(excludedTableIds))
            .query(::mapUnit)
            .list()

    /**
     * Every unit in use, regardless of what is booked. Used to tell "full" from "too big".
     *
     * A table out of service is not among them, unless it was brought back for the day in
     * question ([openedTableIds]).
     */
    fun allUnits(
        restaurantId: UUID,
        openedTableIds: Set<UUID> = emptySet(),
    ): List<BookableUnit> =
        jdbc
            .sql("$UNITS ORDER BY u.seats, t.label")
            .param("restaurant", restaurantId)
            .param("opened", SqlArrays.uuids(openedTableIds))
            .query(::mapUnit)
            .list()

    @Suppress("UNUSED_PARAMETER")
    private fun mapUnit(
        rs: ResultSet,
        rowNum: Int,
    ) = BookableUnit(
        unitId = rs.getObject("unit_id", UUID::class.java),
        tableId = rs.getObject("table_id", UUID::class.java),
        tableLabel = rs.getString("table_label"),
        unitLabel = rs.getString("unit_label"),
        areaId = rs.getObject("area_id", UUID::class.java),
        areaName = rs.getString("area_name"),
        seats = rs.getInt("seats"),
        tableSeatsMin = rs.getInt("seats_min"),
        combinable = rs.getBoolean("combinable"),
    )

    /** Which of [unitIds] are still part of this restaurant, whether or not guests may book them. */
    fun unitsHere(
        restaurantId: UUID,
        unitIds: Collection<UUID>,
    ): Set<UUID> =
        jdbc
            .sql(
                """
                SELECT u.id FROM rep_table_unit u JOIN rep_dining_table t ON t.id = u.table_id
                WHERE u.restaurant_id = :restaurant AND u.id = ANY(CAST(:ids AS uuid[]))
                  AND u.status = 'ACTIVE' AND t.status <> 'RETIRED'
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("ids", SqlArrays.uuids(unitIds))
            .query(UUID::class.java)
            .list()
            .filterNotNull()
            .toSet()

    fun combinations(restaurantId: UUID): List<BookableCombination> {
        val members =
            jdbc
                .sql(
                    """
                    SELECT m.combination_id, m.table_unit_id FROM rep_table_combination_member m
                    JOIN rep_table_combination c ON c.id = m.combination_id
                    WHERE c.restaurant_id = :restaurant
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .query { rs, _ ->
                    rs.getObject("combination_id", UUID::class.java) to rs.getObject("table_unit_id", UUID::class.java)
                }.list()
                .groupBy({ it.first }, { it.second })

        return jdbc
            .sql("SELECT * FROM rep_table_combination WHERE restaurant_id = :restaurant AND status = 'ACTIVE'")
            .param("restaurant", restaurantId)
            .query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                BookableCombination(
                    id = id,
                    label = rs.getString("label"),
                    unitIds = members[id].orEmpty(),
                    seatsMin = rs.getInt("seats_min"),
                    seatsMax = rs.getInt("seats_max"),
                    autoAssignable = rs.getBoolean("auto_assignable"),
                )
            }.list()
    }

    fun turnTimeBands(restaurantId: UUID): List<TurnTime.Band> =
        jdbc
            .sql(
                """
                SELECT lower(party_range) AS min_party, upper(party_range) - 1 AS max_party, minutes
                FROM rep_turn_time_rule WHERE restaurant_id = :restaurant ORDER BY lower(party_range)
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .query { rs, _ -> TurnTime.Band(rs.getInt("min_party"), rs.getInt("max_party"), rs.getInt("minutes")) }
            .list()

    fun unitLabels(unitIds: Collection<UUID>): Map<UUID, Pair<String, String>> =
        if (unitIds.isEmpty()) {
            emptyMap()
        } else {
            jdbc
                .sql(
                    """
                    SELECT u.id, t.label AS table_label, u.label AS unit_label
                    FROM rep_table_unit u JOIN rep_dining_table t ON t.id = u.table_id
                    WHERE u.id = ANY(CAST(:ids AS uuid[]))
                    """.trimIndent(),
                ).param("ids", SqlArrays.uuids(unitIds))
                .query { rs, _ ->
                    rs.getObject("id", UUID::class.java) to (rs.getString("table_label") to rs.getString("unit_label"))
                }.list()
                .toMap()
        }

    fun unitsOfTables(tableIds: Collection<UUID>): List<UUID> =
        if (tableIds.isEmpty()) {
            emptyList()
        } else {
            jdbc
                .sql("SELECT id FROM rep_table_unit WHERE table_id = ANY(CAST(:ids AS uuid[])) AND status = 'ACTIVE'")
                .param("ids", SqlArrays.uuids(tableIds))
                .query(UUID::class.java)
                .list()
                .filterNotNull()
        }

    private companion object {
        const val UNITS = """
            SELECT u.id AS unit_id, u.label AS unit_label, u.seats,
                   t.id AS table_id, t.label AS table_label, t.seats_min, t.combinable,
                   a.id AS area_id, coalesce(a.name, '') AS area_name
            FROM rep_table_unit u
            JOIN rep_dining_table t ON t.id = u.table_id
            LEFT JOIN rep_dining_area a ON a.id = t.area_id AND a.status = 'ACTIVE'
            WHERE u.restaurant_id = :restaurant AND u.status = 'ACTIVE'
              AND (t.status = 'ACTIVE' OR (t.status = 'OUT_OF_SERVICE' AND t.id = ANY(CAST(:opened AS uuid[]))))
        """
    }
}
