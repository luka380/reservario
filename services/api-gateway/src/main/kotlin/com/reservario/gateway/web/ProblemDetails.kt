package com.reservario.gateway.web

import com.reservario.platform.grpc.GrpcErrorMapping
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.StatusRuntimeException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.server.ResponseStatusException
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
class ProblemDetails(
    private val translations: Translations,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(StatusRuntimeException::class)
    fun onGrpcFailure(
        failure: StatusRuntimeException,
        request: ServerHttpRequest,
    ): ResponseEntity<ProblemDetail> = describe(failure, request)

    @ExceptionHandler(StatusException::class)
    fun onGrpcFailure(
        failure: StatusException,
        request: ServerHttpRequest,
    ): ResponseEntity<ProblemDetail> = describe(StatusRuntimeException(failure.status, failure.trailers), request)

    @ExceptionHandler(GatewayException::class)
    fun onGatewayFailure(
        failure: GatewayException,
        request: ServerHttpRequest,
    ): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatus(failure.status)
        problem.type = URI.create("/errors/${failure.code.lowercase().replace('_', '-')}")
        problem.title = failure.code
        problem.detail = translations.forReader(failure.message, request)
        failure.metadata.forEach { (key, value) -> problem.setProperty(key, value) }
        return ResponseEntity.status(failure.status).body(problem)
    }

    /** What Spring itself refuses: an unknown address, a wrong method, a body it cannot read. */
    @ExceptionHandler(ResponseStatusException::class)
    fun onRefusedRequest(
        failure: ResponseStatusException,
        request: ServerHttpRequest,
    ): ResponseEntity<ProblemDetail> {
        val status = HttpStatus.resolve(failure.statusCode.value())
        if (status == null || status.is5xxServerError) return onUnexpectedFailure(failure, request)
        val problem = ProblemDetail.forStatus(status)
        problem.type = URI.create("/errors/${status.name.lowercase().replace('_', '-')}")
        problem.title = status.name
        problem.detail = translations.forReader("Zahtev nije ispravan", request)
        return ResponseEntity.status(status).headers(failure.headers).body(problem)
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
    fun onUnexpectedFailure(
        failure: Exception,
        request: ServerHttpRequest,
    ): ResponseEntity<ProblemDetail> {
        log.error("unhandled failure at the gateway", failure)
        val problem = ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR)
        problem.type = URI.create("/errors/internal")
        problem.title = "INTERNAL"
        problem.detail = translations.forReader(UNEXPECTED, request)
        return ResponseEntity.internalServerError().body(problem)
    }

    private fun describe(
        failure: StatusRuntimeException,
        request: ServerHttpRequest,
    ): ResponseEntity<ProblemDetail> {
        val code = GrpcErrorMapping.codeOf(failure) ?: "INTERNAL"
        val status = httpStatusFor(failure.status.code, code)
        val problem = ProblemDetail.forStatus(status)
        problem.type = URI.create("/errors/${code.lowercase().replace('_', '-')}")
        problem.title = code
        // What went wrong inside is for the log, not for whoever is asking.
        val said = failure.status.description.takeUnless { status.is5xxServerError } ?: UNEXPECTED
        problem.detail = translations.forReader(said, request)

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

    /**
     * The domain code decides when it has an opinion; otherwise the transport does.
     *
     * Two tables rather than one long `when`, because they answer different questions: what
     * this failure *means* to a client, and, when nothing said, how the call ended.
     */
    private fun httpStatusFor(
        grpcCode: Status.Code,
        domainCode: String,
    ): HttpStatus = BY_DOMAIN_CODE[domainCode] ?: BY_GRPC_CODE[grpcCode] ?: HttpStatus.INTERNAL_SERVER_ERROR

    private companion object {
        const val UNEXPECTED = "Došlo je do greške. Pokušajte ponovo."
        val DETAIL_KEYS = listOf("alternatives", "max", "horizonDays", "permission", "retryAfter", "field", "date")

        /** Where the domain's meaning outranks the transport's. */
        val BY_DOMAIN_CODE =
            mapOf(
                // A taken table is a conflict, not a bad request: nothing about the request was wrong.
                "SLOT_TAKEN" to HttpStatus.CONFLICT,
                "STALE_VERSION" to HttpStatus.CONFLICT,
                "IDEMPOTENCY_KEY_REUSE" to HttpStatus.UNPROCESSABLE_CONTENT,
                "PARTY_TOO_LARGE" to HttpStatus.UNPROCESSABLE_CONTENT,
                // 401, not 403: the client's move is to refresh its token and try again, which
                // is exactly the distinction PERMISSION_DENIED does not carry.
                "UNAUTHENTICATED" to HttpStatus.UNAUTHORIZED,
            )

        val BY_GRPC_CODE =
            mapOf(
                Status.Code.NOT_FOUND to HttpStatus.NOT_FOUND,
                Status.Code.PERMISSION_DENIED to HttpStatus.FORBIDDEN,
                Status.Code.UNAUTHENTICATED to HttpStatus.UNAUTHORIZED,
                Status.Code.INVALID_ARGUMENT to HttpStatus.BAD_REQUEST,
                Status.Code.OUT_OF_RANGE to HttpStatus.UNPROCESSABLE_CONTENT,
                Status.Code.FAILED_PRECONDITION to HttpStatus.CONFLICT,
                Status.Code.ALREADY_EXISTS to HttpStatus.CONFLICT,
                Status.Code.ABORTED to HttpStatus.CONFLICT,
                Status.Code.RESOURCE_EXHAUSTED to HttpStatus.TOO_MANY_REQUESTS,
                Status.Code.UNAVAILABLE to HttpStatus.SERVICE_UNAVAILABLE,
            )
    }
}

/** A failure the gateway itself raises, before any service is called. */
class GatewayException(
    val status: HttpStatus,
    val code: String,
    override val message: String,
    val metadata: Map<String, String> = emptyMap(),
    cause: Throwable? = null,
) : RuntimeException(message, cause)
