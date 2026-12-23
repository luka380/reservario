package com.reservario.restaurant.application

import com.reservario.contracts.restaurant.v1.AreaChanged
import com.reservario.contracts.restaurant.v1.CombinationChanged
import com.reservario.contracts.restaurant.v1.TableChanged
import com.reservario.contracts.restaurant.v1.TableRetired
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.restaurant.domain.Area
import com.reservario.restaurant.domain.Combination
import com.reservario.restaurant.domain.DiningTable
import com.reservario.restaurant.domain.FloorPlan
import com.reservario.restaurant.domain.LifecycleStatus
import com.reservario.restaurant.domain.TableStatus
import com.reservario.restaurant.domain.TableUnit
import com.reservario.restaurant.infrastructure.ConstraintViolations
import com.reservario.restaurant.infrastructure.FloorPlanRepository
import com.reservario.restaurant.infrastructure.ProtoMappers
import com.reservario.restaurant.infrastructure.RestaurantEvents
import com.reservario.restaurant.infrastructure.RestaurantRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class FloorPlanAppService(
    private val restaurants: RestaurantRepository,
    private val floorPlan: FloorPlanRepository,
    private val permissions: PermissionEvaluator,
    private val events: RestaurantEvents,
) {
    @Transactional(readOnly = true)
    fun plan(
        restaurantId: UUID,
        includeRetired: Boolean,
    ): FloorPlan = floorPlan.floorPlan(restaurantId, includeRetired)

    // ---- areas -------------------------------------------------------------

    @Transactional
    fun upsertArea(
        caller: AccessToken,
        restaurantId: UUID,
        area: Area,
    ): Area {
        permissions.require(caller, "floorplan:manage", restaurantId)
        restaurants.require(restaurantId)
        area.validate()
        val saved = if (area.id.version() == 0) area.copy(id = Uuid7.generate()) else area
        ConstraintViolations.translating("ux_area_name", "Prostor '${area.name}' već postoji") {
            floorPlan.upsertArea(restaurantId, saved)
        }
        publishArea("area.upserted", restaurantId, saved)
        return saved
    }

    @Transactional
    fun retireArea(
        caller: AccessToken,
        restaurantId: UUID,
        areaId: UUID,
    ) {
        permissions.require(caller, "floorplan:manage", restaurantId)
        val area =
            floorPlan.areas(restaurantId, includeRetired = false).firstOrNull { it.id == areaId }
                ?: throw DomainError.NotFound("area", areaId.toString())
        val tables = floorPlan.tables(restaurantId, includeRetired = false).count { it.areaId == areaId }
        if (tables > 0) {
            throw DomainError.Conflict("U prostoru '${area.name}' još ima stolova ($tables). Premestite ih ili ih uklonite.")
        }
        floorPlan.retireArea(restaurantId, areaId)
        publishArea("area.retired", restaurantId, area.copy(status = LifecycleStatus.RETIRED))
    }

    private fun publishArea(
        eventType: String,
        restaurantId: UUID,
        area: Area,
    ) = events.publish(
        eventType,
        restaurantId,
        area.id,
        AreaChanged
            .newBuilder()
            .setRestaurantId(ProtoMappers.uuid(restaurantId))
            .setArea(ProtoMappers.area(area))
            .build(),
    )

    // ---- tables ------------------------------------------------------------

    /**
     * Creating a table creates exactly one unit covering the whole of it.
     *
     * Every table therefore has at least one bookable unit from the moment it exists, and
     * nothing downstream has to special-case a table that has not been split.
     */
    @Transactional
    fun upsertTable(
        caller: AccessToken,
        restaurantId: UUID,
        table: DiningTable,
    ): DiningTable {
        permissions.require(caller, "floorplan:manage", restaurantId)
        restaurants.require(restaurantId)
        table.validate()
        if (table.areaId != null && floorPlan.areas(restaurantId, includeRetired = false).none { it.id == table.areaId }) {
            throw DomainError.Invalid("areaId", "Izabrani prostor ne postoji u ovom restoranu")
        }
        return ConstraintViolations.translating("ux_table_label", "Sto '${table.label}' već postoji") { save(restaurantId, table) }
    }

    private fun save(
        restaurantId: UUID,
        table: DiningTable,
    ): DiningTable {
        val isNew = table.id.version() == 0
        val id = if (isNew) Uuid7.generate() else table.id
        val saved = table.copy(id = id)

        if (isNew) {
            floorPlan.insertTable(restaurantId, saved)
            floorPlan.replaceUnits(
                restaurantId,
                id,
                listOf(TableUnit(Uuid7.generate(), DiningTable.WHOLE_UNIT, table.seatsMax)),
            )
        } else {
            val existing = requireInUse(restaurantId, id)
            if (existing.isSplit && (saved.seatsMax != existing.seatsMax || !saved.divisible)) {
                throw DomainError.Conflict("Sto '${existing.label}' je podeljen. Spojite ga pa menjajte broj mesta.")
            }
            floorPlan.updateTable(saved)
            // The whole of a table seats what the table seats; bookings are made against the unit.
            if (!existing.isSplit && saved.seatsMax != existing.seatsMax) {
                floorPlan.replaceUnits(restaurantId, id, existing.units.map { it.copy(seats = saved.seatsMax) })
            }
        }

        val stored = floorPlan.requireTable(restaurantId, id)
        publishTable(restaurantId, stored)
        return stored
    }

    @Transactional
    fun setTableStatus(
        caller: AccessToken,
        restaurantId: UUID,
        tableId: UUID,
        status: TableStatus,
        reason: String?,
    ): DiningTable {
        permissions.require(caller, "table:manage", restaurantId)
        // Retiring is for good and takes the right to change the floor plan, so not through here.
        if (status == TableStatus.RETIRED) throw DomainError.Invalid("status", "Sto se uklanja iz plana sale, ne promenom statusa")
        requireInUse(restaurantId, tableId)
        floorPlan.setTableStatus(tableId, status, reason)
        val stored = floorPlan.requireTable(restaurantId, tableId)
        publishTable(restaurantId, stored)
        return stored
    }

    /** Retiring keeps the row: a reservation from last year still names this table. */
    @Transactional
    fun retireTable(
        caller: AccessToken,
        restaurantId: UUID,
        tableId: UUID,
    ) {
        permissions.require(caller, "floorplan:manage", restaurantId)
        val table = requireInUse(restaurantId, tableId)
        val units = table.units.map { it.id }.toSet()
        floorPlan
            .combinations(restaurantId, includeRetired = false)
            .filter { combination -> combination.unitIds.any { it in units } }
            .forEach { retire(restaurantId, it) }
        floorPlan.setTableStatus(tableId, TableStatus.RETIRED, null)
        events.publish(
            "table.retired",
            restaurantId,
            tableId,
            TableRetired
                .newBuilder()
                .setRestaurantId(ProtoMappers.uuid(restaurantId))
                .setTableId(ProtoMappers.uuid(tableId))
                .setTableLabel(table.label)
                .build(),
        )
    }

    /** Divides a table into independently bookable units. Seats must be conserved. */
    @Transactional
    fun splitTable(
        caller: AccessToken,
        restaurantId: UUID,
        tableId: UUID,
        units: List<Pair<String, Int>>,
    ): DiningTable {
        permissions.require(caller, "table:manage", restaurantId)
        val table = requireInUse(restaurantId, tableId)
        DiningTable.validateSplit(table, units)

        floorPlan.replaceUnits(
            restaurantId,
            tableId,
            units.map { (label, seats) -> TableUnit(Uuid7.generate(), label, seats) },
        )
        val stored = floorPlan.requireTable(restaurantId, tableId)
        publishTable(restaurantId, stored)
        return stored
    }

    @Transactional
    fun unsplitTable(
        caller: AccessToken,
        restaurantId: UUID,
        tableId: UUID,
    ): DiningTable {
        permissions.require(caller, "table:manage", restaurantId)
        val table = requireInUse(restaurantId, tableId)
        floorPlan.replaceUnits(
            restaurantId,
            tableId,
            listOf(TableUnit(Uuid7.generate(), DiningTable.WHOLE_UNIT, table.seatsMax)),
        )
        val stored = floorPlan.requireTable(restaurantId, tableId)
        publishTable(restaurantId, stored)
        return stored
    }

    // ---- combinations ------------------------------------------------------

    @Transactional
    fun defineCombination(
        caller: AccessToken,
        restaurantId: UUID,
        combination: Combination,
    ): Combination {
        permissions.require(caller, "floorplan:manage", restaurantId)
        combination.validate()
        val wanted = combination.copy(unitIds = combination.unitIds.distinct())
        if (!floorPlan.unitsBelongTo(restaurantId, wanted.unitIds)) {
            throw DomainError.Invalid("tableUnitIds", "Svi delovi moraju pripadati ovom restoranu i biti aktivni")
        }
        val saved = if (wanted.id.version() == 0) wanted.copy(id = Uuid7.generate()) else wanted
        ConstraintViolations.translating("ux_combination_label", "Spoj '${saved.label}' već postoji") {
            floorPlan.upsertCombination(restaurantId, saved)
        }
        publishCombination("combination.defined", restaurantId, saved)
        return saved
    }

    @Transactional
    fun retireCombination(
        caller: AccessToken,
        restaurantId: UUID,
        id: UUID,
    ) {
        permissions.require(caller, "floorplan:manage", restaurantId)
        val combination =
            floorPlan.combinations(restaurantId, includeRetired = false).firstOrNull { it.id == id }
                ?: throw DomainError.NotFound("combination", id.toString())
        retire(restaurantId, combination)
    }

    private fun retire(
        restaurantId: UUID,
        combination: Combination,
    ) {
        floorPlan.retireCombination(restaurantId, combination.id)
        publishCombination("combination.retired", restaurantId, combination.copy(status = LifecycleStatus.RETIRED))
    }

    private fun publishCombination(
        eventType: String,
        restaurantId: UUID,
        combination: Combination,
    ) = events.publish(
        eventType,
        restaurantId,
        combination.id,
        CombinationChanged
            .newBuilder()
            .setRestaurantId(ProtoMappers.uuid(restaurantId))
            .setCombination(ProtoMappers.combination(combination))
            .build(),
    )

    // ---- helpers -----------------------------------------------------------

    /** A table that is still part of the floor plan. A retired one stays as it was. */
    private fun requireInUse(
        restaurantId: UUID,
        tableId: UUID,
    ): DiningTable =
        floorPlan.requireTable(restaurantId, tableId).takeIf { it.status != TableStatus.RETIRED }
            ?: throw DomainError.NotFound("table", tableId.toString())

    private fun publishTable(
        restaurantId: UUID,
        table: DiningTable,
    ) {
        events.publish(
            "table.changed",
            restaurantId,
            table.id,
            TableChanged
                .newBuilder()
                .setRestaurantId(ProtoMappers.uuid(restaurantId))
                .setTable(ProtoMappers.table(table))
                .build(),
        )
    }
}
