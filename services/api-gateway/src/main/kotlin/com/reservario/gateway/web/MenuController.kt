package com.reservario.gateway.web

import com.reservario.contracts.ordering.v1.GetMenuRequest
import com.reservario.contracts.ordering.v1.GetMenuSetupRequest
import com.reservario.contracts.ordering.v1.ListPricesRequest
import com.reservario.contracts.ordering.v1.RetireItemRequest
import com.reservario.contracts.ordering.v1.RetireModifierGroupRequest
import com.reservario.contracts.ordering.v1.RetireSectionRequest
import com.reservario.contracts.ordering.v1.SetItemAvailabilityRequest
import com.reservario.contracts.ordering.v1.SetPriceRequest
import com.reservario.contracts.ordering.v1.UpsertItemRequest
import com.reservario.contracts.ordering.v1.UpsertMenuRequest
import com.reservario.contracts.ordering.v1.UpsertModifierGroupRequest
import com.reservario.contracts.ordering.v1.UpsertPriceListRequest
import com.reservario.contracts.ordering.v1.UpsertSectionRequest
import com.reservario.contracts.ordering.v1.UpsertTaxRateRequest
import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.security.Permissions
import com.reservario.gateway.security.currentCaller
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

/**
 * The menu, its prices and its taxes.
 *
 * Reading it is public — a guest deciding where to eat wants to see the food. The `at`
 * parameter asks for the menu as it stood at a moment in time, which is how a receipt from
 * last week can still be explained: prices are versioned, not overwritten.
 */
@RestController
@RequestMapping("/api/restaurants/{restaurantId}/menu")
class MenuController(
    private val clients: ServiceClients,
    private val json: ProtoJson,
    private val permissions: Permissions,
) {
    @GetMapping
    suspend fun get(
        @PathVariable restaurantId: String,
        @RequestParam(required = false) menuId: String?,
        @RequestParam(required = false) at: String?,
        @RequestParam(defaultValue = "false") includeUnavailable: Boolean,
    ): ResponseEntity<String> {
        // What has run out is for the waiter to know; the guest sees a shorter menu.
        if (includeUnavailable) permissions.require("order:create", restaurantId)
        val request =
            GetMenuRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setIncludeUnavailable(includeUnavailable)
        menuId?.takeIf(String::isNotBlank)?.let { request.menuId = Params.uuid(it, "menuId") }
        Params.instant(at, "at")?.let { request.at = it }
        return json.ok(clients.menuService.getMenu(request.build(), currentCaller().metadata()))
    }

    /** Everything it takes to edit the menu, including what no guest gets to see. */
    @GetMapping("/setup")
    suspend fun setup(
        @PathVariable restaurantId: String,
    ): ResponseEntity<String> {
        permissions.require("menu:manage", restaurantId)
        return json.ok(
            clients.menuService.getMenuSetup(
                GetMenuSetupRequest.newBuilder().setRestaurantId(Params.uuid(restaurantId, "restaurantId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping
    suspend fun upsertMenu(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("menu:manage", restaurantId)
        return json.ok(
            clients.menuService.upsertMenu(
                json
                    .parse(body, UpsertMenuRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/{menuId}/sections")
    suspend fun upsertSection(
        @PathVariable restaurantId: String,
        @PathVariable menuId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("menu:manage", restaurantId)
        return json.ok(
            clients.menuService.upsertSection(
                json
                    .parse(body, UpsertSectionRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setMenuId(Params.uuid(menuId, "menuId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/sections/{sectionId}")
    suspend fun retireSection(
        @PathVariable restaurantId: String,
        @PathVariable sectionId: String,
    ): ResponseEntity<String> {
        permissions.require("menu:manage", restaurantId)
        clients.menuService.retireSection(
            RetireSectionRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setSectionId(Params.uuid(sectionId, "sectionId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @PutMapping("/items")
    suspend fun upsertItem(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("menu:manage", restaurantId)
        return json.ok(
            clients.menuService.upsertItem(
                json
                    .parse(body, UpsertItemRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** The eighty-sixed dish. Whoever takes the orders is the first to hear that it is gone. */
    @PostMapping("/items/{itemId}/availability")
    suspend fun setAvailability(
        @PathVariable restaurantId: String,
        @PathVariable itemId: String,
        @RequestParam available: Boolean,
    ): ResponseEntity<String> {
        permissions.require("order:modify", restaurantId)
        return json.ok(
            clients.menuService.setItemAvailability(
                SetItemAvailabilityRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setItemId(Params.uuid(itemId, "itemId"))
                    .setAvailable(available)
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/items/{itemId}")
    suspend fun retireItem(
        @PathVariable restaurantId: String,
        @PathVariable itemId: String,
    ): ResponseEntity<String> {
        permissions.require("menu:manage", restaurantId)
        clients.menuService.retireItem(
            RetireItemRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setItemId(Params.uuid(itemId, "itemId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @PutMapping("/price-lists")
    suspend fun upsertPriceList(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("price:manage", restaurantId)
        return json.ok(
            clients.menuService.upsertPriceList(
                json
                    .parse(body, UpsertPriceListRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /**
     * Sets a price from a moment onward.
     *
     * The old price is not replaced. A bill printed before the change has to keep adding up
     * for as long as anyone might ask about it.
     */
    @PostMapping("/prices")
    suspend fun setPrice(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("price:manage", restaurantId)
        clients.menuService.setPrice(
            json
                .parse(body, SetPriceRequest.newBuilder())
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/price-lists/{priceListId}/prices")
    suspend fun prices(
        @PathVariable restaurantId: String,
        @PathVariable priceListId: String,
    ): ResponseEntity<String> {
        permissions.require("menu:manage", restaurantId)
        return json.ok(
            clients.menuService.listPrices(
                ListPricesRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setPriceListId(Params.uuid(priceListId, "priceListId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/modifier-groups/{groupId}")
    suspend fun retireModifierGroup(
        @PathVariable restaurantId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<String> {
        permissions.require("menu:manage", restaurantId)
        clients.menuService.retireModifierGroup(
            RetireModifierGroupRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setId(Params.uuid(groupId, "groupId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @PutMapping("/modifier-groups")
    suspend fun upsertModifierGroup(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("menu:manage", restaurantId)
        return json.ok(
            clients.menuService.upsertModifierGroup(
                json
                    .parse(body, UpsertModifierGroupRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/tax-rates")
    suspend fun upsertTaxRate(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("price:manage", restaurantId)
        return json.ok(
            clients.menuService.upsertTaxRate(
                json
                    .parse(body, UpsertTaxRateRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }
}
