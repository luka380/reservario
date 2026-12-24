package com.reservario.platform.testing

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.reservario.platform.security.JwkSource
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Date
import java.util.UUID

/**
 * Stands in for identity-service.
 *
 * Every service verifies tokens against published keys, so a test only needs to publish a key
 * and sign tokens with it. They are real tokens, and go through the real verification.
 */
object TestTokens {
    private const val KID = "test-key"
    private const val KEY_BITS = 2048
    private const val VALID_SECONDS = 600L
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(KEY_BITS) }.generateKeyPair()

    val jwkSource = JwkSource { kid -> if (kid == KID) pair.public as RSAPublicKey else null }

    /** [scopes] pairs a restaurant, or null for the whole platform, with the roles held there. */
    fun sign(
        userId: UUID = UUID.randomUUID(),
        displayName: String = "Marko Petrović",
        scopes: List<Pair<UUID?, List<String>>> = emptyList(),
        emailVerified: Boolean = true,
        expiresAt: Instant = Instant.now().plusSeconds(VALID_SECONDS),
        issuedAt: Instant = Instant.now(),
    ): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .subject(userId.toString())
                .claim("sid", UUID.randomUUID().toString())
                .claim("name", displayName)
                .claim("perm_ver", 1)
                .claim("iat_ms", issuedAt.toEpochMilli())
                .claim("email_verified", emailVerified)
                .claim(
                    "scopes",
                    scopes.map { (restaurant, roles) ->
                        buildMap {
                            restaurant?.let { put("restaurant", it.toString()) }
                            put("roles", roles)
                        }
                    },
                ).issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(expiresAt))
                .build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KID).build(), claims)
            .apply { sign(RSASSASigner(pair.private as RSAPrivateKey)) }
            .serialize()
    }
}
