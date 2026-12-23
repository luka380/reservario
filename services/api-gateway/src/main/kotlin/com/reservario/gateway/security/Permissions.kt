package com.reservario.gateway.security

import com.reservario.gateway.web.GatewayException
import com.reservario.gateway.web.Params
import com.reservario.platform.security.PermissionEvaluator
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * The gateway's own permission check.
 *
 * Not the one that counts: every service checks again. This one answers at once and shows, next to
 * each route, what it takes.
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
                "Nemate ovlašćenje za ovu radnju",
                mapOf("permission" to permission),
            )
        }
    }

    suspend fun require(
        permission: String,
        restaurantId: String,
    ) = require(permission, UUID.fromString(Params.uuid(restaurantId, "restaurantId").value))
}
