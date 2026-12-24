package com.reservario.platform.grpc

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusRuntimeException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.transaction.CannotCreateTransactionException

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
 * Turns what a coroutine handler throws into a gRPC status. A `ServerInterceptor` never sees these
 * exceptions, so every handler calls this.
 *
 * Anything but a [DomainError] is a bug, and is logged here before the caller gets INTERNAL.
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
        throw if (isOutage(e)) coded(Status.UNAVAILABLE, "UNAVAILABLE", e) else coded(Status.INTERNAL, "INTERNAL", e)
    }

private fun coded(
    status: Status,
    code: String,
    failure: Exception,
) = StatusRuntimeException(
    status.withDescription(failure::class.simpleName ?: "internal error"),
    Metadata().apply { put(GrpcErrorMapping.CODE_KEY, code) },
)

/** The database cannot be reached: nothing is wrong with the request, and it is worth sending again. */
private fun isOutage(failure: Exception): Boolean =
    failure is DataAccessResourceFailureException || failure is CannotCreateTransactionException
