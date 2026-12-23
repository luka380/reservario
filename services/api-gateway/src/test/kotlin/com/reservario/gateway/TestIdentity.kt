package com.reservario.gateway

import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.testing.TestTokens
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import java.time.Instant
import java.util.UUID

/**
 * Signs the tokens the gateway will verify.
 *
 * The gateway's own copy of the keys and the catalogue is replaced here, so the test is
 * about what the edge does with a token rather than about how it fetched the key.
 */
object TestIdentity {
    val jwkSource = TestTokens.jwkSource

    val catalog =
        PermissionCatalog { role ->
            when (role) {
                "OWNER" -> setOf("restaurant:write", "reservation:read", "reservation:create", "floorplan:manage")
                "HOST" -> setOf("reservation:read", "reservation:create")
                "CUSTOMER" -> setOf("restaurant:read", "schedule:read", "menu:read")
                else -> emptySet()
            }
        }

    fun token(
        userId: UUID = UUID.randomUUID(),
        displayName: String = "Marko Petrović",
        scopes: List<Pair<UUID?, List<String>>> = emptyList(),
        expiresAt: Instant = Instant.now().plusSeconds(600),
        issuedAt: Instant = Instant.now(),
    ): String = TestTokens.sign(userId, displayName, scopes, expiresAt = expiresAt, issuedAt = issuedAt)
}

@TestConfiguration
class TestIdentityConfiguration {
    @Bean
    fun jwkSource(): JwkSource = TestIdentity.jwkSource

    @Bean
    fun permissionCatalog(): PermissionCatalog = TestIdentity.catalog
}
