package com.reservario.gateway.web

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.GrpcErrorMapping
import io.grpc.Status
import io.grpc.StatusRuntimeException
import org.springframework.http.HttpStatus
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The edge has to keep the meaning a service gave a failure.
 *
 * A 500 for a taken table would send the guest to a dead end instead of the next free time,
 * so these assertions are about what the booking page can do, not about status codes for
 * their own sake.
 */
class ProblemDetailsTest {
    private val advice = ProblemDetails(Translations())
    private val request = MockServerHttpRequest.get("/").build()

    private fun translate(error: DomainError) = advice.onGrpcFailure(GrpcErrorMapping.asStatusException(error), request)

    @Test
    fun `a taken table is a conflict and carries the alternatives with it`() {
        val response = translate(DomainError.SlotTaken(listOf("19:30", "20:00")))

        assertEquals(HttpStatus.CONFLICT, HttpStatus.valueOf(response.statusCode.value()))
        assertEquals("SLOT_TAKEN", response.body?.title)
        assertEquals("19:30,20:00", response.body?.properties?.get("alternatives"))
    }

    @Test
    fun `a stale token is 401 so the client knows to refresh rather than give up`() {
        val response = translate(DomainError.Unauthenticated("token expired"))

        assertEquals(HttpStatus.UNAUTHORIZED, HttpStatus.valueOf(response.statusCode.value()))
        assertEquals("UNAUTHENTICATED", response.body?.title)
    }

    @Test
    fun `a missing permission is 403 and names the permission`() {
        val response = translate(DomainError.PermissionDenied("reservation:seat"))

        assertEquals(HttpStatus.FORBIDDEN, HttpStatus.valueOf(response.statusCode.value()))
        assertEquals("reservation:seat", response.body?.properties?.get("permission"))
    }

    @Test
    fun `a party that fits nowhere reports the largest table in the room`() {
        val response = translate(DomainError.PartyTooLarge(12))

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, HttpStatus.valueOf(response.statusCode.value()))
        assertEquals("12", response.body?.properties?.get("max"))
    }

    @Test
    fun `a date past the horizon says how far ahead bookings open`() {
        val response = translate(DomainError.BeyondBookingHorizon(60))

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, HttpStatus.valueOf(response.statusCode.value()))
        assertEquals("60", response.body?.properties?.get("horizonDays"))
    }

    @Test
    fun `an unexplained upstream failure becomes a 500 and leaks nothing`() {
        val response = advice.onGrpcFailure(StatusRuntimeException(Status.UNKNOWN.withDescription("npe at line 40")), request)

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, HttpStatus.valueOf(response.statusCode.value()))
        assertEquals("INTERNAL", response.body?.title)
        assertNull(response.body?.properties?.get("alternatives"))
    }

    @Test
    fun `an unanticipated exception still comes back as a problem detail`() {
        val response = advice.onUnexpectedFailure(IllegalStateException("connection pool exhausted"), request)

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, HttpStatus.valueOf(response.statusCode.value()))
        assertEquals("INTERNAL", response.body?.title)
        assertEquals("Došlo je do greške. Pokušajte ponovo.", response.body?.detail, "internals must not reach the browser")
    }

    @Test
    fun `a failure the gateway raises itself keeps its own status and detail`() {
        val response =
            advice.onGatewayFailure(
                GatewayException(HttpStatus.BAD_REQUEST, "INVALID", "Datum mora biti u obliku GGGG-MM-DD", mapOf("field" to "date")),
                request,
            )

        assertEquals(HttpStatus.BAD_REQUEST, HttpStatus.valueOf(response.statusCode.value()))
        assertEquals("Datum mora biti u obliku GGGG-MM-DD", response.body?.detail)
        assertEquals("date", response.body?.properties?.get("field"))
    }
}
