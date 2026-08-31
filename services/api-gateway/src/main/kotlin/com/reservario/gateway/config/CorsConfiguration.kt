package com.reservario.gateway.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.reactive.CorsWebFilter
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource

/**
 * Lets the web client talk to the API from its own origin.
 *
 * Origins are listed rather than wildcarded, and credentials are allowed, because the refresh
 * token travels as a cookie — and a browser refuses to send a cookie to a wildcard origin,
 * which is the correct behaviour and the reason the list has to be explicit.
 */
@Configuration
class CorsConfiguration {
    @Bean
    fun corsWebFilter(
        @Value("\${reservario.web.origins}") origins: String,
    ): CorsWebFilter {
        val config =
            CorsConfiguration().apply {
                allowedOrigins = origins.split(",").map(String::trim).filter(String::isNotEmpty)
                allowedMethods = listOf("GET", "POST", "PUT", "DELETE", "OPTIONS")
                allowedHeaders = listOf("Authorization", "Content-Type", "Idempotency-Key", "X-Correlation-Id")
                exposedHeaders = listOf("X-Correlation-Id", "Idempotent-Replay", "Retry-After")
                allowCredentials = true
                maxAge = 3600
            }
        return CorsWebFilter(
            UrlBasedCorsConfigurationSource().apply { registerCorsConfiguration("/**", config) },
        )
    }
}
