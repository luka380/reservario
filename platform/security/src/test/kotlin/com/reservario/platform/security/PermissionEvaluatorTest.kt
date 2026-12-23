package com.reservario.platform.security

import com.reservario.platform.core.error.DomainError
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PermissionEvaluatorTest {
    private val restaurantA = UUID.randomUUID()
    private val restaurantB = UUID.randomUUID()

    private val catalog =
        PermissionCatalog { role ->
            when (role) {
                "SERVER" -> setOf("reservation:read", "order:create", "payment:take")
                "MANAGER" -> setOf("reservation:read", "order:create", "order:void", "schedule:write:template")
                "ADMIN" -> setOf("*")
                else -> emptySet()
            }
        }
    private val evaluator = PermissionEvaluator(catalog)

    private fun token(vararg scopes: RestaurantScope) =
        AccessToken(
            subject = UUID.randomUUID(),
            sessionId = UUID.randomUUID(),
            displayName = "Test",
            scopes = scopes.toList(),
            permVersion = 1,
        )

    @Test
    fun `a manager at one restaurant has no manager rights at another`() {
        val subject = token(RestaurantScope(restaurantA, setOf("MANAGER")))

        assertTrue(evaluator.has(subject, "order:void", restaurantA))
        assertFalse(evaluator.has(subject, "order:void", restaurantB))
    }

    @Test
    fun `a global admin has every permission everywhere`() {
        val subject = token(RestaurantScope(null, setOf("ADMIN")))

        assertTrue(evaluator.has(subject, "order:void", restaurantA))
        assertTrue(evaluator.has(subject, "user:manage", restaurantB))
    }

    @Test
    fun `an unknown role grants nothing`() {
        val subject = token(RestaurantScope(restaurantA, setOf("NOT_A_REAL_ROLE")))

        assertFalse(evaluator.has(subject, "reservation:read", restaurantA))
    }

    @Test
    fun `roles from several restaurants do not leak into each other`() {
        val subject =
            token(
                RestaurantScope(restaurantA, setOf("MANAGER")),
                RestaurantScope(restaurantB, setOf("SERVER")),
            )

        assertTrue(evaluator.has(subject, "order:void", restaurantA))
        assertFalse(evaluator.has(subject, "order:void", restaurantB))
        assertTrue(evaluator.has(subject, "payment:take", restaurantB))
    }

    @Test
    fun `require throws the domain error naming the missing permission`() {
        val subject = token(RestaurantScope(restaurantA, setOf("SERVER")))

        val error = assertFailsWith<DomainError.PermissionDenied> { evaluator.require(subject, "order:void", restaurantA) }

        assertEquals("order:void", error.metadata["permission"])
    }

    @Test
    fun `require passes silently when the permission is held`() {
        evaluator.require(token(RestaurantScope(restaurantA, setOf("SERVER"))), "order:create", restaurantA)
    }
}
