package com.reservario.platform.identity

import com.reservario.platform.grpc.Deadline
import com.reservario.platform.security.JwkSource
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean

/** Public keys and the permission catalogue from identity-service, over one connection. */
@AutoConfiguration
@ConditionalOnMissingBean(JwkSource::class)
class IdentityClientAutoConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    fun identityChannel(
        @Value("\${reservario.identity.grpc-host}") host: String,
        @Value("\${reservario.identity.grpc-port}") port: Int,
    ): ManagedChannel =
        ManagedChannelBuilder
            .forAddress(host, port)
            .usePlaintext()
            .intercept(Deadline(PATIENCE_SECONDS))
            .build()

    @Bean
    fun identityClient(identityChannel: ManagedChannel) = IdentityClient(identityChannel)

    private companion object {
        /** A request is waiting while this is asked, and the last known answer is nearly always right. */
        const val PATIENCE_SECONDS = 2L
    }
}
