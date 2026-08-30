package com.reservario.reservation.config

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.platform.messaging.KafkaEventPublisher
import com.reservario.platform.messaging.OutboxDrainJob
import com.reservario.platform.messaging.OutboxPublisher
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.JwtVerifier
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.reservation.infrastructure.IdentityClient
import io.grpc.BindableService
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock

@Configuration
@EnableScheduling
class ReservationConfiguration {
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    @Bean
    fun transactionTemplate(manager: PlatformTransactionManager) = TransactionTemplate(manager)

    /** Instants and dates go into Mongo and Redis as ISO strings, not as epoch numbers. */
    @Bean
    @Qualifier("projectionObjectMapper")
    fun projectionObjectMapper(): ObjectMapper =
        ObjectMapper()
            .registerKotlinModule()
            .registerModule(JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)

    @Bean
    fun outboxRepository(jdbc: JdbcClient) = OutboxRepository(jdbc)

    @Bean
    fun idempotentConsumer(jdbc: JdbcClient) = IdempotentConsumer(jdbc)

    @Bean
    fun outboxPublisher(
        transactions: TransactionTemplate,
        repository: OutboxRepository,
        kafka: KafkaTemplate<String, ByteArray>,
    ) = OutboxPublisher(transactions, repository, KafkaEventPublisher(kafka))

    @Bean
    fun outboxDrainJob(publisher: OutboxPublisher) = OutboxDrainJob(publisher)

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
