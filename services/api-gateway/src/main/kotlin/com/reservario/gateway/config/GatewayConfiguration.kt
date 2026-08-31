package com.reservario.gateway.config

import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.infrastructure.GatewayIdentityClient
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.JwtVerifier
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.security.PermissionEvaluator
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.DefaultKafkaConsumerFactory
import org.springframework.scheduling.annotation.EnableScheduling
import java.time.Clock
import java.util.UUID

@Configuration
@EnableScheduling
class GatewayConfiguration {
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    @Bean(destroyMethod = "shutdownNow")
    fun identityChannel(
        @Value("\${reservario.services.identity.host}") host: String,
        @Value("\${reservario.services.identity.port}") port: Int,
    ): ManagedChannel = channel(host, port)

    @Bean(destroyMethod = "shutdownNow")
    fun restaurantChannel(
        @Value("\${reservario.services.restaurant.host}") host: String,
        @Value("\${reservario.services.restaurant.port}") port: Int,
    ): ManagedChannel = channel(host, port)

    @Bean(destroyMethod = "shutdownNow")
    fun reservationChannel(
        @Value("\${reservario.services.reservation.host}") host: String,
        @Value("\${reservario.services.reservation.port}") port: Int,
    ): ManagedChannel = channel(host, port)

    @Bean(destroyMethod = "shutdownNow")
    fun orderingChannel(
        @Value("\${reservario.services.ordering.host}") host: String,
        @Value("\${reservario.services.ordering.port}") port: Int,
    ): ManagedChannel = channel(host, port)

    @Bean(destroyMethod = "shutdownNow")
    fun timelineChannel(
        @Value("\${reservario.services.timeline.host}") host: String,
        @Value("\${reservario.services.timeline.port}") port: Int,
    ): ManagedChannel = channel(host, port)

    @Bean(destroyMethod = "shutdownNow")
    fun notificationChannel(
        @Value("\${reservario.services.notification.host}") host: String,
        @Value("\${reservario.services.notification.port}") port: Int,
    ): ManagedChannel = channel(host, port)

    @Bean
    fun serviceClients(
        identityChannel: ManagedChannel,
        restaurantChannel: ManagedChannel,
        reservationChannel: ManagedChannel,
        orderingChannel: ManagedChannel,
        timelineChannel: ManagedChannel,
        notificationChannel: ManagedChannel,
    ) = ServiceClients(
        identity = identityChannel,
        restaurant = restaurantChannel,
        reservation = reservationChannel,
        ordering = orderingChannel,
        timeline = timelineChannel,
        notification = notificationChannel,
    )

    @Bean(destroyMethod = "shutdown")
    @ConditionalOnMissingBean(JwkSource::class)
    fun gatewayIdentityClient(identityChannel: ManagedChannel): GatewayIdentityClient =
        GatewayIdentityClient(identityChannel).apply { prime() }

    @Bean
    @ConditionalOnMissingBean(PermissionCatalog::class)
    fun permissionCatalog(client: GatewayIdentityClient): PermissionCatalog = client

    @Bean
    fun jwtVerifier(
        jwkSource: JwkSource,
        clock: Clock,
    ) = JwtVerifier(jwkSource, clock)

    @Bean
    fun permissionEvaluator(catalog: PermissionCatalog) = PermissionEvaluator(catalog)

    /**
     * The gateway consumes events only to fan them out over SSE.
     *
     * A random group id per instance, and `latest`: each gateway gets its own copy of the
     * live stream, and a restart does not replay this morning at the screens. Nothing here
     * is stored, so there is nothing to catch up on.
     */
    @Bean
    fun protobufConsumerFactory(
        @Value("\${spring.kafka.bootstrap-servers}") bootstrapServers: String,
    ): ConsumerFactory<String, ByteArray> =
        DefaultKafkaConsumerFactory(
            mapOf(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG to "api-gateway-${UUID.randomUUID()}",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG to StringDeserializer::class.java,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG to ByteArrayDeserializer::class.java,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG to "latest",
            ),
        )

    @Bean
    fun protobufListenerContainerFactory(
        consumerFactory: ConsumerFactory<String, ByteArray>,
    ): ConcurrentKafkaListenerContainerFactory<String, ByteArray> =
        ConcurrentKafkaListenerContainerFactory<String, ByteArray>().apply {
            this.consumerFactory = consumerFactory
        }

    private fun channel(
        host: String,
        port: Int,
    ): ManagedChannel =
        ManagedChannelBuilder
            .forAddress(host, port)
            .usePlaintext()
            // Without this a service restart leaves the gateway holding a dead connection
            // until something tries to use it and fails.
            .keepAliveWithoutCalls(true)
            .build()
}
