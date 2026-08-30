package com.reservario.restaurant.api

import com.google.protobuf.Empty
import com.reservario.contracts.restaurant.v1.CreateRestaurantRequest
import com.reservario.contracts.restaurant.v1.DefineCombinationRequest
import com.reservario.contracts.restaurant.v1.FloorPlanRequest
import com.reservario.contracts.restaurant.v1.GetRestaurantRequest
import com.reservario.contracts.restaurant.v1.ListRestaurantsRequest
import com.reservario.contracts.restaurant.v1.ListRestaurantsResponse
import com.reservario.contracts.restaurant.v1.RestaurantServiceGrpcKt
import com.reservario.contracts.restaurant.v1.RetireAreaRequest
import com.reservario.contracts.restaurant.v1.RetireCombinationRequest
import com.reservario.contracts.restaurant.v1.RetireTableRequest
import com.reservario.contracts.restaurant.v1.SetTableStatusRequest
import com.reservario.contracts.restaurant.v1.SplitTableRequest
import com.reservario.contracts.restaurant.v1.UnsplitTableRequest
import com.reservario.contracts.restaurant.v1.UpdateRestaurantRequest
import com.reservario.contracts.restaurant.v1.UpsertAreaRequest
import com.reservario.contracts.restaurant.v1.UpsertTableRequest
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.restaurant.application.FloorPlanAppService
import com.reservario.restaurant.domain.Area
import com.reservario.restaurant.domain.Combination
import com.reservario.restaurant.domain.DiningTable
import com.reservario.restaurant.domain.LifecycleStatus
import com.reservario.restaurant.domain.Restaurant
import com.reservario.restaurant.domain.TableStatus
import com.reservario.restaurant.infrastructure.ProtoMappers
import com.reservario.restaurant.infrastructure.ProtoMappers.toUuidOrNull
import org.springframework.stereotype.Component
import java.util.UUID
import com.reservario.contracts.restaurant.v1.Area as ProtoArea
import com.reservario.contracts.restaurant.v1.Combination as ProtoCombination
import com.reservario.contracts.restaurant.v1.FloorPlan as ProtoFloorPlan
import com.reservario.contracts.restaurant.v1.Restaurant as ProtoRestaurant
import com.reservario.contracts.restaurant.v1.Table as ProtoTable

@Component
class RestaurantGrpcService(
    private val floorPlan: FloorPlanAppService,
    private val caller: CallerResolver,
) : RestaurantServiceGrpcKt.RestaurantServiceCoroutineImplBase() {
    override suspend fun getRestaurant(request: GetRestaurantRequest): ProtoRestaurant =
        mapDomainErrors {
            val byId = request.id.toUuidOrNull()
            val restaurant =
                when {
                    byId != null -> floorPlan.get(byId)
                    request.slug.isNotBlank() -> floorPlan.getBySlug(request.slug)
                    else -> throw DomainError.Invalid("id", "Navedite id ili adresu restorana")
                }
            ProtoMappers.restaurant(restaurant)
        }

    override suspend fun listRestaurants(request: ListRestaurantsRequest): ListRestaurantsResponse =
        mapDomainErrors {
            val found =
                floorPlan.search(
                    query = request.query.ifBlank { null },
                    city = request.city.ifBlank { null },
                    limit = if (request.page.size > 0) request.page.size else DEFAULT_PAGE,
                )
            ListRestaurantsResponse.newBuilder().addAllRestaurants(found.map(ProtoMappers::restaurant)).build()
        }

    override suspend fun createRestaurant(request: CreateRestaurantRequest): ProtoRestaurant =
        mapDomainErrors {
            val restaurant =
                Restaurant(
                    id = ProtoMappers.uuid(EMPTY_UUID).let { EMPTY_UUID },
                    slug = request.slug,
                    name = request.name,
                    description = request.description.ifBlank { null },
                    timezone = request.timezone.ifBlank { "Europe/Belgrade" },
                    currency = request.currency.ifBlank { "RSD" },
                    phone = request.phone.ifBlank { null },
                    email = request.email.ifBlank { null },
                    addressLine = request.addressLine.ifBlank { null },
                    city = request.city.ifBlank { null },
                    bookingHorizonDays = if (request.bookingHorizonDays > 0) request.bookingHorizonDays else 60,
                    minPartySize = if (request.minPartySize > 0) request.minPartySize else 1,
                    maxPartySize = if (request.maxPartySize > 0) request.maxPartySize else 20,
                    ownerUserId = caller.require().subject,
                    status = "ACTIVE",
                )
            ProtoMappers.restaurant(floorPlan.create(caller.require(), restaurant))
        }

    override suspend fun updateRestaurant(request: UpdateRestaurantRequest): ProtoRestaurant =
        mapDomainErrors {
            val id = request.id.toUuidOrNull() ?: throw DomainError.Invalid("id", "Obavezan")
            val existing = floorPlan.get(id)
            val updated =
                existing.copy(
                    name = request.name.ifBlank { existing.name },
                    description = request.description.ifBlank { existing.description },
                    phone = request.phone.ifBlank { existing.phone },
                    email = request.email.ifBlank { existing.email },
                    addressLine = request.addressLine.ifBlank { existing.addressLine },
                    city = request.city.ifBlank { existing.city },
                    bookingHorizonDays =
                        if (request.bookingHorizonDays > 0) request.bookingHorizonDays else existing.bookingHorizonDays,
                    minPartySize = if (request.minPartySize > 0) request.minPartySize else existing.minPartySize,
                    maxPartySize = if (request.maxPartySize > 0) request.maxPartySize else existing.maxPartySize,
                    status = request.status.ifBlank { existing.status },
                )
            ProtoMappers.restaurant(floorPlan.update(caller.require(), updated, request.expectedVersion))
        }

    override suspend fun getFloorPlan(request: FloorPlanRequest): ProtoFloorPlan =
        mapDomainErrors {
            val restaurantId = request.restaurantId.toUuidOrNull() ?: throw DomainError.Invalid("restaurantId", "Obavezan")
            val plan = floorPlan.plan(restaurantId, request.includeRetired)
            ProtoFloorPlan
                .newBuilder()
                .setRestaurantId(ProtoMappers.uuid(restaurantId))
                .addAllAreas(plan.areas.map(ProtoMappers::area))
                .addAllTables(plan.tables.map(ProtoMappers::table))
                .addAllCombinations(plan.combinations.map(ProtoMappers::combination))
                .build()
        }

    override suspend fun upsertArea(request: UpsertAreaRequest): ProtoArea =
        mapDomainErrors {
            val restaurantId = request.restaurantId.toUuidOrNull() ?: throw DomainError.Invalid("restaurantId", "Obavezan")
            val area =
                Area(
                    id = request.id.toUuidOrNull() ?: EMPTY_UUID,
                    name = request.name,
                    displayOrder = request.displayOrder,
                    indoor = request.indoor,
                    smoking = request.smoking,
                    status = LifecycleStatus.ACTIVE,
                )
            ProtoMappers.area(floorPlan.upsertArea(caller.require(), restaurantId, area))
        }

    override suspend fun retireArea(request: RetireAreaRequest): Empty =
        mapDomainErrors {
            floorPlan.retireArea(caller.require(), requireId(request.restaurantId.toUuidOrNull()), requireId(request.id.toUuidOrNull()))
            Empty.getDefaultInstance()
        }

    override suspend fun upsertTable(request: UpsertTableRequest): ProtoTable =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            val table =
                DiningTable(
                    id = request.id.toUuidOrNull() ?: EMPTY_UUID,
                    areaId = request.areaId.toUuidOrNull(),
                    label = request.label,
                    seatsMin = if (request.seatsMin > 0) request.seatsMin else 1,
                    seatsMax = request.seatsMax,
                    shape = request.shape.ifBlank { "RECTANGLE" },
                    posX = request.posX,
                    posY = request.posY,
                    width = request.width,
                    height = request.height,
                    rotation = request.rotation,
                    combinable = request.combinable,
                    divisible = request.divisible,
                )
            ProtoMappers.table(floorPlan.upsertTable(caller.require(), restaurantId, table))
        }

    override suspend fun setTableStatus(request: SetTableStatusRequest): ProtoTable =
        mapDomainErrors {
            val status =
                runCatching { TableStatus.valueOf(request.status) }
                    .getOrElse { throw DomainError.Invalid("status", "Nepoznat status: ${request.status}") }
            ProtoMappers.table(
                floorPlan.setTableStatus(
                    caller.require(),
                    requireId(request.restaurantId.toUuidOrNull()),
                    requireId(request.tableId.toUuidOrNull()),
                    status,
                    request.reason.ifBlank { null },
                ),
            )
        }

    override suspend fun retireTable(request: RetireTableRequest): Empty =
        mapDomainErrors {
            floorPlan.retireTable(
                caller.require(),
                requireId(request.restaurantId.toUuidOrNull()),
                requireId(request.tableId.toUuidOrNull()),
            )
            Empty.getDefaultInstance()
        }

    override suspend fun splitTable(request: SplitTableRequest): ProtoTable =
        mapDomainErrors {
            ProtoMappers.table(
                floorPlan.splitTable(
                    caller.require(),
                    requireId(request.restaurantId.toUuidOrNull()),
                    requireId(request.tableId.toUuidOrNull()),
                    request.unitsList.map { it.label to it.seats },
                ),
            )
        }

    override suspend fun unsplitTable(request: UnsplitTableRequest): ProtoTable =
        mapDomainErrors {
            ProtoMappers.table(
                floorPlan.unsplitTable(
                    caller.require(),
                    requireId(request.restaurantId.toUuidOrNull()),
                    requireId(request.tableId.toUuidOrNull()),
                ),
            )
        }

    override suspend fun defineCombination(request: DefineCombinationRequest): ProtoCombination =
        mapDomainErrors {
            val combination =
                Combination(
                    id = EMPTY_UUID,
                    label = request.label,
                    seatsMin = request.seatsMin,
                    seatsMax = request.seatsMax,
                    autoAssignable = request.autoAssignable,
                    unitIds = request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() },
                )
            ProtoMappers.combination(
                floorPlan.defineCombination(caller.require(), requireId(request.restaurantId.toUuidOrNull()), combination),
            )
        }

    override suspend fun retireCombination(request: RetireCombinationRequest): Empty =
        mapDomainErrors {
            floorPlan.retireCombination(
                caller.require(),
                requireId(request.restaurantId.toUuidOrNull()),
                requireId(request.id.toUuidOrNull()),
            )
            Empty.getDefaultInstance()
        }

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")

    private companion object {
        const val DEFAULT_PAGE = 25

        /** Stands for "not supplied"; the service replaces it with a generated id. */
        val EMPTY_UUID: UUID = UUID(0, 0)
    }
}
