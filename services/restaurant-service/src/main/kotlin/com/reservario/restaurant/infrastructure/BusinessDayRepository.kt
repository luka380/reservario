package com.reservario.restaurant.infrastructure

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.core.sql.SqlArrays
import com.reservario.restaurant.domain.DayStatus
import com.reservario.restaurant.domain.ResolvedDay
import com.reservario.restaurant.domain.ResolvedWindow
import com.reservario.restaurant.domain.SlotMode
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class DaySource {
    MATERIALIZED,
    OVERRIDE,
    TODAY_EDIT,
    ;

    /** A human decision about a specific date always beats the template. */
    val isHumanEdit: Boolean get() = this != MATERIALIZED
}

data class TableExceptionRow(
    val tableId: UUID,
    val kind: String,
    val effectiveFrom: Instant?,
    val reason: String?,
)

data class StoredDay(
    val id: UUID,
    val restaurantId: UUID,
    val date: LocalDate,
    val source: DaySource,
    val status: DayStatus,
    val resolvedRuleId: UUID?,
    val note: String?,
    val version: Int,
    val windows: List<ResolvedWindow>,
    val exceptions: List<TableExceptionRow>,
)

@Repository
class BusinessDayRepository(
    private val jdbc: JdbcClient,
) {
    fun find(
        restaurantId: UUID,
        date: LocalDate,
    ): StoredDay? =
        jdbc
            .sql("SELECT * FROM business_day WHERE restaurant_id = :restaurant AND business_date = :date")
            .param("restaurant", restaurantId)
            .param("date", java.sql.Date.valueOf(date))
            .query(::mapDay)
            .optional()
            .orElse(null)
            ?.let { withDetails(listOf(it)).single() }

    fun require(
        restaurantId: UUID,
        date: LocalDate,
    ): StoredDay = find(restaurantId, date) ?: throw DomainError.NotFound("business day", date.toString())

    fun list(
        restaurantId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): List<StoredDay> {
        val days =
            jdbc
                .sql(
                    """
                    SELECT * FROM business_day
                    WHERE restaurant_id = :restaurant AND business_date BETWEEN :from AND :to
                    ORDER BY business_date
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .param("from", java.sql.Date.valueOf(from))
                .param("to", java.sql.Date.valueOf(to))
                .query(::mapDay)
                .list()
        return withDetails(days)
    }

    /** Services and exceptions for all of them at once: a horizon is sixty days, not sixty queries. */
    private fun withDetails(days: List<StoredDay>): List<StoredDay> {
        if (days.isEmpty()) return days
        val ids = SqlArrays.uuids(days.map { it.id })
        val windows = windowsOf(ids)
        val exceptions = exceptionsOf(ids)
        return days.map { it.copy(windows = windows[it.id].orEmpty(), exceptions = exceptions[it.id].orEmpty()) }
    }

    /**
     * Writes a resolved day.
     *
     * Returns null without touching anything when the stored row was decided by a person:
     * re-materialising must never overwrite a manager's override or a staff edit to today.
     */
    fun saveMaterialized(
        restaurantId: UUID,
        day: ResolvedDay,
    ): StoredDay? {
        val existing = find(restaurantId, day.date)
        if (existing != null && existing.source.isHumanEdit) return null

        val id = existing?.id ?: Uuid7.generate()
        writeDay(DayRow(id, restaurantId, day.date, DaySource.MATERIALIZED, day.status, day.resolvedRuleId, day.note))
        replaceWindows(id, day.windows)
        return require(restaurantId, day.date)
    }

    fun saveHumanEdit(
        restaurantId: UUID,
        date: LocalDate,
        source: DaySource,
        status: DayStatus,
        note: String?,
        windows: List<ResolvedWindow>,
        editedBy: UUID,
    ): StoredDay {
        val existing = find(restaurantId, date)
        val id = existing?.id ?: Uuid7.generate()
        writeDay(DayRow(id, restaurantId, date, source, status, existing?.resolvedRuleId, note, editedBy))
        replaceWindows(id, windows)
        return require(restaurantId, date)
    }

    fun upsertException(
        businessDayId: UUID,
        exception: TableExceptionRow,
        createdBy: UUID,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO business_day_table_exception
                    (id, business_day_id, table_id, kind, effective_from, reason, created_by)
                VALUES (:id, :day, :table, :kind, :from, :reason, :by)
                ON CONFLICT (business_day_id, table_id) DO UPDATE
                SET kind = excluded.kind, effective_from = excluded.effective_from, reason = excluded.reason
                """.trimIndent(),
            ).param("id", Uuid7.generate())
            .param("day", businessDayId)
            .param("table", exception.tableId)
            .param("kind", exception.kind)
            .param("from", exception.effectiveFrom?.let(Timestamp::from))
            .param("reason", exception.reason)
            .param("by", createdBy)
            .update()
    }

    private data class DayRow(
        val id: UUID,
        val restaurantId: UUID,
        val date: LocalDate,
        val source: DaySource,
        val status: DayStatus,
        val ruleId: UUID? = null,
        val note: String? = null,
        val updatedBy: UUID? = null,
    )

    private fun writeDay(row: DayRow) {
        jdbc
            .sql(
                """
                INSERT INTO business_day (id, restaurant_id, business_date, source, status,
                                          resolved_rule_id, note, updated_by)
                VALUES (:id, :restaurant, :date, :source, :status, :rule, :note, :by)
                ON CONFLICT (restaurant_id, business_date) DO UPDATE
                SET source = excluded.source, status = excluded.status, resolved_rule_id = excluded.resolved_rule_id,
                    note = excluded.note, updated_by = excluded.updated_by,
                    generated_at = now(), version = business_day.version + 1
                """.trimIndent(),
            ).param("id", row.id)
            .param("restaurant", row.restaurantId)
            .param("date", java.sql.Date.valueOf(row.date))
            .param("source", row.source.name)
            .param("status", row.status.name)
            .param("rule", row.ruleId)
            .param("note", row.note)
            .param("by", row.updatedBy)
            .update()
    }

    private fun replaceWindows(
        businessDayId: UUID,
        windows: List<ResolvedWindow>,
    ) {
        jdbc
            .sql("DELETE FROM business_day_window WHERE business_day_id = :id")
            .param("id", businessDayId)
            .update()
        windows.forEach { window ->
            val windowId = Uuid7.generate()
            jdbc
                .sql(
                    """
                    INSERT INTO business_day_window (id, business_day_id, name, opens_at, closes_at, last_seating_at,
                                                     slot_mode, slot_interval_minutes, max_covers_per_interval, display_order)
                    VALUES (:id, :day, :name, :opens, :closes, :lastSeating, :mode, :interval, :covers, :order)
                    """.trimIndent(),
                ).param("id", windowId)
                .param("day", businessDayId)
                .param("name", window.name)
                .param("opens", Timestamp.from(window.opensAt))
                .param("closes", Timestamp.from(window.closesAt))
                .param("lastSeating", Timestamp.from(window.lastSeatingAt))
                .param("mode", window.slotMode.name)
                .param("interval", window.slotIntervalMinutes)
                .param("covers", window.maxCoversPerInterval)
                .param("order", window.displayOrder)
                .update()
            window.areaIds.forEach { areaId ->
                jdbc
                    .sql("INSERT INTO business_day_window_area (window_id, area_id) VALUES (:w, :a)")
                    .param("w", windowId)
                    .param("a", areaId)
                    .update()
            }
        }
    }

    private fun windowsOf(dayIds: String): Map<UUID, List<ResolvedWindow>> {
        val areas =
            jdbc
                .sql(
                    """
                    SELECT wa.window_id, wa.area_id FROM business_day_window_area wa
                    JOIN business_day_window w ON w.id = wa.window_id
                    WHERE w.business_day_id = ANY(CAST(:ids AS uuid[]))
                    """.trimIndent(),
                ).param("ids", dayIds)
                .query { rs, _ -> rs.getObject("window_id", UUID::class.java) to rs.getObject("area_id", UUID::class.java) }
                .list()
                .groupBy({ it.first }, { it.second })

        return jdbc
            .sql(
                """
                SELECT * FROM business_day_window WHERE business_day_id = ANY(CAST(:ids AS uuid[]))
                ORDER BY display_order, opens_at
                """.trimIndent(),
            ).param("ids", dayIds)
            .query { rs, _ ->
                rs.getObject("business_day_id", UUID::class.java) to
                    ResolvedWindow(
                        name = rs.getString("name"),
                        opensAt = rs.getTimestamp("opens_at").toInstant(),
                        closesAt = rs.getTimestamp("closes_at").toInstant(),
                        lastSeatingAt = rs.getTimestamp("last_seating_at").toInstant(),
                        slotMode = SlotMode.valueOf(rs.getString("slot_mode")),
                        slotIntervalMinutes = rs.getInt("slot_interval_minutes"),
                        maxCoversPerInterval = rs.getObject("max_covers_per_interval")?.let { (it as Number).toInt() },
                        displayOrder = rs.getInt("display_order"),
                        areaIds = areas[rs.getObject("id", UUID::class.java)].orEmpty(),
                    )
            }.list()
            .groupBy({ it.first }, { it.second })
    }

    private fun exceptionsOf(dayIds: String): Map<UUID, List<TableExceptionRow>> =
        jdbc
            .sql("SELECT * FROM business_day_table_exception WHERE business_day_id = ANY(CAST(:ids AS uuid[]))")
            .param("ids", dayIds)
            .query { rs, _ ->
                rs.getObject("business_day_id", UUID::class.java) to
                    TableExceptionRow(
                        tableId = rs.getObject("table_id", UUID::class.java),
                        kind = rs.getString("kind"),
                        effectiveFrom = rs.getTimestamp("effective_from")?.toInstant(),
                        reason = rs.getString("reason"),
                    )
            }.list()
            .groupBy({ it.first }, { it.second })

    fun clearExceptions(
        businessDayId: UUID,
        tableIds: List<UUID>,
    ) {
        jdbc
            .sql("DELETE FROM business_day_table_exception WHERE business_day_id = :day AND table_id = ANY(CAST(:tables AS uuid[]))")
            .param("day", businessDayId)
            .param("tables", SqlArrays.uuids(tableIds))
            .update()
    }

    /** Forgets that a person decided on this day, so that the rules decide again. */
    fun release(
        restaurantId: UUID,
        date: LocalDate,
    ) {
        jdbc
            .sql(
                """
                DELETE FROM business_day_table_exception e USING business_day d
                WHERE e.business_day_id = d.id AND d.restaurant_id = :restaurant AND d.business_date = :date
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("date", java.sql.Date.valueOf(date))
            .update()
        jdbc
            .sql("UPDATE business_day SET source = 'MATERIALIZED', note = NULL WHERE restaurant_id = :restaurant AND business_date = :date")
            .param("restaurant", restaurantId)
            .param("date", java.sql.Date.valueOf(date))
            .update()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun mapDay(
        rs: java.sql.ResultSet,
        rowNum: Int,
    ) = StoredDay(
        id = rs.getObject("id", UUID::class.java),
        restaurantId = rs.getObject("restaurant_id", UUID::class.java),
        date = rs.getDate("business_date").toLocalDate(),
        source = DaySource.valueOf(rs.getString("source")),
        status = DayStatus.valueOf(rs.getString("status")),
        resolvedRuleId = rs.getObject("resolved_rule_id", UUID::class.java),
        note = rs.getString("note"),
        version = rs.getInt("version"),
        windows = emptyList(),
        exceptions = emptyList(),
    )
}
