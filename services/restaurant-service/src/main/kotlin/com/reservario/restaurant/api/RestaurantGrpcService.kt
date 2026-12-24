package com.reservario.restaurant.api

import com.google.protobuf.ByteString
import com.google.protobuf.Empty
import com.reservario.contracts.restaurant.v1.AddPhotoRequest
import com.reservario.contracts.restaurant.v1.CreateRestaurantRequest
import com.reservario.contracts.restaurant.v1.DefineCombinationRequest
import com.reservario.contracts.restaurant.v1.FloorPlanRequest
import com.reservario.contracts.restaurant.v1.GetPhotoRequest
import com.reservario.contracts.restaurant.v1.GetRestaurantRequest
import com.reservario.contracts.restaurant.v1.ListPhotosRequest
import com.reservario.contracts.restaurant.v1.ListPhotosResponse
import com.reservario.contracts.restaurant.v1.ListRestaurantsRequest
import com.reservario.contracts.restaurant.v1.ListRestaurantsResponse
import com.reservario.contracts.restaurant.v1.RestaurantServiceGrpcKt
import com.reservario.contracts.restaurant.v1.RetireAreaRequest
import com.reservario.contracts.restaurant.v1.RetireCombinationRequest
import com.reservario.contracts.restaurant.v1.RetirePhotoRequest
import com.reservario.contracts.restaurant.v1.RetireTableRequest
import com.reservario.contracts.restaurant.v1.SetTableStatusRequest
import com.reservario.contracts.restaurant.v1.SplitTableRequest
import com.reservario.contracts.restaurant.v1.UnsplitTableRequest
import com.reservario.contracts.restaurant.v1.UpdateRestaurantRequest
import com.reservario.contracts.restaurant.v1.UpsertAreaRequest
import com.reservario.contracts.restaurant.v1.UpsertTableRequest
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.restaurant.application.ClosingForGood
import com.reservario.restaurant.application.FloorPlanAppService
import com.reservario.restaurant.application.PhotoAppService
import com.reservario.restaurant.application.RestaurantAppService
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
import com.reservario.contracts.restaurant.v1.Photo as ProtoPhoto
import com.reservario.contracts.restaurant.v1.PhotoContent as ProtoPhotoContent
import com.reservario.contracts.restaurant.v1.Restaurant as ProtoRestaurant
import com.reservario.contracts.restaurant.v1.Table as ProtoTable

@Component
class RestaurantGrpcService(
    private val restaurants: RestaurantAppService,
    private val closing: ClosingForGood,
    private val photos: PhotoAppService,
    private val floorPlan: FloorPlanAppService,
    private val caller: CallerResolver,
) : RestaurantServiceGrpcKt.RestaurantServiceCoroutineImplBase() {
    override suspend fun getRestaurant(request: GetRestaurantRequest): ProtoRestaurant =
        mapDomainErrors {
            val byId = request.id.toUuidOrNull()
            val restaurant =
                when {
                    byId != null -> restaurants.get(caller.orNull(), byId)
                    request.slug.isNotBlank() -> restaurants.getBySlug(caller.orNull(), request.slug)
                    else -> throw DomainError.Invalid("id", "Navedite id ili adresu restorana")
                }
            ProtoMappers.restaurant(restaurant)
        }

    override suspend fun listRestaurants(request: ListRestaurantsRequest): ListRestaurantsResponse =
        mapDomainErrors {
            val found =
                if (request.mine) {
                    restaurants.mine(caller.require())
                } else {
                    restaurants.search(
                        query = request.query.ifBlank { null },
                        city = request.city.ifBlank { null },
                        limit = if (request.page.size > 0) request.page.size else DEFAULT_PAGE,
                    )
                }
            ListRestaurantsResponse.newBuilder().addAllRestaurants(found.map(ProtoMappers::restaurant)).build()
        }

    override suspend fun createRestaurant(request: CreateRestaurantRequest): ProtoRestaurant =
        mapDomainErrors {
            val owner = caller.require()
            val restaurant =
                Restaurant(
                    id = EMPTY_UUID,
                    slug = request.slug,
                    name = request.name.trim(),
                    description = request.description.ifBlank { null },
                    timezone = request.timezone.ifBlank { DEFAULT_TIMEZONE },
                    currency = request.currency.ifBlank { DEFAULT_CURRENCY },
                    phone = request.phone.ifBlank { null },
                    email = request.email.ifBlank { null },
                    addressLine = request.addressLine.ifBlank { null },
                    city = request.city.ifBlank { null },
                    bookingHorizonDays = request.bookingHorizonDays.orDefault(DEFAULT_HORIZON),
                    minPartySize = request.minPartySize.orDefault(1),
                    maxPartySize = request.maxPartySize.orDefault(DEFAULT_MAX_PARTY),
                    ownerUserId = owner.subject,
                )
            ProtoMappers.restaurant(restaurants.create(owner, restaurant))
        }

    override suspend fun updateRestaurant(request: UpdateRestaurantRequest): ProtoRestaurant =
        mapDomainErrors {
            val id = requireId(request.id.toUuidOrNull())
            val change = { existing: Restaurant -> request.appliedTo(existing) }
            val updated =
                if (request.status == Restaurant.RETIRED) {
                    closing.close(caller.require(), id, request.expectedVersion, change)
                } else {
                    restaurants.update(caller.require(), id, request.expectedVersion, change)
                }
            ProtoMappers.restaurant(updated)
        }

    private fun UpdateRestaurantRequest.appliedTo(existing: Restaurant): Restaurant =
        existing.copy(
            name = name.trim().ifBlank { existing.name },
            description = if (hasDescription()) description.ifBlank { null } else existing.description,
            phone = if (hasPhone()) phone.ifBlank { null } else existing.phone,
            email = if (hasEmail()) email.ifBlank { null } else existing.email,
            addressLine = if (hasAddressLine()) addressLine.ifBlank { null } else existing.addressLine,
            city = if (hasCity()) city.ifBlank { null } else existing.city,
            bookingHorizonDays = bookingHorizonDays.orDefault(existing.bookingHorizonDays),
            minPartySize = minPartySize.orDefault(existing.minPartySize),
            maxPartySize = maxPartySize.orDefault(existing.maxPartySize),
            status = status.ifBlank { existing.status },
            taxNumber = if (hasTaxNumber()) taxNumber.trim().ifBlank { null } else existing.taxNumber,
        )

    /** Zero on the wire is "not sent"; anything else, sensible or not, is for the domain to judge. */
    private fun Int.orDefault(default: Int): Int = if (this == 0) default else this

    override suspend fun listPhotos(request: ListPhotosRequest): ListPhotosResponse =
        mapDomainErrors {
            // Asked through the restaurant first, so a draft's pictures are as hidden as it is.
            val restaurant = restaurants.get(caller.orNull(), requireId(request.restaurantId.toUuidOrNull()))
            ListPhotosResponse.newBuilder().addAllPhotos(photos.list(restaurant.id).map(ProtoMappers::photo)).build()
        }

    override suspend fun getPhoto(request: GetPhotoRequest): ProtoPhotoContent =
        mapDomainErrors {
            val photo = photos.content(requireId(request.restaurantId.toUuidOrNull()), requireId(request.id.toUuidOrNull()))
            ProtoPhotoContent
                .newBuilder()
                .setContentType(photo.contentType)
                .setContent(ByteString.copyFrom(photo.content))
                .build()
        }

    override suspend fun addPhoto(request: AddPhotoRequest): ProtoPhoto =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            ProtoMappers.photo(
                photos.add(caller.require(), restaurantId, request.caption.trim().ifBlank { null }, request.content.toByteArray()),
            )
        }

    override suspend fun retirePhoto(request: RetirePhotoRequest): Empty =
        mapDomainErrors {
            photos.retire(caller.require(), requireId(request.restaurantId.toUuidOrNull()), requireId(request.id.toUuidOrNull()))
            Empty.getDefaultInstance()
        }

    override suspend fun getFloorPlan(request: FloorPlanRequest): ProtoFloorPlan =
        mapDomainErrors {
            val restaurantId = request.restaurantId.toUuidOrNull() ?: throw DomainError.Invalid("restaurantId", "Obavezan")
            restaurants.get(caller.orNull(), restaurantId)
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
                    name = request.name.trim(),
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
                    label = request.label.trim(),
                    seatsMin = request.seatsMin.orDefault(1),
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
                    id = request.id.toUuidOrNull() ?: EMPTY_UUID,
                    label = request.label.trim(),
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
        const val DEFAULT_TIMEZONE = "Europe/Belgrade"
        const val DEFAULT_CURRENCY = "RSD"
        const val DEFAULT_HORIZON = 60
        const val DEFAULT_MAX_PARTY = 20

        /** Stands for "not supplied"; the service replaces it with a generated id. */
        val EMPTY_UUID: UUID = UUID(0, 0)
    }
}
