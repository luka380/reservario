package com.reservario.restaurant

import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.testing.TestTokens
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import java.util.UUID

/**
 * Stands in for identity-service.
 *
 * restaurant-service verifies tokens against published keys, so a test only needs to publish
 * a key and mint tokens with it — running a second service to prove that a manager cannot
 * edit another restaurant's schedule would test the wrong thing.
 */
object TestIdentity {
    val jwkSource = TestTokens.jwkSource

    /** Mirrors the roles seeded by identity-service's V2 migration. */
    val catalog =
        PermissionCatalog { role ->
            when (role) {
                "OWNER", "ADMIN" -> setOf("*")
                "MANAGER" ->
                    setOf(
                        "restaurant:read",
                        "table:manage",
                        "schedule:read",
                        "schedule:write:template",
                        "schedule:write:today",
                        "schedule:override:future",
                        "staff:read",
                        "staff:manage",
                        "shift:manage",
                        "assignment:manage",
                        "floorplan:manage",
                    )
                "HOST" -> setOf("restaurant:read", "schedule:read", "schedule:write:today", "table:manage")
                "SERVER" -> setOf("restaurant:read", "schedule:read")
                else -> emptySet()
            }
        }

    fun token(
        userId: UUID = UUID.randomUUID(),
        displayName: String = "Marko Petrović",
        scopes: List<Pair<UUID?, List<String>>> = emptyList(),
        emailVerified: Boolean = true,
    ): String = TestTokens.sign(userId, displayName, scopes, emailVerified)
}

@TestConfiguration
class TestIdentityConfiguration {
    @Bean
    fun jwkSource(): JwkSource = TestIdentity.jwkSource

    @Bean
    fun permissionCatalog(): PermissionCatalog = TestIdentity.catalog
}
