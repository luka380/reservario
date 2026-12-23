package com.reservario.ordering.config

import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.identity.IdentityClient
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.platform.messaging.KafkaEventPublisher
import com.reservario.platform.messaging.OutboxDrainJob
import com.reservario.platform.messaging.OutboxPublisher
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.JwtVerifier
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.security.PermissionEvaluator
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
import org.springframework.data.mongodb.core.convert.MongoCustomConversions
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.DefaultKafkaConsumerFactory
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.jacksonMapperBuilder
import java.time.Clock

@Configuration
@EnableScheduling
class OrderingConfiguration {
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    @Bean
    fun transactionTemplate(manager: PlatformTransactionManager) = TransactionTemplate(manager)

    @Bean
    fun objectMapper(): ObjectMapper = jacksonMapperBuilder().build()

    /** Prices keep their two decimals in MongoDB instead of becoming text or a float. */
    @Bean
    fun mongoConversions(): MongoCustomConversions =
        MongoCustomConversions.create { it.bigDecimal(MongoCustomConversions.BigDecimalRepresentation.DECIMAL128) }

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

    @Bean
    fun protobufConsumerFactory(
        @Value("\${spring.kafka.bootstrap-servers}") bootstrapServers: String,
    ): ConsumerFactory<String, ByteArray> =
        DefaultKafkaConsumerFactory(
            mapOf(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to bootstrapServers,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG to StringDeserializer::class.java,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG to ByteArrayDeserializer::class.java,
                // Sessions follow seatings that happen from now on; replaying last month's
                // service would open tables nobody is sitting at.
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG to "latest",
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG to false,
            ),
        )

    @Bean
    fun protobufListenerContainerFactory(
        consumerFactory: ConsumerFactory<String, ByteArray>,
    ): ConcurrentKafkaListenerContainerFactory<String, ByteArray> =
        ConcurrentKafkaListenerContainerFactory<String, ByteArray>().apply {
            setConsumerFactory(consumerFactory)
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
