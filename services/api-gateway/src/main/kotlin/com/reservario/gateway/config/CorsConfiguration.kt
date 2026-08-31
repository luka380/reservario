package com.reservario.gateway.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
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
    // First, ahead of every security filter. A 401 or a 429 without CORS headers is not
    // readable by the page that provoked it: the browser reports a CORS failure and the real
    // reason never reaches the person looking at the screen.
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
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
                maxAge = PREFLIGHT_CACHE_SECONDS
            }
        return CorsWebFilter(
            UrlBasedCorsConfigurationSource().apply { registerCorsConfiguration("/**", config) },
        )
    }

    private companion object {
        /** An hour: the allowed methods and headers change only when this file does. */
        const val PREFLIGHT_CACHE_SECONDS = 3600L
    }
}
