package com.reservario.platform.grpc

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusRuntimeException

/**
 * The one place a [DomainError] becomes a gRPC status.
 *
 * The `when` is exhaustive over the sealed hierarchy, so a new failure mode cannot be
 * added without deciding what a caller sees.
 */
object GrpcErrorMapping {
    val CODE_KEY: Metadata.Key<String> = Metadata.Key.of("x-error-code", Metadata.ASCII_STRING_MARSHALLER)

    fun statusOf(error: DomainError): Status =
        when (error) {
            is DomainError.SlotTaken, is DomainError.OutsideServiceHours -> Status.FAILED_PRECONDITION
            is DomainError.PartyTooLarge, is DomainError.Invalid -> Status.INVALID_ARGUMENT
            is DomainError.BeyondBookingHorizon -> Status.OUT_OF_RANGE
            is DomainError.NotFound -> Status.NOT_FOUND
            is DomainError.PermissionDenied, is DomainError.NotToday -> Status.PERMISSION_DENIED
            is DomainError.Unauthenticated -> Status.UNAUTHENTICATED
            is DomainError.IdempotencyKeyReuse, is DomainError.StaleVersion -> Status.ABORTED
            is DomainError.RateLimited -> Status.RESOURCE_EXHAUSTED
            is DomainError.Conflict -> Status.ALREADY_EXISTS
        }.withDescription(error.message)

    fun trailersOf(error: DomainError): Metadata =
        Metadata().apply {
            put(CODE_KEY, error.code)
            error.metadata.forEach { (key, value) ->
                put(Metadata.Key.of("x-error-$key", Metadata.ASCII_STRING_MARSHALLER), value)
            }
        }

    fun asStatusException(error: DomainError): StatusRuntimeException = StatusRuntimeException(statusOf(error), trailersOf(error))

    /** Reads the domain code back off a failed call, for clients that want to branch on it. */
    fun codeOf(failure: StatusRuntimeException): String? = failure.trailers?.get(CODE_KEY)

    fun metadataOf(
        failure: StatusRuntimeException,
        key: String,
    ): String? = failure.trailers?.get(Metadata.Key.of("x-error-$key", Metadata.ASCII_STRING_MARSHALLER))
}

private val handlerLog = org.slf4j.LoggerFactory.getLogger("com.reservario.platform.grpc.Handlers")

/**
 * Wraps a coroutine gRPC handler so failures arrive as proper statuses.
 *
 * grpc-kotlin runs handlers in a coroutine, so a `ServerInterceptor` never sees the
 * exception — it would surface as an opaque UNKNOWN. Handlers call this instead.
 *
 * Anything that is not a [DomainError] is a bug rather than a refusal, and is logged here
 * with its stack trace before becoming INTERNAL. Without that, a constraint violation
 * reached the caller as `UNKNOWN` with no description and left *no record in any log* —
 * the service said nothing and the gateway could only report that something had gone wrong
 * somewhere. A failure nobody can diagnose is barely better than one nobody notices.
 */
suspend fun <T> mapDomainErrors(block: suspend () -> T): T =
    try {
        block()
    } catch (e: DomainError) {
        throw GrpcErrorMapping.asStatusException(e)
    } catch (e: StatusRuntimeException) {
        // Already carries a status and a code; wrapping it again would lose both.
        throw e
    } catch (e: kotlinx.coroutines.CancellationException) {
        // The caller hung up. Not a fault, and swallowing it would break cancellation.
        throw e
    } catch (e: Exception) {
        handlerLog.error("unhandled failure in a gRPC handler", e)
        throw StatusRuntimeException(
            Status.INTERNAL.withDescription(e::class.simpleName ?: "internal error"),
            GrpcErrorMapping.trailersOf(DomainError.Conflict("internal")).also {
                it.removeAll(GrpcErrorMapping.CODE_KEY)
                it.put(GrpcErrorMapping.CODE_KEY, "INTERNAL")
            },
        )
    }
