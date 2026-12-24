package com.reservario.platform.security

import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import com.nimbusds.jwt.SignedJWT
import com.reservario.platform.core.error.DomainError
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class JwtVerifierTest {
    private val now = Instant.parse("2026-09-12T18:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val otherKeys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private val userId = UUID.randomUUID()
    private val sessionId = UUID.randomUUID()
    private val restaurantId = UUID.randomUUID()

    private val jwks = JwkSource { kid -> if (kid == "k1") keys.public as RSAPublicKey else null }
    private val verifier = JwtVerifier(jwks, clock)

    private fun signedToken(
        kid: String = "k1",
        expiresAt: Instant = now.plus(Duration.ofMinutes(10)),
        notBefore: Instant? = null,
        privateKey: RSAPrivateKey = keys.private as RSAPrivateKey,
        claims: JWTClaimsSet.Builder.() -> Unit = {},
    ): String {
        val header =
            JWSHeader
                .Builder(JWSAlgorithm.RS256)
                .keyID(kid)
                .type(JOSEObjectType.JWT)
                .build()
        val claimSet =
            JWTClaimsSet
                .Builder()
                .subject(userId.toString())
                .claim("sid", sessionId.toString())
                .claim("name", "Marko Petrović")
                .claim("perm_ver", 3)
                .claim("scopes", listOf(mapOf("restaurant" to restaurantId.toString(), "roles" to listOf("MANAGER"))))
                .expirationTime(Date.from(expiresAt))
                .apply { notBefore?.let { notBeforeTime(Date.from(it)) } }
                .apply(claims)
                .build()
        return SignedJWT(header, claimSet).apply { sign(RSASSASigner(privateKey)) }.serialize()
    }

    @Test
    fun `accepts a token signed by the published key`() {
        val token = verifier.verify(signedToken())

        assertEquals(userId, token.subject)
        assertEquals(sessionId, token.sessionId)
        assertEquals("Marko Petrović", token.displayName)
        assertEquals(3, token.permVersion)
        assertEquals(setOf("MANAGER"), token.rolesAt(restaurantId))
    }

    @Test
    fun `knows to the millisecond when a token was issued, and to the second when it does not say`() {
        val issued = now.plusMillis(345)

        val token = verifier.verify(signedToken { issueTime(Date.from(issued)).claim(JwtVerifier.ISSUED_AT_MS, issued.toEpochMilli()) })
        val older = verifier.verify(signedToken { issueTime(Date.from(issued)) })

        assertEquals(issued.truncatedTo(ChronoUnit.MILLIS), token.issuedAt)
        assertEquals(issued.truncatedTo(ChronoUnit.SECONDS), older.issuedAt)
    }

    @Test
    fun `rejects a token signed by a different key`() {
        assertFailsWith<DomainError.Unauthenticated> {
            verifier.verify(signedToken(privateKey = otherKeys.private as RSAPrivateKey))
        }
    }

    @Test
    fun `rejects a token whose kid is unknown`() {
        assertFailsWith<DomainError.Unauthenticated> { verifier.verify(signedToken(kid = "rotated-out")) }
    }

    @Test
    fun `rejects an expired token`() {
        assertFailsWith<DomainError.Unauthenticated> {
            verifier.verify(signedToken(expiresAt = now.minus(Duration.ofMinutes(1))))
        }
    }

    @Test
    fun `allows a little clock skew between containers`() {
        // Expired 10 seconds ago, inside the 30-second leeway.
        verifier.verify(signedToken(expiresAt = now.minusSeconds(10)))
    }

    @Test
    fun `rejects a token that is not valid yet`() {
        assertFailsWith<DomainError.Unauthenticated> {
            verifier.verify(signedToken(notBefore = now.plus(Duration.ofMinutes(5))))
        }
    }

    @Test
    fun `rejects an unsigned token`() {
        val plain =
            PlainJWT(
                JWTClaimsSet
                    .Builder()
                    .subject(userId.toString())
                    .expirationTime(Date.from(now.plusSeconds(600)))
                    .build(),
            ).serialize()

        assertFailsWith<DomainError.Unauthenticated> { verifier.verify(plain) }
    }

    @Test
    fun `rejects an algorithm-confusion token signed with a symmetric key`() {
        val header = JWSHeader.Builder(JWSAlgorithm.HS256).keyID("k1").build()
        val claims =
            JWTClaimsSet
                .Builder()
                .subject(userId.toString())
                .expirationTime(Date.from(now.plusSeconds(600)))
                .build()
        val forged =
            SignedJWT(header, claims)
                .apply { sign(MACSigner(ByteArray(32) { 7 })) }
                .serialize()

        assertFailsWith<DomainError.Unauthenticated> { verifier.verify(forged) }
    }

    @Test
    fun `rejects a token with no expiry at all`() {
        val header = JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1").build()
        val claims =
            JWTClaimsSet
                .Builder()
                .subject(userId.toString())
                .claim("sid", sessionId.toString())
                .build()
        val forever =
            SignedJWT(header, claims)
                .apply { sign(RSASSASigner(keys.private as RSAPrivateKey)) }
                .serialize()

        assertFailsWith<DomainError.Unauthenticated> { verifier.verify(forever) }
    }

    @Test
    fun `rejects a malformed token`() {
        assertFailsWith<DomainError.Unauthenticated> { verifier.verify("not.a.token") }
    }
}
