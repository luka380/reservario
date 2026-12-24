package com.reservario.platform.security

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.reservario.platform.core.error.DomainError
import java.security.interfaces.RSAPublicKey
import java.text.ParseException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Resolves a `kid` to a public key, which identity-service publishes. */
fun interface JwkSource {
    fun publicKey(kid: String): RSAPublicKey?
}

/**
 * Verifies access tokens. Every service runs one of these.
 *
 * The gateway is not a trust boundary: a service that accepted an identity header instead
 * of validating the token could be bypassed by anything able to reach its port.
 */
class JwtVerifier(
    private val jwks: JwkSource,
    private val clock: Clock = Clock.systemUTC(),
    private val leeway: Duration = LEEWAY,
) {
    fun verify(raw: String): AccessToken {
        val jwt = parse(raw)
        verifySignature(jwt)
        val claims = jwt.jwtClaimsSet
        checkTemporalValidity(claims)
        return readToken(claims)
    }

    private fun parse(raw: String): SignedJWT =
        try {
            SignedJWT.parse(raw)
        } catch (_: ParseException) {
            // A plain (alg: none) token does not parse as a SignedJWT, and lands here.
            throw DomainError.Unauthenticated("malformed token")
        }

    /**
     * The algorithm is checked before the signature, never after: an `alg: none` or HS256
     * token must be rejected on its header rather than handed to a verifier that could be
     * tricked into treating a public key as a shared secret.
     */
    private fun verifySignature(jwt: SignedJWT) {
        if (jwt.header.algorithm != JWSAlgorithm.RS256) {
            throw DomainError.Unauthenticated("unsupported token algorithm ${jwt.header.algorithm}")
        }
        val kid = jwt.header.keyID ?: throw DomainError.Unauthenticated("token has no key id")
        val key = jwks.publicKey(kid) ?: throw DomainError.Unauthenticated("unknown signing key $kid")
        if (!jwt.verify(RSASSAVerifier(key))) {
            throw DomainError.Unauthenticated("bad token signature")
        }
    }

    private fun checkTemporalValidity(claims: JWTClaimsSet) {
        val now = Instant.now(clock)
        val expiry = claims.expirationTime?.toInstant() ?: throw DomainError.Unauthenticated("token has no expiry")
        if (now.isAfter(expiry.plus(leeway))) {
            throw DomainError.Unauthenticated("token expired")
        }
        val notBefore = claims.notBeforeTime?.toInstant() ?: return
        if (now.isBefore(notBefore.minus(leeway))) {
            throw DomainError.Unauthenticated("token not valid yet")
        }
    }

    private fun readToken(claims: JWTClaimsSet): AccessToken =
        AccessToken(
            subject = claims.subject?.let(UUID::fromString) ?: throw DomainError.Unauthenticated("token has no subject"),
            sessionId =
                claims.getStringClaim("sid")?.let(UUID::fromString)
                    ?: throw DomainError.Unauthenticated("token has no session id"),
            displayName = claims.getStringClaim("name").orEmpty(),
            permVersion = (claims.getClaim("perm_ver") as? Number)?.toInt() ?: 0,
            scopes = readScopes(claims.getClaim("scopes")),
            emailVerified = claims.getClaim("email_verified") == true,
            issuedAt = issuedAt(claims),
            expiresAt = claims.expirationTime.toInstant(),
        )

    private fun issuedAt(claims: JWTClaimsSet): Instant =
        (claims.getClaim(ISSUED_AT_MS) as? Number)?.let { Instant.ofEpochMilli(it.toLong()) }
            ?: claims.issueTime?.toInstant()
            ?: Instant.EPOCH

    private fun readScopes(raw: Any?): List<RestaurantScope> {
        val entries = raw as? List<*> ?: return emptyList()
        return entries.mapNotNull { entry ->
            val map = entry as? Map<*, *> ?: return@mapNotNull null
            RestaurantScope(
                restaurantId = (map["restaurant"] as? String)?.let(UUID::fromString),
                roles = (map["roles"] as? List<*>).orEmpty().mapNotNull { it?.toString() }.toSet(),
            )
        }
    }

    companion object {
        /**
         * When the token was issued, to the millisecond. `iat` is in whole seconds, and a token
         * given in the same second as a new password must not outlive it.
         */
        const val ISSUED_AT_MS = "iat_ms"

        /**
         * Who a token says it is, *without checking it*.
         *
         * Only for putting a name to something done by a caller who has already been verified,
         * where the token itself is all that is left to hand.
         */
        fun subjectOf(raw: String): UUID? =
            runCatching {
                SignedJWT
                    .parse(raw)
                    .jwtClaimsSet.subject
                    ?.let(UUID::fromString)
            }.getOrNull()

        /** Containers drift. Half a minute of skew is tolerated; a stolen token is not. */
        val LEEWAY: Duration = Duration.ofSeconds(30)
    }
}
