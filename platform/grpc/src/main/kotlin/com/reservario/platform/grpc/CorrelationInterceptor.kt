package com.reservario.platform.grpc

import io.grpc.Context
import io.grpc.Contexts
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import org.slf4j.MDC
import java.util.UUID

/**
 * Binds call metadata into the gRPC [Context] and the logging MDC.
 *
 * One correlation id follows a user action from the browser, through every service, into
 * every log line and onto every Kafka event, so a single id explains an entire booking.
 * A caller that omits one gets a fresh id rather than an error.
 */
class CorrelationInterceptor : ServerInterceptor {
    override fun <Q : Any, A : Any> interceptCall(
        call: ServerCall<Q, A>,
        headers: Metadata,
        next: ServerCallHandler<Q, A>,
    ): ServerCall.Listener<Q> {
        val correlation = parseOrNew(headers.get(CallContext.CORRELATION_HEADER))
        MDC.put(MDC_KEY, correlation.toString())

        val context =
            Context
                .current()
                .withValue(CallContext.CORRELATION, correlation)
                .withValue(CallContext.TOKEN, headers.get(CallContext.AUTH_HEADER)?.removePrefix(BEARER))
                .withValue(CallContext.ACTOR_NAME, CallContext.decodeActor(headers.get(CallContext.ACTOR_HEADER)))
                .withValue(CallContext.IDEMPOTENCY_KEY, headers.get(CallContext.IDEMPOTENCY_HEADER))

        return object : ServerCall.Listener<Q>() {
            private val delegate = Contexts.interceptCall(context, call, headers, next)

            override fun onMessage(message: Q) = withMdc { delegate.onMessage(message) }

            override fun onHalfClose() = withMdc { delegate.onHalfClose() }

            override fun onCancel() = withMdc { delegate.onCancel() }

            override fun onComplete() =
                try {
                    withMdc { delegate.onComplete() }
                } finally {
                    MDC.remove(MDC_KEY)
                }

            override fun onReady() = withMdc { delegate.onReady() }

            private inline fun withMdc(block: () -> Unit) {
                MDC.put(MDC_KEY, correlation.toString())
                block()
            }
        }
    }

    private fun parseOrNew(raw: String?): UUID =
        try {
            raw?.let(UUID::fromString) ?: UUID.randomUUID()
        } catch (_: IllegalArgumentException) {
            UUID.randomUUID()
        }

    companion object {
        const val MDC_KEY = "correlationId"
        private const val BEARER = "Bearer "
    }
}
