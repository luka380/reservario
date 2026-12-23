package com.reservario.identity.config

import com.reservario.identity.application.AccountLinkSettings
import com.reservario.identity.infrastructure.CachedPermissionCatalog
import com.reservario.identity.infrastructure.KeyVault
import com.reservario.identity.infrastructure.PasswordHasher
import com.reservario.identity.infrastructure.RoleRepository
import com.reservario.identity.infrastructure.SigningKeyRepository
import com.reservario.identity.infrastructure.SigningKeys
import com.reservario.identity.infrastructure.TokenIssuer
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
import io.grpc.BindableService
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.DefaultKafkaConsumerFactory
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration

@Configuration
@EnableScheduling
class IdentityConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

    @Bean
    fun clock(): Clock = Clock.systemUTC()

    @Bean
    fun passwordHasher() = PasswordHasher()

    @Bean
    fun keyVault(
        @Value("\${reservario.security.key-encryption-secret}") secret: String,
    ) = KeyVault(secret)

    @Bean
    fun signingKeys(
        repository: SigningKeyRepository,
        vault: KeyVault,
        clock: Clock,
    ) = SigningKeys(repository, vault, clock).also { it.prepare() }

    @Bean
    fun accountLinkSettings(
        @Value("\${reservario.web-url}") webUrl: String,
        @Value("\${reservario.security.reset-link-ttl}") resetTtl: Duration,
        @Value("\${reservario.security.verification-link-ttl}") verificationTtl: Duration,
    ) = AccountLinkSettings(webUrl, resetTtl, verificationTtl)

    /**
     * Small on purpose, with a queue that fills up rather than grows. Sending mail is the one
     * thing here an outsider can ask for as often as the rate limit lets them.
     */
    @Bean
    fun accountMailExecutor(): ThreadPoolTaskExecutor =
        ThreadPoolTaskExecutor().apply {
            corePoolSize = MAIL_THREADS
            queueCapacity = MAIL_QUEUE
            setThreadNamePrefix("account-mail-")
            setRejectedExecutionHandler { _, _ -> log.error("too much mail waiting; dropping a message") }
            setWaitForTasksToCompleteOnShutdown(true)
            setAwaitTerminationSeconds(MAIL_SHUTDOWN_SECONDS)
        }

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
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG to "earliest",
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG to false,
            ),
        )

    @Bean
    fun protobufListenerContainerFactory(
        consumerFactory: ConsumerFactory<String, ByteArray>,
    ): ConcurrentKafkaListenerContainerFactory<String, ByteArray> =
        ConcurrentKafkaListenerContainerFactory<String, ByteArray>().apply { setConsumerFactory(consumerFactory) }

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

    @Bean
    fun tokenIssuer(
        signingKeys: SigningKeys,
        clock: Clock,
        @Value("\${reservario.security.access-token-ttl-seconds}") ttlSeconds: Long,
    ) = TokenIssuer(signingKeys, Duration.ofSeconds(ttlSeconds), clock)

    /**
     * identity-service verifies tokens against its own keys — it is a service like any other
     * and does not get to trust a caller just because it minted the token.
     */
    @Bean
    fun jwkSource(signingKeys: SigningKeys): JwkSource =
        JwkSource { kid -> signingKeys.publishable().firstOrNull { it.first == kid }?.second }

    @Bean
    fun jwtVerifier(
        jwkSource: JwkSource,
        clock: Clock,
    ) = JwtVerifier(jwkSource, clock)

    @Bean
    fun permissionCatalog(roles: RoleRepository): PermissionCatalog = CachedPermissionCatalog(roles)

    @Bean
    fun permissionEvaluator(catalog: PermissionCatalog) = PermissionEvaluator(catalog)

    @Bean
    fun grpcServer(
        services: List<BindableService>,
        @Value("\${reservario.grpc.port}") port: Int,
    ) = GrpcServerRunner(port, services)

    private companion object {
        const val MAIL_THREADS = 2
        const val MAIL_QUEUE = 200
        const val MAIL_SHUTDOWN_SECONDS = 10
    }
}
