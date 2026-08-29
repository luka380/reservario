package com.reservario.platform.grpc

import com.reservario.contracts.internal.v1.EchoRequest
import com.reservario.contracts.internal.v1.EchoResponse
import com.reservario.contracts.internal.v1.EchoServiceGrpcKt
import com.reservario.platform.core.error.DomainError
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.Server
import io.grpc.ServerInterceptors
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Exercises the interceptors through a real (in-process) gRPC call rather than in isolation. */
class InterceptorIntegrationTest {
    private lateinit var server: Server
    private lateinit var channel: ManagedChannel

    private class Echo(
        private val failWith: DomainError? = null,
    ) : EchoServiceGrpcKt.EchoServiceCoroutineImplBase() {
        override suspend fun echo(request: EchoRequest): EchoResponse =
            mapDomainErrors {
                failWith?.let { throw it }
                EchoResponse
                    .newBuilder()
                    .setMessage(request.message)
                    .setObservedCorrelationId(CallContext.correlationId().toString())
                    .setObservedActor(CallContext.actorName().orEmpty())
                    .build()
            }
    }

    private fun start(service: EchoServiceGrpcKt.EchoServiceCoroutineImplBase) {
        val name = InProcessServerBuilder.generateName()
        server =
            InProcessServerBuilder
                .forName(name)
                .addService(ServerInterceptors.intercept(service, CorrelationInterceptor()))
                .build()
                .start()
        channel = InProcessChannelBuilder.forName(name).build()
    }

    private fun stub() = EchoServiceGrpcKt.EchoServiceCoroutineStub(channel)

    @AfterTest
    fun stop() {
        if (::channel.isInitialized) channel.shutdownNow()
        if (::server.isInitialized) server.shutdownNow()
    }

    @Test
    fun `generates a correlation id when the caller omits one`() {
        start(Echo())

        val response = runBlocking { stub().echo(EchoRequest.newBuilder().setMessage("hi").build()) }

        assertNotEquals("", response.observedCorrelationId)
        assertNotEquals(UUID(0, 0).toString(), response.observedCorrelationId)
    }

    @Test
    fun `preserves a correlation id supplied by the caller`() {
        start(Echo())
        val supplied = UUID.randomUUID()
        val headers = Metadata().apply { put(CallContext.CORRELATION_HEADER, supplied.toString()) }

        val response =
            runBlocking { stub().echo(EchoRequest.newBuilder().setMessage("hi").build(), headers) }

        assertEquals(supplied.toString(), response.observedCorrelationId)
    }

    @Test
    fun `a malformed correlation id is replaced rather than rejected`() {
        start(Echo())
        val headers = Metadata().apply { put(CallContext.CORRELATION_HEADER, "not-a-uuid") }

        val response =
            runBlocking { stub().echo(EchoRequest.newBuilder().setMessage("hi").build(), headers) }

        assertNotEquals("not-a-uuid", response.observedCorrelationId)
        assertTrue(runCatching { UUID.fromString(response.observedCorrelationId) }.isSuccess)
    }

    @Test
    fun `propagates the actor display name for timeline snapshots`() {
        start(Echo())
        val headers = Metadata().apply { put(CallContext.ACTOR_HEADER, CallContext.encodeActor("Marko Petrović")) }

        val response =
            runBlocking { stub().echo(EchoRequest.newBuilder().setMessage("hi").build(), headers) }

        assertEquals("Marko Petrović", response.observedActor)
    }

    @Test
    fun `a guest name in Serbian survives the metadata round trip`() {
        start(Echo())
        val name = "Đorđe Šuščević-Žižić"
        val headers = Metadata().apply { put(CallContext.ACTOR_HEADER, CallContext.encodeActor(name)) }

        val response =
            runBlocking { stub().echo(EchoRequest.newBuilder().setMessage("hi").build(), headers) }

        assertEquals(name, response.observedActor)
    }

    @Test
    fun `a domain error thrown by a coroutine handler reaches the caller with its code`() {
        start(Echo(failWith = DomainError.SlotTaken(listOf("2026-09-12T17:30:00Z"))))

        val failure =
            assertFailsWith<StatusException> {
                runBlocking { stub().echo(EchoRequest.newBuilder().setMessage("hi").build()) }
            }

        assertEquals(Status.Code.FAILED_PRECONDITION, failure.status.code)
        assertEquals("SLOT_TAKEN", failure.trailers?.get(GrpcErrorMapping.CODE_KEY))
    }

    @Test
    fun `a permission failure is not reported as an internal error`() {
        start(Echo(failWith = DomainError.PermissionDenied("order:void")))

        val failure =
            assertFailsWith<StatusException> {
                runBlocking { stub().echo(EchoRequest.newBuilder().setMessage("hi").build()) }
            }

        assertEquals(Status.Code.PERMISSION_DENIED, failure.status.code)
    }
}
