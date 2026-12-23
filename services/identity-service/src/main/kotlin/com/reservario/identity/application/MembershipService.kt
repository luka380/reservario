package com.reservario.identity.application

import com.reservario.identity.domain.ScopeType
import com.reservario.identity.infrastructure.IdentityEvents
import com.reservario.identity.infrastructure.RoleRepository
import com.reservario.identity.infrastructure.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/** Role changes that follow from something that happened at a restaurant, not from a person's request. */
@Service
class MembershipService(
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val events: IdentityEvents,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun makeOwner(
        userId: UUID,
        restaurantId: UUID,
    ) {
        val user = users.findById(userId)
        if (user == null) {
            log.error("restaurant {} was opened by {}, who has no account here", restaurantId, userId)
            return
        }
        roles.assign(userId, OWNER, ScopeType.RESTAURANT, restaurantId, grantedBy = null, expiresAt = null)
        events.roleAssigned(user, OWNER, ScopeType.RESTAURANT, restaurantId)
    }

    /** An owner who takes themselves off the rota still owns the place. */
    @Transactional
    fun removeStaffRoles(
        userId: UUID,
        restaurantId: UUID,
    ) {
        val user = users.findById(userId) ?: return
        roles
            .assignmentsOf(userId)
            .filter { it.scopeId == restaurantId && it.roleKey != OWNER }
            .forEach {
                roles.revoke(userId, it.roleKey, ScopeType.RESTAURANT, restaurantId)
                events.roleRevoked(user, it.roleKey, ScopeType.RESTAURANT, restaurantId)
            }
    }

    private companion object {
        const val OWNER = "OWNER"
    }
}
