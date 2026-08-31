package com.reservario.gateway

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
 * Signs the tokens the gateway will verify.
 *
 * The gateway's own copy of the keys and the catalogue is replaced here, so the test is
 * about what the edge does with a token rather than about how it fetched the key.
 */
object TestIdentity {
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    const val KID = "gateway-test-key"

    val jwkSource = JwkSource { kid -> if (kid == KID) pair.public as RSAPublicKey else null }

    val catalog =
        PermissionCatalog { role ->
            when (role) {
                "OWNER" -> setOf("restaurant:write", "reservation:read", "reservation:create", "floorplan:manage")
                "HOST" -> setOf("reservation:read", "reservation:create")
                "CUSTOMER" -> setOf("reservation:create")
                else -> emptySet()
            }
        }

    fun token(
        userId: UUID = UUID.randomUUID(),
        displayName: String = "Marko Petrović",
        scopes: List<Pair<UUID?, List<String>>> = emptyList(),
        expiresAt: Instant = Instant.now().plusSeconds(600),
    ): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .subject(userId.toString())
                .claim("sid", UUID.randomUUID().toString())
                .claim("name", displayName)
                .claim("perm_ver", 1)
                .claim(
                    "scopes",
                    scopes.map { (restaurant, roles) ->
                        buildMap {
                            restaurant?.let { put("restaurant", it.toString()) }
                            put("roles", roles)
                        }
                    },
                ).expirationTime(Date.from(expiresAt))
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
