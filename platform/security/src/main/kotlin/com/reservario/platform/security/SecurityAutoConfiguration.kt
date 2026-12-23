package com.reservario.platform.security

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import java.time.Clock

/** Checking tokens and permissions, the same in every service. Where the keys come from is up to each. */
@AutoConfiguration
class SecurityAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun clock(): Clock = Clock.systemUTC()

    @Bean
    fun jwtVerifier(
        jwkSource: JwkSource,
        clock: Clock,
    ) = JwtVerifier(jwkSource, clock)

    @Bean
    fun permissionEvaluator(catalog: PermissionCatalog) = PermissionEvaluator(catalog)
}
