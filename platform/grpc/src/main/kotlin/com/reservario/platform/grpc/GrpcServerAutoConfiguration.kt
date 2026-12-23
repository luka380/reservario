package com.reservario.platform.grpc

import io.grpc.BindableService
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean

/** Serves whatever gRPC services the application has, once it says on which port. */
@AutoConfiguration
@ConditionalOnProperty("reservario.grpc.port")
class GrpcServerAutoConfiguration {
    @Bean
    fun grpcServer(
        services: List<BindableService>,
        @Value("\${reservario.grpc.port}") port: Int,
    ) = GrpcServerRunner(port, services)
}
