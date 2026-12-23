package com.reservario.platform.identity

import com.google.protobuf.Empty
import com.reservario.contracts.identity.v1.CatalogRequest
import com.reservario.contracts.identity.v1.IdentityServiceGrpcKt
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.PermissionCatalog
import io.grpc.ManagedChannel
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.math.BigInteger
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

/**
 * Reads keys and the permission catalogue from identity-service.
 *
 * Every service verifies access tokens itself rather than trusting the gateway, so every
 * service needs the public keys. They are cached because a JWKS fetch per request would put
 * identity-service on the hot path of the whole system.
 */
class IdentityClient(
    channel: ManagedChannel,
    private val clock: Clock = Clock.systemUTC(),
) : JwkSource,
    PermissionCatalog {
    private val log = LoggerFactory.getLogger(javaClass)
    private val stub = IdentityServiceGrpcKt.IdentityServiceCoroutineStub(channel)

    private val keys = AtomicReference<Pair<Instant, Map<String, RSAPublicKey>>>(Instant.EPOCH to emptyMap())
    private val catalog = AtomicReference(CatalogSnapshot(-1, emptyMap(), Instant.EPOCH))

    private data class CatalogSnapshot(
        val version: Int,
        val byRole: Map<String, Set<String>>,
        val checkedAt: Instant,
    )

    override fun publicKey(kid: String): RSAPublicKey? {
        current()[kid]?.let { return it }
        // An unknown kid usually means identity-service has rotated since the last fetch, so it
        // is worth one refresh before rejecting the token. Not more than one every few seconds:
        // a made-up kid costs nothing to send, and would otherwise cost us a call each time.
        if (now().isAfter(keys.get().first.plus(UNKNOWN_KEY_PAUSE))) refreshKeys()
        return current()[kid]
    }

    /**
     * What [role] may do.
     *
     * Checked against identity-service at most every few seconds rather than for every role of
     * every request. The catalogue only changes when a new version of it is deployed.
     */
    override fun permissionsOf(role: String): Set<String> {
        val snapshot = catalog.get()
        if (now().isBefore(snapshot.checkedAt.plus(CATALOG_TTL))) return snapshot.byRole[role].orEmpty()
        val current =
            try {
                val response =
                    runBlocking { stub.getPermissionCatalog(CatalogRequest.newBuilder().setKnownPermVersion(snapshot.version).build()) }
                val byRole =
                    if (response.unchanged) {
                        snapshot.byRole
                    } else {
                        response.rolesList.associate { it.key to it.permissionsList.toSet() }
                    }
                CatalogSnapshot(response.permVersion, byRole, now()).also(catalog::set)
            } catch (e: StatusException) {
                // Falling back to the last known catalogue keeps the restaurant running when
                // identity-service is briefly unreachable; an empty map would lock everyone out.
                log.warn("permission catalogue refresh failed, using cached version {}", snapshot.version, e)
                snapshot
            }
        return current.byRole[role].orEmpty()
    }

    private fun current(): Map<String, RSAPublicKey> {
        val (fetchedAt, cached) = keys.get()
        if (cached.isNotEmpty() && now().isBefore(fetchedAt.plus(KEY_TTL))) return cached
        refreshKeys()
        return keys.get().second
    }

    private fun refreshKeys() {
        runCatching {
            val jwks = runBlocking { stub.getJwks(Empty.getDefaultInstance()) }
            val factory = KeyFactory.getInstance("RSA")
            val parsed =
                jwks.keysList.associate { key ->
                    key.kid to
                        factory.generatePublic(
                            RSAPublicKeySpec(decode(key.n), decode(key.e)),
                        ) as RSAPublicKey
                }
            keys.set(now() to parsed)
            log.debug("refreshed {} signing key(s) from identity-service", parsed.size)
        }.onFailure { log.warn("could not refresh signing keys from identity-service", it) }
    }

    private fun decode(base64Url: String): BigInteger = BigInteger(1, Base64.getUrlDecoder().decode(base64Url))

    private fun now(): Instant = Instant.now(clock)

    private companion object {
        val KEY_TTL: Duration = Duration.ofHours(1)
        val UNKNOWN_KEY_PAUSE: Duration = Duration.ofSeconds(5)
        val CATALOG_TTL: Duration = Duration.ofSeconds(10)
    }
}
