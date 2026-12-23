package com.reservario.gateway.infrastructure

import com.google.protobuf.Empty
import com.reservario.contracts.identity.v1.CatalogRequest
import com.reservario.contracts.identity.v1.IdentityServiceGrpcKt
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.PermissionCatalog
import io.grpc.ManagedChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import java.math.BigInteger
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The gateway's copy of the signing keys and the permission catalogue.
 *
 * Refreshed on a timer and never while a request waits: one blocking call on an event-loop thread
 * would hold up every other request on it. A new key or a changed permission is seen at the next
 * refresh.
 */
class GatewayIdentityClient(
    channel: ManagedChannel,
) : JwkSource,
    PermissionCatalog {
    private val log = LoggerFactory.getLogger(javaClass)
    private val stub = IdentityServiceGrpcKt.IdentityServiceCoroutineStub(channel)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val keys = AtomicReference<Map<String, RSAPublicKey>>(emptyMap())
    private val catalog = AtomicReference(CatalogSnapshot(-1, emptyMap()))
    private val refreshing = AtomicBoolean(false)

    private data class CatalogSnapshot(
        val version: Int,
        val byRole: Map<String, Set<String>>,
    )

    /**
     * Primes both caches before the first request arrives.
     *
     * This one blocks on purpose: it runs on the startup thread, and starting up with an
     * empty catalogue would reject every authenticated request until the first timer tick.
     */
    fun prime() {
        runBlocking {
            runCatching { refreshOnce() }
                .onFailure { log.warn("could not reach identity-service at startup; retrying on the refresh timer", it) }
        }
    }

    @Scheduled(fixedDelayString = "\${reservario.identity.refresh-seconds:60}000")
    fun refresh() {
        if (!refreshing.compareAndSet(false, true)) return
        scope.launch {
            try {
                refreshOnce()
            } catch (e: Exception) {
                log.warn("identity refresh failed, keeping catalogue version {}", catalog.get().version, e)
            } finally {
                refreshing.set(false)
            }
        }
    }

    override fun publicKey(kid: String): RSAPublicKey? {
        val known = keys.get()[kid]
        // An unknown kid means identity-service rotated since the last tick. Kick off a
        // refresh and fail this one request rather than holding the event loop for a fetch.
        if (known == null) refresh()
        return known
    }

    override fun permissionsOf(role: String): Set<String> = catalog.get().byRole[role].orEmpty()

    /** What the caller may do, for the UI to decide which buttons exist. */
    fun permissionsForRoles(roles: Collection<String>): Set<String> = roles.flatMapTo(mutableSetOf()) { permissionsOf(it) }

    fun shutdown() = scope.cancel()

    private suspend fun refreshOnce() {
        val jwks = stub.getJwks(Empty.getDefaultInstance())
        val factory = KeyFactory.getInstance("RSA")
        keys.set(
            jwks.keysList.associate { key ->
                key.kid to factory.generatePublic(RSAPublicKeySpec(decode(key.n), decode(key.e))) as RSAPublicKey
            },
        )

        val snapshot = catalog.get()
        val response = stub.getPermissionCatalog(CatalogRequest.newBuilder().setKnownPermVersion(snapshot.version).build())
        if (!response.unchanged) {
            catalog.set(
                CatalogSnapshot(
                    response.permVersion,
                    response.rolesList.associate { it.key to it.permissionsList.toSet() },
                ),
            )
            log.info("permission catalogue now at version {}", response.permVersion)
        }
    }

    private fun decode(base64Url: String): BigInteger = BigInteger(1, Base64.getUrlDecoder().decode(base64Url))
}
