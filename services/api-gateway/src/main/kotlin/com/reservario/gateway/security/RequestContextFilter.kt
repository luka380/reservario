package com.reservario.gateway.security

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.security.JwtVerifier
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono
import java.util.UUID

/**
 * Establishes who is calling, once, at the edge.
 *
 * The token is verified here so a handler never has to, but it is also **forwarded
 * unchanged**: every service verifies it again. The gateway is a convenience, not a trust
 * boundary — anything that can reach a service's port directly gains nothing by skipping it.
 *
 * A bad token is not rejected here either. Plenty of routes are public, and a guest browsing
 * restaurants with a stale token in their browser should see the restaurants, not a 401.
 */
@Component
class RequestContextFilter(
    private val verifier: JwtVerifier,
) : WebFilter,
    Ordered {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun getOrder(): Int = FILTER_ORDER

    override fun filter(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
    ): Mono<Void> {
        val correlationId = correlationOf(exchange)
        val raw = bearerOf(exchange)
        val token =
            raw?.let {
                runCatching { verifier.verify(it) }
                    .onFailure { failure ->
                        if (failure is DomainError) log.debug("rejecting token: {}", failure.message)
                    }.getOrNull()
            }

        val caller =
            Caller(
                token = token,
                rawToken = raw?.takeIf { token != null },
                correlationId = correlationId,
                idempotencyKey = exchange.request.headers.getFirst(IDEMPOTENCY_HEADER),
            )

        exchange.response.headers.add(CORRELATION_HEADER, correlationId.toString())
        exchange.attributes[Caller.KEY] = caller

        return chain
            .filter(exchange)
            .contextWrite { it.withCaller(caller) }
    }

    private fun correlationOf(exchange: ServerWebExchange): UUID =
        exchange.request.headers
            .getFirst(CORRELATION_HEADER)
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: UUID.randomUUID()

    private fun bearerOf(exchange: ServerWebExchange): String? =
        exchange.request.headers
            .getFirst("Authorization")
            ?.takeIf { it.startsWith(BEARER, ignoreCase = true) }
            ?.substring(BEARER.length)
            ?.trim()
            ?.takeIf(String::isNotBlank)

    companion object {
        const val CORRELATION_HEADER = "X-Correlation-Id"
        const val IDEMPOTENCY_HEADER = "Idempotency-Key"
        private const val BEARER = "Bearer "
        private const val FILTER_ORDER = -100

        /** The caller, for filters that run after this one and cannot suspend. */
        fun of(exchange: ServerWebExchange): Caller? = exchange.attributes[Caller.KEY] as? Caller

        val CallContextKeys = CallContext
    }
}
