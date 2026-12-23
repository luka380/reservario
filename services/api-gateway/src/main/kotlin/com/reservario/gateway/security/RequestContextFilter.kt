package com.reservario.gateway.security

import com.reservario.platform.core.error.DomainError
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
 * Works out who is calling, once per request.
 *
 * The token is passed on unchanged and every service verifies it again, so reaching a service
 * directly gains nothing. A bad token is not refused here: many routes are public, and an old token
 * should not keep a guest from seeing them.
 */
@Component
class RequestContextFilter(
    private val verifier: JwtVerifier,
    private val endedSessions: EndedSessions,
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
        val verified =
            raw?.let {
                runCatching { verifier.verify(it) }
                    .onFailure { failure ->
                        if (failure is DomainError) log.debug("rejecting token: {}", failure.message)
                    }.getOrNull()
            }

        exchange.response.headers.add(CORRELATION_HEADER, correlationId.toString())

        val over = verified?.let(endedSessions::isOver) ?: Mono.just(false)
        return over.flatMap { isOver ->
            val token = verified.takeUnless { isOver }
            val caller =
                Caller(
                    token = token,
                    rawToken = raw?.takeIf { token != null },
                    correlationId = correlationId,
                    idempotencyKey = exchange.request.headers.getFirst(IDEMPOTENCY_HEADER),
                    expired = raw != null && token == null,
                )
            exchange.attributes[Caller.KEY] = caller

            chain
                .filter(exchange)
                .contextWrite { it.withCaller(caller) }
        }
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
    }
}
