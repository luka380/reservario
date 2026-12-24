package com.reservario.platform.grpc

import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientCall
import io.grpc.ClientInterceptor
import io.grpc.MethodDescriptor
import java.util.concurrent.TimeUnit

/** Gives every call an end. Without one, a service that hangs takes whoever asked it along. */
class Deadline(
    private val seconds: Long,
) : ClientInterceptor {
    override fun <Q, A> interceptCall(
        method: MethodDescriptor<Q, A>,
        options: CallOptions,
        next: Channel,
    ): ClientCall<Q, A> =
        next.newCall(method, if (options.deadline == null) options.withDeadlineAfter(seconds, TimeUnit.SECONDS) else options)
}
