package com.reservario.identity.infrastructure

import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.reservario.identity.domain.RoleAssignment
import com.reservario.identity.domain.UserAccount
import com.reservario.platform.security.JwtVerifier
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.UUID

/**
 * Mints access tokens.
 *
 * The token carries roles per scope, not resolved permissions: it stays small no matter how
 * many restaurants a person works at, and a role change takes effect on the next request
 * rather than when the token expires (ADR-0003).
 */
class TokenIssuer(
    private val signingKeys: SigningKeys,
    private val accessTokenTtl: Duration,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun ttlSeconds(): Int = accessTokenTtl.seconds.toInt()

    fun issue(
        user: UserAccount,
        sessionId: UUID,
        assignments: List<RoleAssignment>,
        permVersion: Int,
    ): String {
        val key = signingKeys.active()
        val now = Instant.now(clock)

        val claims =
            JWTClaimsSet
                .Builder()
                .subject(user.id.toString())
                .claim("sid", sessionId.toString())
                .claim("name", user.displayName)
                .claim("perm_ver", permVersion)
                .claim("email_verified", user.emailVerified)
                .claim("scopes", scopeClaims(assignments, now))
                .issuer(ISSUER)
                .issueTime(Date.from(now))
                .claim(JwtVerifier.ISSUED_AT_MS, now.toEpochMilli())
                .notBeforeTime(Date.from(now))
                .expirationTime(Date.from(now.plus(accessTokenTtl)))
                .jwtID(UUID.randomUUID().toString())
                .build()

        val header =
            JWSHeader
                .Builder(JWSAlgorithm.RS256)
                .keyID(key.kid)
                .type(JOSEObjectType.JWT)
                .build()

        return SignedJWT(header, claims).apply { sign(RSASSASigner(key.privateKey)) }.serialize()
    }

    /** Expired grants are simply left out, so a lapsed role stops working without a cleanup job. */
    private fun scopeClaims(
        assignments: List<RoleAssignment>,
        now: Instant,
    ): List<Map<String, Any>> =
        assignments
            .filter { it.isActive(now) }
            .groupBy { it.scopeId }
            .map { (scopeId, grants) ->
                buildMap {
                    scopeId?.let { put("restaurant", it.toString()) }
                    put("roles", grants.map { it.roleKey }.sorted())
                }
            }

    private companion object {
        const val ISSUER = "reservario-identity"
    }
}
