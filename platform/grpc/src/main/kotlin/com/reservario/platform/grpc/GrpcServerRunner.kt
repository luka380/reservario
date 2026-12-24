package com.reservario.platform.grpc

import io.grpc.BindableService
import io.grpc.Server
import io.grpc.ServerBuilder
import io.grpc.ServerInterceptor
import io.grpc.ServerInterceptors
import io.grpc.protobuf.services.ProtoReflectionServiceV1
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import java.util.concurrent.TimeUnit

/**
 * Runs a gRPC server for as long as the Spring context lives. Every service has the same
 * interceptors in the same order.
 *
 * Reflection is on, so `grpcurl` can explore a running service without the protos.
 */
class GrpcServerRunner(
    private val port: Int,
    private val services: List<BindableService>,
    private val interceptors: List<ServerInterceptor> = defaultInterceptors(),
    private val shutdownGraceSeconds: Long = DEFAULT_GRACE_SECONDS,
    private val enableReflection: Boolean = true,
) : SmartLifecycle {
    private val log = LoggerFactory.getLogger(javaClass)
    private var server: Server? = null

    override fun start() {
        if (server != null) return
        val builder = ServerBuilder.forPort(port)
        services.forEach { builder.addService(ServerInterceptors.intercept(it, interceptors)) }
        if (enableReflection) builder.addService(ProtoReflectionServiceV1.newInstance())

        server = builder.build().start()
        log.info("gRPC server listening on port {} with {} service(s)", port, services.size)
    }

    override fun stop() {
        server?.let { running ->
            log.info("gRPC server shutting down")
            running.shutdown()
            if (!running.awaitTermination(shutdownGraceSeconds, TimeUnit.SECONDS)) {
                running.shutdownNow()
            }
        }
        server = null
    }

    override fun isRunning(): Boolean = server?.isShutdown == false

    /** Late enough that the datasource and migrations are ready before traffic is accepted. */
    override fun getPhase(): Int = Int.MAX_VALUE - 1

    val boundPort: Int
        get() = server?.port ?: port

    companion object {
        private const val DEFAULT_GRACE_SECONDS = 10L

        /** Correlation first so an id exists before anything else can log or fail. */
        fun defaultInterceptors(): List<ServerInterceptor> = listOf(CorrelationInterceptor(), ErrorMappingInterceptor(), BlockingHandlers())
    }
}
