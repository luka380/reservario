package com.reservario.gateway.web

import com.reservario.contracts.common.v1.PageRequest
import com.reservario.contracts.restaurant.v1.AddPhotoRequest
import com.reservario.contracts.restaurant.v1.CreateRestaurantRequest
import com.reservario.contracts.restaurant.v1.DefineCombinationRequest
import com.reservario.contracts.restaurant.v1.FloorPlanRequest
import com.reservario.contracts.restaurant.v1.GetPhotoRequest
import com.reservario.contracts.restaurant.v1.GetRestaurantRequest
import com.reservario.contracts.restaurant.v1.ListPhotosRequest
import com.reservario.contracts.restaurant.v1.ListRestaurantsRequest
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
import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.security.Permissions
import com.reservario.gateway.security.currentCaller
import com.reservario.gateway.security.requireCaller
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.util.UUID

/**
 * Restaurants and their floor plan.
 *
 * Reading a restaurant and its rooms is public — a guest has to see the place before they can
 * book a table in it. Everything that changes the plan is a manager action, pre-checked here
 * and checked again by restaurant-service.
 */
@RestController
@RequestMapping("/api/restaurants")
class RestaurantController(
    private val clients: ServiceClients,
    private val json: ProtoJson,
    private val permissions: Permissions,
) {
    @GetMapping
    suspend fun list(
        @RequestParam(required = false) query: String?,
        @RequestParam(required = false) city: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<String> =
        json.ok(
            clients.restaurantService.listRestaurants(
                ListRestaurantsRequest
                    .newBuilder()
                    .setQuery(query.orEmpty())
                    .setCity(city.orEmpty())
                    .setPage(PageRequest.newBuilder().setSize(size).setCursor(cursor.orEmpty()))
                    .build(),
                currentCaller().metadata(),
            ),
        )

    /** Where the caller works, and what they own, published or not. */
    @GetMapping("/mine")
    suspend fun mine(): ResponseEntity<String> {
        requireCaller()
        return json.ok(
            clients.restaurantService.listRestaurants(
                ListRestaurantsRequest
                    .newBuilder()
                    .setMine(true)
                    .setPage(PageRequest.newBuilder().setSize(MOST_WORKPLACES))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** Accepts either a UUID or the slug the public site uses, so one route serves both. */
    @GetMapping("/{idOrSlug}")
    suspend fun get(
        @PathVariable idOrSlug: String,
    ): ResponseEntity<String> {
        val request =
            GetRestaurantRequest.newBuilder().apply {
                if (isUuid(idOrSlug)) id = Params.uuid(idOrSlug) else slug = idOrSlug
            }
        return json.ok(clients.restaurantService.getRestaurant(request.build(), currentCaller().metadata()))
    }

    @PostMapping
    suspend fun create(
        @RequestBody body: String,
    ): ResponseEntity<String> {
        // No permission: this is how somebody comes to own a restaurant in the first place.
        requireCaller()
        return json.created(
            clients.restaurantService.createRestaurant(
                json.parse(body, CreateRestaurantRequest.newBuilder()).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/{restaurantId}")
    suspend fun update(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("restaurant:write", restaurantId)
        return json.ok(
            clients.restaurantService.updateRestaurant(
                json
                    .parse(body, UpdateRestaurantRequest.newBuilder())
                    .setId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    // ---- floor plan -------------------------------------------------------

    @GetMapping("/{restaurantId}/floor-plan")
    suspend fun floorPlan(
        @PathVariable restaurantId: String,
        @RequestParam(defaultValue = "false") includeRetired: Boolean,
    ): ResponseEntity<String> {
        // Retired tables are history, and history is staff-only: a guest picking a time has no
        // business seeing the table that was taken out of service last winter.
        if (includeRetired) permissions.require("floorplan:manage", restaurantId)
        return json.ok(
            clients.restaurantService.getFloorPlan(
                FloorPlanRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setIncludeRetired(includeRetired)
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/{restaurantId}/areas")
    suspend fun upsertArea(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("floorplan:manage", restaurantId)
        return json.ok(
            clients.restaurantService.upsertArea(
                json
                    .parse(body, UpsertAreaRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/{restaurantId}/areas/{areaId}")
    suspend fun retireArea(
        @PathVariable restaurantId: String,
        @PathVariable areaId: String,
    ): ResponseEntity<String> {
        permissions.require("floorplan:manage", restaurantId)
        clients.restaurantService.retireArea(
            RetireAreaRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setId(Params.uuid(areaId, "areaId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @PutMapping("/{restaurantId}/tables")
    suspend fun upsertTable(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("floorplan:manage", restaurantId)
        return json.ok(
            clients.restaurantService.upsertTable(
                json
                    .parse(body, UpsertTableRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/{restaurantId}/tables/{tableId}/status")
    suspend fun setTableStatus(
        @PathVariable restaurantId: String,
        @PathVariable tableId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("table:manage", restaurantId)
        return json.ok(
            clients.restaurantService.setTableStatus(
                json
                    .parse(body, SetTableStatusRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setTableId(Params.uuid(tableId, "tableId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/{restaurantId}/tables/{tableId}")
    suspend fun retireTable(
        @PathVariable restaurantId: String,
        @PathVariable tableId: String,
    ): ResponseEntity<String> {
        permissions.require("floorplan:manage", restaurantId)
        clients.restaurantService.retireTable(
            RetireTableRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setTableId(Params.uuid(tableId, "tableId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    /** Splitting a six-top into two threes for two couples: a floor action, not a plan edit. */
    @PostMapping("/{restaurantId}/tables/{tableId}/split")
    suspend fun splitTable(
        @PathVariable restaurantId: String,
        @PathVariable tableId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("table:manage", restaurantId)
        return json.ok(
            clients.restaurantService.splitTable(
                json
                    .parse(body, SplitTableRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setTableId(Params.uuid(tableId, "tableId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/{restaurantId}/tables/{tableId}/unsplit")
    suspend fun unsplitTable(
        @PathVariable restaurantId: String,
        @PathVariable tableId: String,
    ): ResponseEntity<String> {
        permissions.require("table:manage", restaurantId)
        return json.ok(
            clients.restaurantService.unsplitTable(
                UnsplitTableRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setTableId(Params.uuid(tableId, "tableId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/{restaurantId}/combinations")
    suspend fun defineCombination(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("floorplan:manage", restaurantId)
        return json.ok(
            clients.restaurantService.defineCombination(
                json
                    .parse(body, DefineCombinationRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/{restaurantId}/combinations/{combinationId}")
    suspend fun retireCombination(
        @PathVariable restaurantId: String,
        @PathVariable combinationId: String,
    ): ResponseEntity<String> {
        permissions.require("floorplan:manage", restaurantId)
        clients.restaurantService.retireCombination(
            RetireCombinationRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setId(Params.uuid(combinationId, "combinationId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    // ---- photos -----------------------------------------------------------

    @GetMapping("/{restaurantId}/photos")
    suspend fun photos(
        @PathVariable restaurantId: String,
    ): ResponseEntity<String> =
        json.ok(
            clients.restaurantService.listPhotos(
                ListPhotosRequest.newBuilder().setRestaurantId(Params.uuid(restaurantId, "restaurantId")).build(),
                currentCaller().metadata(),
            ),
        )

    /** The picture itself. One id is always the same picture, so a browser may keep it. */
    @GetMapping("/{restaurantId}/photos/{photoId}")
    suspend fun photo(
        @PathVariable restaurantId: String,
        @PathVariable photoId: String,
    ): ResponseEntity<ByteArray> {
        val photo =
            clients.restaurantService.getPhoto(
                GetPhotoRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setId(Params.uuid(photoId, "photoId"))
                    .build(),
                currentCaller().metadata(),
            )
        return ResponseEntity
            .ok()
            .contentType(MediaType.parseMediaType(photo.contentType))
            .header("X-Content-Type-Options", "nosniff")
            .cacheControl(CacheControl.maxAge(PHOTO_CACHE).cachePublic().immutable())
            .body(photo.content.toByteArray())
    }

    @PostMapping("/{restaurantId}/photos")
    suspend fun addPhoto(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("restaurant:write", restaurantId)
        return json.created(
            clients.restaurantService.addPhoto(
                json
                    .parse(body, AddPhotoRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/{restaurantId}/photos/{photoId}")
    suspend fun retirePhoto(
        @PathVariable restaurantId: String,
        @PathVariable photoId: String,
    ): ResponseEntity<String> {
        permissions.require("restaurant:write", restaurantId)
        clients.restaurantService.retirePhoto(
            RetirePhotoRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setId(Params.uuid(photoId, "photoId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    private fun isUuid(value: String) = runCatching { UUID.fromString(value) }.isSuccess

    private companion object {
        const val MOST_WORKPLACES = 100
        val PHOTO_CACHE: Duration = Duration.ofDays(30)
    }
}
