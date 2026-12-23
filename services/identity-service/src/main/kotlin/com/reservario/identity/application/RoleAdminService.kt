package com.reservario.identity.application

import com.reservario.identity.domain.ScopeType
import com.reservario.identity.infrastructure.IdentityEvents
import com.reservario.identity.infrastructure.RoleRepository
import com.reservario.identity.infrastructure.UserRepository
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class RoleAdminService(
    private val roles: RoleRepository,
    private val users: UserRepository,
    private val permissions: PermissionEvaluator,
    private val events: IdentityEvents,
) {
    @Transactional
    fun assign(
        caller: AccessToken,
        userId: UUID,
        roleKey: String,
        scopeType: ScopeType,
        scopeId: UUID?,
        expiresAt: Instant?,
    ) {
        authorise(caller, scopeType, scopeId)
        checkScopeIsAllowedForRole(roleKey, scopeType)
        val target = users.findById(userId) ?: throw DomainError.NotFound("user", userId.toString())

        roles.assign(userId, roleKey, scopeType, scopeId, grantedBy = caller.subject, expiresAt = expiresAt)
        events.roleAssigned(target, roleKey, scopeType, scopeId, caller.displayName)
    }

    @Transactional
    fun revoke(
        caller: AccessToken,
        userId: UUID,
        roleKey: String,
        scopeType: ScopeType,
        scopeId: UUID?,
    ) {
        authorise(caller, scopeType, scopeId)
        val target = users.findById(userId) ?: throw DomainError.NotFound("user", userId.toString())

        if (roleKey == OWNER_ROLE && scopeId != null) requireAnotherOwner(scopeId, userId)
        val removed = roles.revoke(userId, roleKey, scopeType, scopeId)
        if (removed == 0) return

        events.roleRevoked(target, roleKey, scopeType, scopeId, caller.displayName)
    }

    /**
     * A global grant is a platform-wide decision and needs a platform administrator; a
     * restaurant grant only needs user:manage at that restaurant, which is what stops a
     * manager at one restaurant from handing out roles at another.
     */
    private fun authorise(
        caller: AccessToken,
        scopeType: ScopeType,
        scopeId: UUID?,
    ) {
        if (scopeType == ScopeType.GLOBAL) {
            if (ADMIN_ROLE !in caller.rolesAt(null)) throw DomainError.PermissionDenied("user:manage (global)")
            return
        }
        val restaurant = scopeId ?: throw DomainError.Invalid("scopeId", "Nedostaje restoran za dodelu uloge")
        permissions.require(caller, "user:manage", restaurant)
    }

    private fun checkScopeIsAllowedForRole(
        roleKey: String,
        scopeType: ScopeType,
    ) {
        val allowed = roles.assignableScopeOf(roleKey)
        val fits = allowed == "BOTH" || allowed == scopeType.name
        if (!fits) {
            throw DomainError.Invalid("roleKey", "Uloga $roleKey se ne može dodeliti na nivou ${scopeType.name}")
        }
    }

    /** A restaurant nobody owns is one nobody can hand to anybody. */
    private fun requireAnotherOwner(
        restaurantId: UUID,
        leaving: UUID,
    ) {
        val owners = roles.lockHolders(OWNER_ROLE, restaurantId)
        if (leaving in owners && owners.size == 1) {
            throw DomainError.Conflict("Restoran mora imati bar jednog vlasnika. Prvo dodajte drugog.")
        }
    }

    private companion object {
        const val ADMIN_ROLE = "ADMIN"
        const val OWNER_ROLE = "OWNER"
    }
}
