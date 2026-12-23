package com.reservario.restaurant.infrastructure

import com.reservario.platform.core.error.DomainError
import com.reservario.restaurant.domain.Area
import com.reservario.restaurant.domain.Combination
import com.reservario.restaurant.domain.DiningTable
import com.reservario.restaurant.domain.FloorPlan
import com.reservario.restaurant.domain.LifecycleStatus
import com.reservario.restaurant.domain.TableStatus
import com.reservario.restaurant.domain.TableUnit
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.util.UUID

@Repository
class FloorPlanRepository(
    private val jdbc: JdbcClient,
) {
    // ---- areas -------------------------------------------------------------

    fun upsertArea(
        restaurantId: UUID,
        area: Area,
    ) {
        val written =
            jdbc
                .sql(
                    """
                    INSERT INTO dining_area (id, restaurant_id, name, display_order, indoor, smoking, status)
                    VALUES (:id, :restaurant, :name, :order, :indoor, :smoking, :status)
                    ON CONFLICT (id) DO UPDATE
                    SET name = excluded.name, display_order = excluded.display_order,
                        indoor = excluded.indoor, smoking = excluded.smoking
                    WHERE dining_area.restaurant_id = excluded.restaurant_id
                    """.trimIndent(),
                ).param("id", area.id)
                .param("restaurant", restaurantId)
                .param("name", area.name)
                .param("order", area.displayOrder)
                .param("indoor", area.indoor)
                .param("smoking", area.smoking)
                .param("status", area.status.name)
                .update()
        // Nothing written means the id exists and belongs to another restaurant.
        if (written == 0) throw DomainError.NotFound("area", area.id.toString())
    }

    fun retireArea(
        restaurantId: UUID,
        areaId: UUID,
    ) {
        val activeTables =
            jdbc
                .sql("SELECT count(*) FROM dining_table WHERE area_id = :area AND status <> 'RETIRED'")
                .param("area", areaId)
                .query(Int::class.java)
                .single()
        if (activeTables > 0) {
            throw DomainError.Conflict("Prostor još uvek sadrži $activeTables sto(lova)")
        }
        jdbc
            .sql("UPDATE dining_area SET status = 'RETIRED', retired_at = now() WHERE id = :id AND restaurant_id = :restaurant")
            .param("id", areaId)
            .param("restaurant", restaurantId)
            .update()
    }

    fun areas(
        restaurantId: UUID,
        includeRetired: Boolean,
    ): List<Area> =
        jdbc
            .sql(
                """
                SELECT * FROM dining_area
                WHERE restaurant_id = :restaurant AND (:includeRetired OR status = 'ACTIVE')
                ORDER BY display_order, name
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("includeRetired", includeRetired)
            .query(::mapArea)
            .list()

    // ---- tables and units --------------------------------------------------

    fun insertTable(
        restaurantId: UUID,
        table: DiningTable,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO dining_table (id, restaurant_id, area_id, label, seats_min, seats_max, shape,
                                          pos_x, pos_y, width, height, rotation, combinable, divisible, status)
                VALUES (:id, :restaurant, :area, :label, :seatsMin, :seatsMax, :shape,
                        :posX, :posY, :width, :height, :rotation, :combinable, :divisible, :status)
                """.trimIndent(),
            ).params(tableParams(restaurantId, table))
            .update()
    }

    fun updateTable(table: DiningTable) {
        jdbc
            .sql(
                """
                UPDATE dining_table
                SET area_id = :area, label = :label, seats_min = :seatsMin, seats_max = :seatsMax,
                    shape = :shape, pos_x = :posX, pos_y = :posY, width = :width, height = :height,
                    rotation = :rotation, combinable = :combinable, divisible = :divisible,
                    updated_at = now(), version = version + 1
                WHERE id = :id
                """.trimIndent(),
            ).params(tableParams(null, table).filterKeys { it != "restaurant" && it != "status" })
            .update()
    }

    private fun tableParams(
        restaurantId: UUID?,
        table: DiningTable,
    ): Map<String, Any?> =
        mapOf(
            "id" to table.id,
            "restaurant" to restaurantId,
            "area" to table.areaId,
            "label" to table.label,
            "seatsMin" to table.seatsMin,
            "seatsMax" to table.seatsMax,
            "shape" to table.shape,
            "posX" to table.posX,
            "posY" to table.posY,
            "width" to table.width,
            "height" to table.height,
            "rotation" to table.rotation,
            "combinable" to table.combinable,
            "divisible" to table.divisible,
            "status" to table.status.name,
        )

    fun setTableStatus(
        tableId: UUID,
        status: TableStatus,
        reason: String?,
    ) {
        jdbc
            .sql(
                """
                UPDATE dining_table
                SET status = :status, out_of_service_reason = :reason,
                    retired_at = CASE WHEN :status = 'RETIRED' THEN now() ELSE retired_at END,
                    updated_at = now(), version = version + 1
                WHERE id = :id
                """.trimIndent(),
            ).param("id", tableId)
            .param("status", status.name)
            .param("reason", reason)
            .update()
        // Retiring a table retires its units too: nothing may be booked on it afterwards,
        // while every historical reference to it stays valid.
        if (status == TableStatus.RETIRED) {
            jdbc
                .sql("UPDATE table_unit SET status = 'RETIRED' WHERE table_id = :id")
                .param("id", tableId)
                .update()
        }
    }

    fun findTable(
        restaurantId: UUID,
        tableId: UUID,
    ): DiningTable? =
        jdbc
            .sql("SELECT * FROM dining_table WHERE id = :id AND restaurant_id = :restaurant")
            .param("id", tableId)
            .param("restaurant", restaurantId)
            .query(::mapTable)
            .optional()
            .orElse(null)
            ?.let { it.copy(units = unitsOf(it.id)) }

    fun requireTable(
        restaurantId: UUID,
        tableId: UUID,
    ): DiningTable = findTable(restaurantId, tableId) ?: throw DomainError.NotFound("table", tableId.toString())

    fun findTableByLabel(
        restaurantId: UUID,
        label: String,
    ): DiningTable? =
        jdbc
            .sql("SELECT * FROM dining_table WHERE restaurant_id = :restaurant AND label = :label")
            .param("restaurant", restaurantId)
            .param("label", label)
            .query(::mapTable)
            .optional()
            .orElse(null)

    /**
     * A table's bookable pieces.
     *
     * Retired units are excluded: splitting a table retires its previous "whole" unit rather
     * than deleting it, because a past reservation still points at it, but that unit is no
     * longer part of the table as it exists today.
     */
    fun unitsOf(
        tableId: UUID,
        includeRetired: Boolean = false,
    ): List<TableUnit> =
        jdbc
            .sql(
                """
                SELECT * FROM table_unit
                WHERE table_id = :id AND (:includeRetired OR status = 'ACTIVE')
                ORDER BY display_order, label
                """.trimIndent(),
            ).param("id", tableId)
            .param("includeRetired", includeRetired)
            .query(::mapUnit)
            .list()

    fun replaceUnits(
        restaurantId: UUID,
        tableId: UUID,
        units: List<TableUnit>,
    ) {
        // Units are retired rather than deleted: a past reservation still points at one.
        jdbc.sql("UPDATE table_unit SET status = 'RETIRED' WHERE table_id = :id").param("id", tableId).update()
        units.forEachIndexed { index, unit ->
            jdbc
                .sql(
                    """
                    INSERT INTO table_unit (id, table_id, restaurant_id, label, seats, display_order, status)
                    VALUES (:id, :table, :restaurant, :label, :seats, :order, 'ACTIVE')
                    ON CONFLICT (table_id, label) DO UPDATE
                    SET seats = excluded.seats, display_order = excluded.display_order, status = 'ACTIVE'
                    """.trimIndent(),
                ).param("id", unit.id)
                .param("table", tableId)
                .param("restaurant", restaurantId)
                .param("label", unit.label)
                .param("seats", unit.seats)
                .param("order", index)
                .update()
        }
    }

    fun tables(
        restaurantId: UUID,
        includeRetired: Boolean,
    ): List<DiningTable> {
        val tables =
            jdbc
                .sql(
                    """
                    SELECT * FROM dining_table
                    WHERE restaurant_id = :restaurant AND (:includeRetired OR status <> 'RETIRED')
                    ORDER BY label
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .param("includeRetired", includeRetired)
                .query(::mapTable)
                .list()
        val unitsByTable =
            jdbc
                .sql(
                    """
                    SELECT u.* FROM table_unit u
                    JOIN dining_table t ON t.id = u.table_id
                    WHERE t.restaurant_id = :restaurant AND (:includeRetired OR u.status = 'ACTIVE')
                    ORDER BY u.display_order, u.label
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .param("includeRetired", includeRetired)
                .query { rs, _ -> rs.getObject("table_id", UUID::class.java) to mapUnit(rs, 0) }
                .list()
                .groupBy({ it.first }, { it.second })
        return tables.map { it.copy(units = unitsByTable[it.id].orEmpty()) }
    }

    // ---- combinations ------------------------------------------------------

    fun upsertCombination(
        restaurantId: UUID,
        combination: Combination,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO table_combination (id, restaurant_id, label, seats_min, seats_max, auto_assignable, status)
                VALUES (:id, :restaurant, :label, :seatsMin, :seatsMax, :auto, :status)
                ON CONFLICT (id) DO UPDATE
                SET label = excluded.label, seats_min = excluded.seats_min, seats_max = excluded.seats_max,
                    auto_assignable = excluded.auto_assignable
                """.trimIndent(),
            ).param("id", combination.id)
            .param("restaurant", restaurantId)
            .param("label", combination.label)
            .param("seatsMin", combination.seatsMin)
            .param("seatsMax", combination.seatsMax)
            .param("auto", combination.autoAssignable)
            .param("status", combination.status.name)
            .update()

        jdbc
            .sql("DELETE FROM table_combination_member WHERE combination_id = :id")
            .param("id", combination.id)
            .update()
        combination.unitIds.forEach { unitId ->
            jdbc
                .sql("INSERT INTO table_combination_member (combination_id, table_unit_id) VALUES (:c, :u)")
                .param("c", combination.id)
                .param("u", unitId)
                .update()
        }
    }

    fun retireCombination(
        restaurantId: UUID,
        id: UUID,
    ) {
        jdbc
            .sql("UPDATE table_combination SET status = 'RETIRED' WHERE id = :id AND restaurant_id = :restaurant")
            .param("id", id)
            .param("restaurant", restaurantId)
            .update()
    }

    fun combinations(
        restaurantId: UUID,
        includeRetired: Boolean,
    ): List<Combination> {
        val members =
            jdbc
                .sql(
                    """
                    SELECT m.combination_id, m.table_unit_id FROM table_combination_member m
                    JOIN table_combination c ON c.id = m.combination_id
                    WHERE c.restaurant_id = :restaurant
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .query { rs, _ ->
                    rs.getObject("combination_id", UUID::class.java) to rs.getObject("table_unit_id", UUID::class.java)
                }.list()
                .groupBy({ it.first }, { it.second })

        return jdbc
            .sql(
                """
                SELECT * FROM table_combination
                WHERE restaurant_id = :restaurant AND (:includeRetired OR status = 'ACTIVE')
                ORDER BY label
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("includeRetired", includeRetired)
            .query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                Combination(
                    id = id,
                    label = rs.getString("label"),
                    seatsMin = rs.getInt("seats_min"),
                    seatsMax = rs.getInt("seats_max"),
                    autoAssignable = rs.getBoolean("auto_assignable"),
                    status = LifecycleStatus.valueOf(rs.getString("status")),
                    unitIds = members[id].orEmpty(),
                )
            }.list()
    }

    fun unitsBelongTo(
        restaurantId: UUID,
        unitIds: List<UUID>,
    ): Boolean =
        unitIds.isNotEmpty() &&
            jdbc
                .sql(
                    """
                    SELECT count(*) FROM table_unit
                    WHERE id = ANY(:ids) AND restaurant_id = :restaurant AND status = 'ACTIVE'
                    """.trimIndent(),
                ).param("ids", unitIds.toTypedArray())
                .param("restaurant", restaurantId)
                .query(Int::class.java)
                .single() == unitIds.size

    fun floorPlan(
        restaurantId: UUID,
        includeRetired: Boolean,
    ): FloorPlan =
        FloorPlan(
            restaurantId = restaurantId,
            areas = areas(restaurantId, includeRetired),
            tables = tables(restaurantId, includeRetired),
            combinations = combinations(restaurantId, includeRetired),
        )

    // ---- mapping -----------------------------------------------------------

    @Suppress("UNUSED_PARAMETER")
    private fun mapArea(
        rs: ResultSet,
        rowNum: Int,
    ) = Area(
        id = rs.getObject("id", UUID::class.java),
        name = rs.getString("name"),
        displayOrder = rs.getInt("display_order"),
        indoor = rs.getBoolean("indoor"),
        smoking = rs.getBoolean("smoking"),
        status = LifecycleStatus.valueOf(rs.getString("status")),
    )

    @Suppress("UNUSED_PARAMETER")
    private fun mapTable(
        rs: ResultSet,
        rowNum: Int,
    ) = DiningTable(
        id = rs.getObject("id", UUID::class.java),
        areaId = rs.getObject("area_id", UUID::class.java),
        label = rs.getString("label"),
        seatsMin = rs.getInt("seats_min"),
        seatsMax = rs.getInt("seats_max"),
        shape = rs.getString("shape"),
        posX = rs.getDouble("pos_x"),
        posY = rs.getDouble("pos_y"),
        width = rs.getDouble("width"),
        height = rs.getDouble("height"),
        rotation = rs.getDouble("rotation"),
        combinable = rs.getBoolean("combinable"),
        divisible = rs.getBoolean("divisible"),
        status = TableStatus.valueOf(rs.getString("status")),
    )

    @Suppress("UNUSED_PARAMETER")
    private fun mapUnit(
        rs: ResultSet,
        rowNum: Int,
    ) = TableUnit(
        id = rs.getObject("id", UUID::class.java),
        label = rs.getString("label"),
        seats = rs.getInt("seats"),
        displayOrder = rs.getInt("display_order"),
        status = LifecycleStatus.valueOf(rs.getString("status")),
    )
}
