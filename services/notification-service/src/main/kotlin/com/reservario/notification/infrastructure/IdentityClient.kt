package com.reservario.notification.infrastructure

import com.google.protobuf.Empty
import com.reservario.contracts.identity.v1.CatalogRequest
import com.reservario.contracts.identity.v1.IdentityServiceGrpcKt
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.PermissionCatalog
import io.grpc.ManagedChannel
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.math.BigInteger
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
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
    private val keyTtl: Duration = Duration.ofHours(1),
) : JwkSource,
    PermissionCatalog {
    private val log = LoggerFactory.getLogger(javaClass)
    private val stub = IdentityServiceGrpcKt.IdentityServiceCoroutineStub(channel)

    private val keys = AtomicReference<Pair<Instant, Map<String, RSAPublicKey>>>(Instant.EPOCH to emptyMap())
    private val catalog = AtomicReference(CatalogSnapshot(-1, emptyMap()))

    private data class CatalogSnapshot(
        val version: Int,
        val byRole: Map<String, Set<String>>,
    )

    override fun publicKey(kid: String): RSAPublicKey? {
        current()[kid]?.let { return it }
        // An unknown kid usually means identity-service has rotated since the last fetch,
        // so it is worth one refresh before rejecting the token.
        refreshKeys()
        return current()[kid]
    }

    override fun permissionsOf(role: String): Set<String> {
        val snapshot = catalog.get()
        return try {
            val response =
                runBlocking { stub.getPermissionCatalog(CatalogRequest.newBuilder().setKnownPermVersion(snapshot.version).build()) }
            if (response.unchanged) {
                snapshot.byRole[role].orEmpty()
            } else {
                val refreshed =
                    CatalogSnapshot(
                        response.permVersion,
                        response.rolesList.associate { it.key to it.permissionsList.toSet() },
                    )
                catalog.set(refreshed)
                refreshed.byRole[role].orEmpty()
            }
        } catch (e: Exception) {
            // Falling back to the last known catalogue keeps the restaurant running when
            // identity-service is briefly unreachable; an empty map would lock everyone out.
            log.warn("permission catalogue refresh failed, using cached version {}", snapshot.version, e)
            snapshot.byRole[role].orEmpty()
        }
    }

    private fun current(): Map<String, RSAPublicKey> {
        val (fetchedAt, cached) = keys.get()
        if (cached.isNotEmpty() && Instant.now().isBefore(fetchedAt.plus(keyTtl))) return cached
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
            keys.set(Instant.now() to parsed)
            log.debug("refreshed {} signing key(s) from identity-service", parsed.size)
        }.onFailure { log.warn("could not refresh signing keys from identity-service", it) }
    }

    private fun decode(base64Url: String): BigInteger = BigInteger(1, Base64.getUrlDecoder().decode(base64Url))
}
