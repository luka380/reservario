package com.reservario.platform.grpc

import com.reservario.platform.core.error.DomainError
import io.grpc.ForwardingServerCallListener
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor

/**
 * Safety net for blocking handlers, which throw on the calling thread.
 *
 * Coroutine handlers must use [mapDomainErrors] instead: their exceptions never pass
 * through an interceptor. Both routes produce the same status and trailers.
 */
class ErrorMappingInterceptor : ServerInterceptor {
    override fun <Q : Any, A : Any> interceptCall(
        call: ServerCall<Q, A>,
        headers: Metadata,
        next: ServerCallHandler<Q, A>,
    ): ServerCall.Listener<Q> {
        val delegate = next.startCall(call, headers)
        return object : ForwardingServerCallListener.SimpleForwardingServerCallListener<Q>(delegate) {
            override fun onHalfClose() = guard { super.onHalfClose() }

            override fun onMessage(message: Q) = guard { super.onMessage(message) }

            private inline fun guard(block: () -> Unit) {
                try {
                    block()
                } catch (e: DomainError) {
                    call.close(GrpcErrorMapping.statusOf(e), GrpcErrorMapping.trailersOf(e))
                }
            }
        }
    }
}
