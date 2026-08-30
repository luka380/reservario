package com.reservario.timeline.config

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.google.protobuf.TypeRegistry
import com.google.protobuf.util.JsonFormat
import com.reservario.contracts.identity.v1.RoleAssigned
import com.reservario.contracts.identity.v1.RoleRevoked
import com.reservario.contracts.identity.v1.UserRegistered
import com.reservario.contracts.reservation.v1.GuestUpserted
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.contracts.reservation.v1.TableBlocked
import com.reservario.contracts.reservation.v1.TablesReassigned
import com.reservario.contracts.restaurant.v1.AreaChanged
import com.reservario.contracts.restaurant.v1.AssignmentChanged
import com.reservario.contracts.restaurant.v1.BusinessDayMaterialized
import com.reservario.contracts.restaurant.v1.BusinessDayOverridden
import com.reservario.contracts.restaurant.v1.CombinationChanged
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.contracts.restaurant.v1.ShiftPublished
import com.reservario.contracts.restaurant.v1.TableChanged
import com.reservario.contracts.restaurant.v1.TableRetired
import com.reservario.contracts.restaurant.v1.TurnTimesChanged
import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.JwtVerifier
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.timeline.infrastructure.IdentityClient
import io.grpc.BindableService
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.DefaultKafkaConsumerFactory
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock

@Configuration
class TimelineConfiguration {
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    @Bean
    fun transactionTemplate(manager: PlatformTransactionManager) = TransactionTemplate(manager)

    @Bean
    fun objectMapper(): ObjectMapper =
        ObjectMapper()
            .registerKotlinModule()
            .registerModule(JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)

    /**
     * Teaches JsonFormat every payload type the timeline may be handed.
     *
     * A type missing from here is not fatal: the entry is still written, with the type url in
     * place of the payload, because a gap in the rendering is better than a gap in the record.
     */
    @Bean
    fun protobufPrinter(): JsonFormat.Printer =
        JsonFormat
            .printer()
            .usingTypeRegistry(
                TypeRegistry
                    .newBuilder()
                    .add(UserRegistered.getDescriptor())
                    .add(RoleAssigned.getDescriptor())
                    .add(RoleRevoked.getDescriptor())
                    .add(RestaurantChanged.getDescriptor())
                    .add(AreaChanged.getDescriptor())
                    .add(TableChanged.getDescriptor())
                    .add(TableRetired.getDescriptor())
                    .add(CombinationChanged.getDescriptor())
                    .add(TurnTimesChanged.getDescriptor())
                    .add(BusinessDayMaterialized.getDescriptor())
                    .add(BusinessDayOverridden.getDescriptor())
                    .add(ShiftPublished.getDescriptor())
                    .add(AssignmentChanged.getDescriptor())
                    .add(ReservationChanged.getDescriptor())
                    .add(TablesReassigned.getDescriptor())
                    .add(TableBlocked.getDescriptor())
                    .add(GuestUpserted.getDescriptor())
                    .build(),
            ).omittingInsignificantWhitespace()

    @Bean
    fun idempotentConsumer(jdbc: JdbcClient) = IdempotentConsumer(jdbc)

    @Bean
    fun protobufConsumerFactory(
        @Value("\${spring.kafka.bootstrap-servers}") bootstrapServers: String,
    ): ConsumerFactory<String, ByteArray> =
        DefaultKafkaConsumerFactory(
            mapOf(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to bootstrapServers,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG to StringDeserializer::class.java,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG to ByteArrayDeserializer::class.java,
                // The timeline starts at the beginning of the log: a history that begins when
                // the service was first deployed is not a history.
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG to "earliest",
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG to false,
            ),
        )

    @Bean
    fun protobufListenerContainerFactory(
        consumerFactory: ConsumerFactory<String, ByteArray>,
    ): ConcurrentKafkaListenerContainerFactory<String, ByteArray> =
        ConcurrentKafkaListenerContainerFactory<String, ByteArray>().apply {
            this.consumerFactory = consumerFactory
        }

    @Bean(destroyMethod = "shutdownNow")
    fun identityChannel(
        @Value("\${reservario.identity.grpc-host}") host: String,
        @Value("\${reservario.identity.grpc-port}") port: Int,
    ): ManagedChannel = ManagedChannelBuilder.forAddress(host, port).usePlaintext().build()

    @Bean
    @ConditionalOnMissingBean(JwkSource::class)
    fun identityClient(channel: ManagedChannel) = IdentityClient(channel)

    @Bean
    @ConditionalOnMissingBean(PermissionCatalog::class)
    fun permissionCatalog(client: IdentityClient): PermissionCatalog = client

    @Bean
    fun jwtVerifier(
        jwkSource: JwkSource,
        clock: Clock,
    ) = JwtVerifier(jwkSource, clock)

    @Bean
    fun permissionEvaluator(catalog: PermissionCatalog) = PermissionEvaluator(catalog)

    @Bean
    fun grpcServer(
        services: List<BindableService>,
        @Value("\${reservario.grpc.port}") port: Int,
    ) = GrpcServerRunner(port, services)
}
