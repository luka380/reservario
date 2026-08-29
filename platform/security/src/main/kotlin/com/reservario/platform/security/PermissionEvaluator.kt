package com.reservario.platform.security

import com.reservario.platform.core.error.DomainError
import java.util.UUID

/**
 * Role to permissions. Implemented over a Redis cache keyed by the token's `perm_ver`,
 * so a change to the catalogue invalidates every cached copy at once.
 */
fun interface PermissionCatalog {
    fun permissionsOf(role: String): Set<String>
}

/** Decides whether a token may do something at a restaurant. */
class PermissionEvaluator(
    private val catalog: PermissionCatalog,
) {
    fun has(
        token: AccessToken,
        permission: String,
        restaurantId: UUID?,
    ): Boolean =
        token.rolesAt(restaurantId).any { role ->
            val granted = catalog.permissionsOf(role)
            WILDCARD in granted || permission in granted
        }

    fun require(
        token: AccessToken,
        permission: String,
        restaurantId: UUID?,
    ) {
        if (!has(token, permission, restaurantId)) {
            throw DomainError.PermissionDenied(permission)
        }
    }

    private companion object {
        const val WILDCARD = "*"
    }
}
