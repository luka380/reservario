package com.reservario.identity.config

import com.reservario.identity.application.AccountLinkSettings
import com.reservario.identity.infrastructure.CachedPermissionCatalog
import com.reservario.identity.infrastructure.KeyVault
import com.reservario.identity.infrastructure.PasswordHasher
import com.reservario.identity.infrastructure.RoleRepository
import com.reservario.identity.infrastructure.SigningKeyRepository
import com.reservario.identity.infrastructure.SigningKeys
import com.reservario.identity.infrastructure.TokenIssuer
import com.reservario.platform.security.JwkSource
import com.reservario.platform.security.PermissionCatalog
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import java.time.Clock
import java.time.Duration

@Configuration
@EnableScheduling
class IdentityConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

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
    fun permissionCatalog(roles: RoleRepository): PermissionCatalog = CachedPermissionCatalog(roles)

    private companion object {
        const val MAIL_THREADS = 2
        const val MAIL_QUEUE = 200
        const val MAIL_SHUTDOWN_SECONDS = 10
    }
}
