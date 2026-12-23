package com.reservario.platform.security

import java.time.Instant
import java.util.UUID

/**
 * A role held either globally ([restaurantId] null, reserved for ADMIN) or at one restaurant.
 *
 * The same person can be a manager at one restaurant and a server at another; the scope is
 * what keeps those apart.
 */
data class RestaurantScope(
    val restaurantId: UUID?,
    val roles: Set<String>,
)

/**
 * The verified contents of an access token.
 *
 * Carries roles rather than resolved permissions: tokens stay small no matter how many
 * restaurants a user works at, and a permission change takes effect on the next request
 * instead of after the token expires. See ADR-0003.
 */
data class AccessToken(
    val subject: UUID,
    val sessionId: UUID,
    val displayName: String,
    val scopes: List<RestaurantScope>,
    val permVersion: Int,
    /** Whether they have shown that their email address is theirs. */
    val emailVerified: Boolean = false,
    val issuedAt: Instant = Instant.EPOCH,
    val expiresAt: Instant = Instant.MAX,
) {
    /** Roles that apply at [restaurantId], including any held globally. */
    fun rolesAt(restaurantId: UUID?): Set<String> =
        scopes
            .filter { it.restaurantId == null || it.restaurantId == restaurantId }
            .flatMapTo(mutableSetOf()) { it.roles }
}
