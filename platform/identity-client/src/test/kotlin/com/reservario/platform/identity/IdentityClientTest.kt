package com.reservario.platform.identity

import com.google.protobuf.Empty
import com.reservario.contracts.identity.v1.CatalogRequest
import com.reservario.contracts.identity.v1.IdentityServiceGrpcKt
import com.reservario.contracts.identity.v1.JwkKey
import com.reservario.contracts.identity.v1.Jwks
import com.reservario.contracts.identity.v1.PermissionCatalog
import com.reservario.contracts.identity.v1.RoleDefinition
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import org.junit.jupiter.api.AfterEach
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class IdentityClientTest {
    private val identity = FakeIdentity()
    private val name = InProcessServerBuilder.generateName()
    private val server =
        InProcessServerBuilder
            .forName(name)
            .directExecutor()
            .addService(identity)
            .build()
            .start()
    private val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
    private val clock = SettableClock()
    private val client = IdentityClient(channel, clock)

    @AfterEach
    fun stop() {
        channel.shutdownNow()
        server.shutdownNow()
    }

    @Test
    fun `one request's worth of permission checks asks identity-service once`() {
        repeat(5) { assertEquals(setOf("order:create"), client.permissionsOf("SERVER")) }

        assertEquals(1, identity.catalogCalls.get())
    }

    @Test
    fun `a new catalogue is noticed within seconds`() {
        client.permissionsOf("SERVER")
        identity.version = 2
        clock.now = clock.now.plusSeconds(11)

        assertEquals(setOf("order:create", "order:void"), client.permissionsOf("SERVER"))
    }

    @Test
    fun `an unreachable identity-service does not lock everybody out`() {
        client.permissionsOf("SERVER")
        identity.failing = true
        clock.now = clock.now.plusSeconds(11)

        assertEquals(setOf("order:create"), client.permissionsOf("SERVER"))
    }

    @Test
    fun `made-up key ids do not turn into a call each`() {
        assertNotNull(client.publicKey("known"))
        repeat(20) { assertNull(client.publicKey("made-up-$it")) }
        assertEquals(1, identity.jwksCalls.get())

        clock.now = clock.now.plusSeconds(6)
        identity.keyId = "rotated"
        assertNotNull(client.publicKey("rotated"), "a real rotation is picked up")
    }

    private class FakeIdentity : IdentityServiceGrpcKt.IdentityServiceCoroutineImplBase() {
        private val key =
            KeyPairGenerator
                .getInstance("RSA")
                .apply { initialize(2048) }
                .generateKeyPair()
                .public as RSAPublicKey
        val catalogCalls = AtomicInteger()
        val jwksCalls = AtomicInteger()
        var version = 1
        var failing = false
        var keyId = "known"

        override suspend fun getPermissionCatalog(request: CatalogRequest): PermissionCatalog {
            catalogCalls.incrementAndGet()
            if (failing) throw StatusException(Status.UNAVAILABLE)
            val server = RoleDefinition.newBuilder().setKey("SERVER").addPermissions("order:create")
            if (version > 1) server.addPermissions("order:void")
            return PermissionCatalog
                .newBuilder()
                .setPermVersion(version)
                .setUnchanged(request.knownPermVersion == version)
                .apply { if (!this.unchanged) addRoles(server) }
                .build()
        }

        override suspend fun getJwks(request: Empty): Jwks {
            jwksCalls.incrementAndGet()
            return Jwks
                .newBuilder()
                .addKeys(
                    JwkKey
                        .newBuilder()
                        .setKid(keyId)
                        .setN(encode(key.modulus))
                        .setE(encode(key.publicExponent)),
                ).build()
        }

        private fun encode(value: BigInteger) = Base64.getUrlEncoder().encodeToString(value.toByteArray())
    }

    private class SettableClock : Clock() {
        var now: Instant = Instant.parse("2026-09-12T12:00:00Z")

        override fun instant(): Instant = now

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this
    }
}
