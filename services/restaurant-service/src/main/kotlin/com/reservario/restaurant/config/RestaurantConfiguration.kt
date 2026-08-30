package com.reservario.restaurant.config

import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.messaging.KafkaEventPublisher
import com.reservario.platform.messaging.OutboxDrainJob
import com.reservario.platform.messaging.OutboxPublisher
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.JwtVerifier
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.restaurant.infrastructure.IdentityClient
import io.grpc.BindableService
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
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
class RestaurantConfiguration {
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    @Bean
    fun outboxRepository(jdbc: JdbcClient) = OutboxRepository(jdbc)

    @Bean
    fun transactionTemplate(manager: PlatformTransactionManager) = TransactionTemplate(manager)

    /** Without this the events written in every transaction would never leave the database. */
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

    /** One object serves both roles: it is the same connection and the same cache policy. */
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
