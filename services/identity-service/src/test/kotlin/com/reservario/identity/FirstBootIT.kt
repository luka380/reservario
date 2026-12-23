package com.reservario.identity

import com.google.protobuf.Empty
import com.reservario.contracts.identity.v1.IdentityServiceGrpcKt
import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.testing.Containers
import io.grpc.ManagedChannelBuilder
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import kotlin.test.assertEquals

/**
 * The service as it is the first time it ever starts, on a database of its own.
 *
 * The signing key used to be minted by the first sign-in. The gateway reads the published
 * keys when *it* starts, which is before that, so on a new installation it knew no key and
 * answered 401 to the first person who had just signed in — which is the demo seed.
 */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FirstBootIT {
    @Autowired private lateinit var grpcServer: GrpcServerRunner

    @Test
    fun `a key is published before anyone has signed in`() {
        val channel = ManagedChannelBuilder.forAddress("localhost", grpcServer.boundPort).usePlaintext().build()
        try {
            val jwks =
                runBlocking {
                    IdentityServiceGrpcKt.IdentityServiceCoroutineStub(channel).getJwks(Empty.getDefaultInstance())
                }

            assertEquals(1, jwks.keysCount)
        } finally {
            channel.shutdownNow()
        }
    }

    companion object {
        private const val SCHEMA = "first_boot_it"

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") {
                val url = Containers.postgres.jdbcUrl
                val separator = if ('?' in url) "&" else "?"
                "$url${separator}currentSchema=$SCHEMA,public"
            }
            registry.add("spring.datasource.username") { Containers.postgres.username }
            registry.add("spring.datasource.password") { Containers.postgres.password }
            registry.add("spring.flyway.default-schema") { SCHEMA }
            registry.add("spring.flyway.create-schemas") { true }
            registry.add("reservario.security.key-encryption-secret") { "for-these-tests-and-nothing-else-0123456789" }
            registry.add("reservario.grpc.port") { 0 }
        }
    }
}
