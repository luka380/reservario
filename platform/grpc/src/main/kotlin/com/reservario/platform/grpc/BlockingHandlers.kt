package com.reservario.platform.grpc

import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.kotlin.CoroutineContextServerInterceptor
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext

/**
 * Runs handlers on threads that may wait. They all ask a database, and by default they would do
 * it on one thread for each processor: a few slow questions, and nobody else is answered.
 */
class BlockingHandlers : CoroutineContextServerInterceptor() {
    override fun coroutineContext(
        call: ServerCall<*, *>,
        headers: Metadata,
    ): CoroutineContext = Dispatchers.IO
}
