package com.reservario.platform.grpc

import com.reservario.platform.core.error.DomainError
import io.grpc.Status
import io.grpc.StatusRuntimeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class GrpcErrorMappingTest {
    @Test
    fun `maps slot taken to failed precondition`() {
        assertEquals(Status.Code.FAILED_PRECONDITION, GrpcErrorMapping.statusOf(DomainError.SlotTaken()).code)
    }

    @Test
    fun `maps permission denied to permission denied`() {
        assertEquals(
            Status.Code.PERMISSION_DENIED,
            GrpcErrorMapping.statusOf(DomainError.PermissionDenied("order:void")).code,
        )
    }

    @Test
    fun `maps a staff edit of another day to permission denied`() {
        assertEquals(Status.Code.PERMISSION_DENIED, GrpcErrorMapping.statusOf(DomainError.NotToday("2026-09-13")).code)
    }

    @Test
    fun `maps beyond horizon to out of range`() {
        assertEquals(Status.Code.OUT_OF_RANGE, GrpcErrorMapping.statusOf(DomainError.BeyondBookingHorizon(60)).code)
    }

    @Test
    fun `maps stale version to aborted so a client knows to retry`() {
        assertEquals(Status.Code.ABORTED, GrpcErrorMapping.statusOf(DomainError.StaleVersion(3, 4)).code)
    }

    @Test
    fun `carries the domain code into trailers`() {
        val trailers = GrpcErrorMapping.trailersOf(DomainError.PartyTooLarge(12))

        assertEquals("PARTY_TOO_LARGE", trailers.get(GrpcErrorMapping.CODE_KEY))
    }

    @Test
    fun `carries error metadata into trailers`() {
        val error = DomainError.SlotTaken(listOf("2026-09-12T17:30:00Z", "2026-09-12T18:00:00Z"))

        val exception = GrpcErrorMapping.asStatusException(error)

        assertEquals("SLOT_TAKEN", GrpcErrorMapping.codeOf(exception))
        assertNotNull(GrpcErrorMapping.metadataOf(exception, "alternatives"))
        assertEquals(2, GrpcErrorMapping.metadataOf(exception, "alternatives")!!.split(",").size)
    }

    @Test
    fun `the description reaches the caller`() {
        assertEquals(
            "That table was just taken",
            GrpcErrorMapping.statusOf(DomainError.SlotTaken()).description,
        )
    }
}

/**
 * An unexpected failure must still arrive as something a caller and an operator can use.
 *
 * These cases exist because a constraint violation once reached the client as `UNKNOWN`
 * with no description, and no service logged anything at all about it.
 */
class HandlerFailureTest {
    @Test
    fun `an unexpected exception becomes INTERNAL rather than UNKNOWN`() =
        kotlinx.coroutines.runBlocking {
            val failure =
                assertFailsWith<StatusRuntimeException> {
                    mapDomainErrors<Unit> { throw IllegalStateException("constraint violated") }
                }

            assertEquals(Status.Code.INTERNAL, failure.status.code)
            assertEquals("INTERNAL", GrpcErrorMapping.codeOf(failure))
        }

    @Test
    fun `a domain error keeps its own status`() =
        kotlinx.coroutines.runBlocking {
            val failure =
                assertFailsWith<StatusRuntimeException> {
                    mapDomainErrors<Unit> { throw DomainError.PartyTooLarge(8) }
                }

            assertEquals(Status.Code.INVALID_ARGUMENT, failure.status.code)
            assertEquals("PARTY_TOO_LARGE", GrpcErrorMapping.codeOf(failure))
        }

    @Test
    fun `a status thrown by a handler is not wrapped a second time`() =
        kotlinx.coroutines.runBlocking {
            val original = GrpcErrorMapping.asStatusException(DomainError.SlotTaken(listOf("19:30")))

            val failure = assertFailsWith<StatusRuntimeException> { mapDomainErrors<Unit> { throw original } }

            assertEquals("SLOT_TAKEN", GrpcErrorMapping.codeOf(failure))
        }

    @Test
    fun `cancellation is not treated as a fault`() =
        kotlinx.coroutines.runBlocking {
            // Swallowing this would break coroutine cancellation everywhere it is used.
            assertFailsWith<kotlinx.coroutines.CancellationException> {
                mapDomainErrors<Unit> { throw kotlinx.coroutines.CancellationException("caller hung up") }
            }
            Unit
        }
}
