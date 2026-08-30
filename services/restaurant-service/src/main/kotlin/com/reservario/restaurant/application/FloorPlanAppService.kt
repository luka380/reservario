package com.reservario.restaurant.application

import com.reservario.contracts.restaurant.v1.AreaChanged
import com.reservario.contracts.restaurant.v1.CombinationChanged
import com.reservario.contracts.restaurant.v1.RestaurantChanged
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
import com.reservario.restaurant.domain.Restaurant
import com.reservario.restaurant.domain.TableStatus
import com.reservario.restaurant.domain.TableUnit
import com.reservario.restaurant.infrastructure.FloorPlanRepository
import com.reservario.restaurant.infrastructure.ProtoMappers
import com.reservario.restaurant.infrastructure.RestaurantEvents
import com.reservario.restaurant.infrastructure.RestaurantRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.ZoneId
import java.util.UUID

@Service
class FloorPlanAppService(
    private val restaurants: RestaurantRepository,
    private val floorPlan: FloorPlanRepository,
    private val permissions: PermissionEvaluator,
    private val events: RestaurantEvents,
) {
    // ---- restaurant --------------------------------------------------------

    @Transactional
    fun create(
        caller: AccessToken,
        restaurant: Restaurant,
    ): Restaurant {
        if (restaurants.findBySlug(restaurant.slug) != null) {
            throw DomainError.Conflict("Restoran sa adresom '${restaurant.slug}' već postoji")
        }
        requireKnownTimezone(restaurant.timezone)
        val created = restaurant.copy(id = Uuid7.generate(), ownerUserId = caller.subject)
        restaurants.insert(created)
        publishRestaurant(created)
        return created
    }

    @Transactional
    fun update(
        caller: AccessToken,
        restaurant: Restaurant,
        expectedVersion: Int,
    ): Restaurant {
        permissions.require(caller, "restaurant:write", restaurant.id)
        val updated = restaurants.update(restaurant, expectedVersion)
        publishRestaurant(updated)
        return updated
    }

    @Transactional(readOnly = true)
    fun get(id: UUID): Restaurant = restaurants.require(id)

    @Transactional(readOnly = true)
    fun getBySlug(slug: String): Restaurant = restaurants.findBySlug(slug) ?: throw DomainError.NotFound("restaurant", slug)

    @Transactional(readOnly = true)
    fun search(
        query: String?,
        city: String?,
        limit: Int,
    ): List<Restaurant> = restaurants.search(query, city, limit.coerceIn(1, MAX_PAGE))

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
        val saved = if (area.id.version() == 0) area.copy(id = Uuid7.generate()) else area
        floorPlan.upsertArea(restaurantId, saved)
        events.publish(
            "area.upserted",
            restaurantId,
            saved.id,
            AreaChanged
                .newBuilder()
                .setRestaurantId(ProtoMappers.uuid(restaurantId))
                .setArea(ProtoMappers.area(saved))
                .build(),
        )
        return saved
    }

    @Transactional
    fun retireArea(
        caller: AccessToken,
        restaurantId: UUID,
        areaId: UUID,
    ) {
        permissions.require(caller, "floorplan:manage", restaurantId)
        floorPlan.retireArea(restaurantId, areaId)
    }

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

        val isNew = table.id.version() == 0
        val id = if (isNew) Uuid7.generate() else table.id
        val saved = table.copy(id = id)

        if (isNew) {
            if (floorPlan.findTableByLabel(restaurantId, table.label) != null) {
                throw DomainError.Conflict("Sto '${table.label}' već postoji")
            }
            floorPlan.insertTable(restaurantId, saved)
            floorPlan.replaceUnits(
                restaurantId,
                id,
                listOf(TableUnit(Uuid7.generate(), DiningTable.WHOLE_UNIT, table.seatsMax)),
            )
        } else {
            floorPlan.requireTable(restaurantId, id)
            floorPlan.updateTable(saved)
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
        floorPlan.requireTable(restaurantId, tableId)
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
        val table = floorPlan.requireTable(restaurantId, tableId)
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
        val table = floorPlan.requireTable(restaurantId, tableId)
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
        val table = floorPlan.requireTable(restaurantId, tableId)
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
        if (combination.unitIds.size < 2) {
            throw DomainError.Invalid("tableUnitIds", "Spajanje zahteva bar dva dela stola")
        }
        if (!floorPlan.unitsBelongTo(restaurantId, combination.unitIds)) {
            throw DomainError.Invalid("tableUnitIds", "Svi delovi moraju pripadati ovom restoranu i biti aktivni")
        }
        val saved =
            if (combination.id.version() == 0) combination.copy(id = Uuid7.generate()) else combination
        floorPlan.upsertCombination(restaurantId, saved)
        events.publish(
            "combination.defined",
            restaurantId,
            saved.id,
            CombinationChanged
                .newBuilder()
                .setRestaurantId(ProtoMappers.uuid(restaurantId))
                .setCombination(ProtoMappers.combination(saved))
                .build(),
        )
        return saved
    }

    @Transactional
    fun retireCombination(
        caller: AccessToken,
        restaurantId: UUID,
        id: UUID,
    ) {
        permissions.require(caller, "floorplan:manage", restaurantId)
        floorPlan.retireCombination(restaurantId, id)
    }

    // ---- helpers -----------------------------------------------------------

    private fun publishRestaurant(restaurant: Restaurant) {
        events.publish(
            "restaurant.changed",
            restaurant.id,
            restaurant.id,
            RestaurantChanged.newBuilder().setRestaurant(ProtoMappers.restaurant(restaurant)).build(),
        )
    }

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

    private fun requireKnownTimezone(timezone: String) {
        if (timezone !in ZoneId.getAvailableZoneIds()) {
            throw DomainError.Invalid("timezone", "Nepoznata vremenska zona: $timezone")
        }
    }

    private companion object {
        const val MAX_PAGE = 100
    }
}
