package com.reservario.gateway.security

import com.reservario.gateway.web.GatewayException
import com.reservario.gateway.web.Params
import com.reservario.platform.security.PermissionEvaluator
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * The gateway's permission pre-check.
 *
 * Deliberately *not* the authoritative one — every service checks again, because the gateway
 * is reachable-around. This exists so a manager clicking something they may not do gets an
 * immediate, translated 403 instead of a round trip, and so the check is written down next
 * to the route where a reader can see it.
 */
@Component
class Permissions(
    private val evaluator: PermissionEvaluator,
) {
    suspend fun require(
        permission: String,
        restaurantId: UUID? = null,
    ) {
        val token = requireCaller()
        if (!evaluator.has(token, permission, restaurantId)) {
            throw GatewayException(
                HttpStatus.FORBIDDEN,
                "PERMISSION_DENIED",
                "Nemate ovlascenje za ovu radnju",
                mapOf("permission" to permission),
            )
        }
    }

    suspend fun require(
        permission: String,
        restaurantId: String,
    ) = require(permission, UUID.fromString(Params.uuid(restaurantId, "restaurantId").value))

    suspend fun has(
        permission: String,
        restaurantId: UUID?,
    ): Boolean = currentCaller().token?.let { evaluator.has(it, permission, restaurantId) } ?: false
}
