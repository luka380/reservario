package com.reservario.identity.config

import com.reservario.identity.infrastructure.CachedPermissionCatalog
import com.reservario.identity.infrastructure.KeyVault
import com.reservario.identity.infrastructure.PasswordHasher
import com.reservario.identity.infrastructure.RoleRepository
import com.reservario.identity.infrastructure.SigningKeyRepository
import com.reservario.identity.infrastructure.SigningKeys
import com.reservario.identity.infrastructure.TokenIssuer
import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.messaging.KafkaEventPublisher
import com.reservario.platform.messaging.OutboxDrainJob
import com.reservario.platform.messaging.OutboxPublisher
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.JwtVerifier
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.security.PermissionEvaluator
import io.grpc.BindableService
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Duration

@Configuration
@EnableScheduling
class IdentityConfiguration {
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
        JwkSource { kid -> signingKeys.publishable().firstOrNull { it.first == kid }?.second as RSAPublicKey? }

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
}
