package com.reservario.restaurant

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.PermissionCatalog
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Date
import java.util.UUID

/**
 * Stands in for identity-service.
 *
 * restaurant-service verifies tokens against published keys, so a test only needs to publish
 * a key and mint tokens with it — running a second service to prove that a manager cannot
 * edit another restaurant's schedule would test the wrong thing.
 */
object TestIdentity {
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    const val KID = "test-key"

    val jwkSource = JwkSource { kid -> if (kid == KID) pair.public as RSAPublicKey else null }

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
    ): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .subject(userId.toString())
                .claim("sid", UUID.randomUUID().toString())
                .claim("name", displayName)
                .claim("perm_ver", 1)
                .claim("email_verified", emailVerified)
                .claim(
                    "scopes",
                    scopes.map { (restaurant, roles) ->
                        buildMap {
                            restaurant?.let { put("restaurant", it.toString()) }
                            put("roles", roles)
                        }
                    },
                ).expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KID).build(), claims)
            .apply { sign(RSASSASigner(pair.private as RSAPrivateKey)) }
            .serialize()
    }
}

@TestConfiguration
class TestIdentityConfiguration {
    @Bean
    fun jwkSource(): JwkSource = TestIdentity.jwkSource

    @Bean
    fun permissionCatalog(): PermissionCatalog = TestIdentity.catalog
}
