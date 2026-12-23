package com.reservario.gateway.web

import com.google.protobuf.Empty
import com.reservario.contracts.common.v1.PageRequest
import com.reservario.contracts.identity.v1.AssignRoleRequest
import com.reservario.contracts.identity.v1.FindUserRequest
import com.reservario.contracts.identity.v1.ListUsersRequest
import com.reservario.contracts.identity.v1.RevokeRoleRequest
import com.reservario.contracts.notification.v1.ListNotificationsRequest
import com.reservario.contracts.notification.v1.MarkAllReadRequest
import com.reservario.contracts.notification.v1.MarkReadRequest
import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.security.Permissions
import com.reservario.gateway.security.currentCaller
import com.reservario.gateway.security.requireCaller
import com.reservario.platform.security.PermissionCatalog
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** The caller's own view of the system: what they may do, and what they have been told. */
@RestController
@RequestMapping("/api")
class AccountController(
    private val clients: ServiceClients,
    private val json: ProtoJson,
    private val permissions: Permissions,
    private val catalog: PermissionCatalog,
) {
    /**
     * The permissions the caller holds at a restaurant.
     *
     * The web client uses this to decide which buttons to draw. It is a convenience, not a
     * control: hiding a button stops nobody, which is why the same permission is checked
     * again here and a third time inside the service that does the work.
     */
    @GetMapping("/me/permissions")
    suspend fun myPermissions(
        @RequestParam(required = false) restaurantId: String?,
    ): Map<String, Any> {
        val token = requireCaller()
        val scope = restaurantId?.takeIf(String::isNotBlank)?.let { UUID.fromString(Params.uuid(it, "restaurantId").value) }
        val roles = token.rolesAt(scope)
        return mapOf(
            "restaurantId" to (restaurantId ?: ""),
            "roles" to roles.sorted(),
            "permissions" to roles.flatMapTo(mutableSetOf(), catalog::permissionsOf).sorted(),
        )
    }

    // ---- notifications ----------------------------------------------------

    @GetMapping("/notifications")
    suspend fun notifications(
        @RequestParam(defaultValue = "false") unreadOnly: Boolean,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "30") size: Int,
    ): ResponseEntity<String> {
        requireCaller()
        return json.ok(
            clients.notificationService.list(
                ListNotificationsRequest
                    .newBuilder()
                    .setUnreadOnly(unreadOnly)
                    .setPage(PageRequest.newBuilder().setSize(size).setCursor(cursor.orEmpty()))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @GetMapping("/notifications/unread-count")
    suspend fun unreadCount(): ResponseEntity<String> {
        requireCaller()
        return json.ok(
            clients.notificationService.getUnreadCount(Empty.getDefaultInstance(), currentCaller().metadata()),
        )
    }

    @PostMapping("/notifications/{id}/read")
    suspend fun markRead(
        @PathVariable id: String,
    ): ResponseEntity<String> {
        requireCaller()
        clients.notificationService.markRead(
            MarkReadRequest.newBuilder().setId(Params.uuid(id)).build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/notifications/read-all")
    suspend fun markAllRead(
        @RequestParam(required = false) restaurantId: String?,
    ): ResponseEntity<String> {
        requireCaller()
        val request = MarkAllReadRequest.newBuilder()
        restaurantId?.takeIf(String::isNotBlank)?.let { request.restaurantId = Params.uuid(it, "restaurantId") }
        clients.notificationService.markAllRead(request.build(), currentCaller().metadata())
        return ResponseEntity.noContent().build()
    }

    // ---- who works here ---------------------------------------------------

    @GetMapping("/restaurants/{restaurantId}/users")
    suspend fun users(
        @PathVariable restaurantId: String,
        @RequestParam(required = false) query: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "25") size: Int,
    ): ResponseEntity<String> {
        permissions.require("user:manage", restaurantId)
        return json.ok(
            clients.identityService.listUsers(
                ListUsersRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setQuery(query.orEmpty())
                    .setPage(PageRequest.newBuilder().setSize(size).setCursor(cursor.orEmpty()))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /**
     * One person by their exact address, for taking them on.
     *
     * Nobody gets to look through the accounts: whoever manages the staff has to know the
     * address already. It is in the body because addresses do not belong in a log of URLs.
     */
    @PostMapping("/restaurants/{restaurantId}/users/lookup")
    suspend fun findUser(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("staff:manage", restaurantId)
        return json.ok(
            clients.identityService.findUser(
                json
                    .parse(body, FindUserRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/restaurants/{restaurantId}/users/roles")
    suspend fun assignRole(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("user:manage", restaurantId)
        // The scope comes from the path, not the body: a manager granting a role may only
        // grant it at the restaurant they are managing, whatever the request says.
        clients.identityService.assignRole(
            json
                .parse(body, AssignRoleRequest.newBuilder())
                .setScopeType("RESTAURANT")
                .setScopeId(Params.uuid(restaurantId, "restaurantId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @DeleteMapping("/restaurants/{restaurantId}/users/roles")
    suspend fun revokeRole(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("user:manage", restaurantId)
        clients.identityService.revokeRole(
            json
                .parse(body, RevokeRoleRequest.newBuilder())
                .setScopeType("RESTAURANT")
                .setScopeId(Params.uuid(restaurantId, "restaurantId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }
}
