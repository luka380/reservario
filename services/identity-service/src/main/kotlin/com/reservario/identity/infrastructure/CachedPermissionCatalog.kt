package com.reservario.identity.infrastructure

import com.reservario.platform.security.PermissionCatalog
import java.util.concurrent.atomic.AtomicReference

/**
 * The role-to-permission map, cached until the catalogue itself changes.
 *
 * Keyed on `permission_version` rather than on a time-to-live: a grant added by a migration
 * or an admin takes effect on the next request, and nothing else invalidates it.
 */
class CachedPermissionCatalog(
    private val roles: RoleRepository,
) : PermissionCatalog {
    private data class Snapshot(
        val version: Int,
        val byRole: Map<String, Set<String>>,
    )

    private val snapshot = AtomicReference(Snapshot(NEVER_LOADED, emptyMap()))

    override fun permissionsOf(role: String): Set<String> = current().byRole[role].orEmpty()

    private fun current(): Snapshot {
        val version = roles.permissionVersion()
        val existing = snapshot.get()
        if (existing.version == version) return existing

        val refreshed = Snapshot(version, roles.permissionCatalog())
        snapshot.set(refreshed)
        return refreshed
    }

    private companion object {
        const val NEVER_LOADED = -1
    }
}
