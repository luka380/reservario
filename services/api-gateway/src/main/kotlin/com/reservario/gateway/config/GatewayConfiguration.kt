package com.reservario.gateway.config

import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.infrastructure.GatewayIdentityClient
import com.reservario.platform.security.JwkSource
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

@Configuration
@EnableScheduling
@ConfigurationPropertiesScan("com.reservario.gateway")
class GatewayConfiguration {
    @Bean(destroyMethod = "shutdown")
    @ConditionalOnMissingBean(JwkSource::class)
    fun gatewayIdentityClient(clients: ServiceClients): GatewayIdentityClient = GatewayIdentityClient(clients.identity).apply { prime() }
}
