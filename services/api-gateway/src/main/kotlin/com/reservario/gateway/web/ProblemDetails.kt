package com.reservario.gateway.web

import com.reservario.platform.grpc.GrpcErrorMapping
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.StatusRuntimeException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.net.URI

/**
 * Turns a failed gRPC call back into something a browser can act on.
 *
 * Every service reports a domain code in the call's trailers, so the gateway can restore the
 * original meaning — a taken table, a party too large — rather than flattening everything
 * into "500 something went wrong". The alternatives a booking failure carries survive the
 * trip and end up in the response body, which is what lets the booking page offer other
 * times instead of a dead end.
 */
@RestControllerAdvice
class ProblemDetails {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(StatusRuntimeException::class)
    fun onGrpcFailure(failure: StatusRuntimeException): ResponseEntity<ProblemDetail> = translate(failure)

    @ExceptionHandler(StatusException::class)
    fun onGrpcFailure(failure: StatusException): ResponseEntity<ProblemDetail> =
        translate(StatusRuntimeException(failure.status, failure.trailers))

    @ExceptionHandler(GatewayException::class)
    fun onGatewayFailure(failure: GatewayException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatus(failure.status)
        problem.type = URI.create("/errors/${failure.code.lowercase().replace('_', '-')}")
        problem.title = failure.code
        problem.detail = failure.message
        failure.metadata.forEach { (key, value) -> problem.setProperty(key, value) }
        return ResponseEntity.status(failure.status).body(problem)
    }

    /**
     * Anything the gateway did not anticipate.
     *
     * Without this a stray exception reaches the browser as Spring's own error shape, so a
     * client that parses problem details gets something else on exactly the responses it can
     * least afford to misread. The correlation id is already on the response, and it is what
     * connects this deliberately vague message to the stack trace in the log.
     */
    @ExceptionHandler(Exception::class)
    fun onUnexpectedFailure(failure: Exception): ResponseEntity<ProblemDetail> {
        log.error("unhandled failure at the gateway", failure)
        val problem = ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR)
        problem.type = URI.create("/errors/internal")
        problem.title = "INTERNAL"
        problem.detail = "Došlo je do greške. Pokušajte ponovo."
        return ResponseEntity.internalServerError().body(problem)
    }

    private fun translate(failure: StatusRuntimeException): ResponseEntity<ProblemDetail> {
        val code = GrpcErrorMapping.codeOf(failure) ?: "INTERNAL"
        val status = httpStatusFor(failure.status.code, code)
        val problem = ProblemDetail.forStatus(status)
        problem.type = URI.create("/errors/${code.lowercase().replace('_', '-')}")
        problem.title = code
        problem.detail = failure.status.description ?: "Zahtev nije uspeo"

        // Whatever the service attached — the alternatives for a taken table, the largest
        // party a room can seat — travels through to the client that has to explain it.
        DETAIL_KEYS.forEach { key ->
            GrpcErrorMapping.metadataOf(failure, key)?.takeIf(String::isNotBlank)?.let { problem.setProperty(key, it) }
        }
        if (status.is5xxServerError) {
            log.error("upstream failure: {}", failure.status, failure)
        }
        return ResponseEntity.status(status).body(problem)
    }

    private fun httpStatusFor(
        grpcCode: Status.Code,
        domainCode: String,
    ): HttpStatus =
        when {
            // A taken table is a conflict, not a bad request: nothing about the request was wrong.
            domainCode == "SLOT_TAKEN" -> HttpStatus.CONFLICT
            domainCode == "STALE_VERSION" -> HttpStatus.CONFLICT
            domainCode == "IDEMPOTENCY_KEY_REUSE" -> HttpStatus.UNPROCESSABLE_ENTITY
            // 401, not 403: the client's move is to refresh its token and try again, which is
            // exactly the distinction PERMISSION_DENIED does not carry.
            domainCode == "UNAUTHENTICATED" -> HttpStatus.UNAUTHORIZED
            domainCode == "PARTY_TOO_LARGE" -> HttpStatus.UNPROCESSABLE_ENTITY
            grpcCode == Status.Code.NOT_FOUND -> HttpStatus.NOT_FOUND
            grpcCode == Status.Code.PERMISSION_DENIED -> HttpStatus.FORBIDDEN
            grpcCode == Status.Code.UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED
            grpcCode == Status.Code.INVALID_ARGUMENT -> HttpStatus.BAD_REQUEST
            grpcCode == Status.Code.OUT_OF_RANGE -> HttpStatus.UNPROCESSABLE_ENTITY
            grpcCode == Status.Code.FAILED_PRECONDITION -> HttpStatus.CONFLICT
            grpcCode == Status.Code.ALREADY_EXISTS -> HttpStatus.CONFLICT
            grpcCode == Status.Code.ABORTED -> HttpStatus.CONFLICT
            grpcCode == Status.Code.RESOURCE_EXHAUSTED -> HttpStatus.TOO_MANY_REQUESTS
            grpcCode == Status.Code.UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE
            else -> HttpStatus.INTERNAL_SERVER_ERROR
        }

    private companion object {
        val DETAIL_KEYS = listOf("alternatives", "max", "horizonDays", "permission", "retryAfter", "field", "date")
    }
}

/** A failure the gateway itself raises, before any service is called. */
class GatewayException(
    val status: HttpStatus,
    val code: String,
    override val message: String,
    val metadata: Map<String, String> = emptyMap(),
) : RuntimeException(message)
