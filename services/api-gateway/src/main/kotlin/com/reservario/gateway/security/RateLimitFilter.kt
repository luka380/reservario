package com.reservario.gateway.security

import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono
import java.net.URI
import java.time.Duration

/**
 * A sliding-minute limit per caller and route class.
 *
 * Login is held far tighter than everything else, because that is the endpoint worth
 * guessing at. If Redis is unavailable the limiter **fails open**: a rate limiter that
 * takes the whole site down when its counter store blinks has caused a worse outage than
 * the one it was guarding against.
 */
@Component
class RateLimitFilter(
    private val redis: ReactiveStringRedisTemplate,
) : WebFilter,
    Ordered {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun getOrder(): Int = FILTER_ORDER

    override fun filter(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
    ): Mono<Void> {
        val limit = limitFor(exchange.request)
        if (limit == null) return chain.filter(exchange)

        val key = "rl:${limit.first}:${identityOf(exchange.request)}"
        return redis
            .opsForValue()
            .increment(key)
            .flatMap { count ->
                if (count == 1L) {
                    redis.expire(key, WINDOW).thenReturn(count)
                } else {
                    Mono.just(count)
                }
            }.flatMap { count ->
                if (count > limit.second) {
                    tooMany(exchange, limit.second)
                } else {
                    chain.filter(exchange)
                }
            }.onErrorResume { failure ->
                log.warn("rate limiter unavailable, allowing the request through", failure)
                chain.filter(exchange)
            }
    }

    private fun tooMany(
        exchange: ServerWebExchange,
        limit: Int,
    ): Mono<Void> {
        val response = exchange.response
        response.statusCode = HttpStatus.TOO_MANY_REQUESTS
        response.headers.add("Retry-After", WINDOW.seconds.toString())
        response.headers.contentType = org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON

        val problem = ProblemDetail.forStatus(HttpStatus.TOO_MANY_REQUESTS)
        problem.type = URI.create("/errors/rate-limited")
        problem.title = "RATE_LIMITED"
        problem.detail = "Previše zahteva. Pokušajte ponovo za ${WINDOW.seconds} sekundi."
        val body = """{"type":"${problem.type}","title":"RATE_LIMITED","status":429,"detail":"${problem.detail}"}"""
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body.toByteArray())))
    }

    /** Which bucket a request falls in, and how many are allowed a minute. */
    private fun limitFor(request: ServerHttpRequest): Pair<String, Int>? {
        val path = request.path.value()
        return when {
            path.startsWith("/api/auth/login") || path.startsWith("/api/auth/register") -> "auth" to AUTH_LIMIT
            path.startsWith("/api/reservations") && request.method.name() == "POST" -> "booking" to BOOKING_LIMIT
            path.startsWith("/api/") -> "api" to API_LIMIT
            else -> null
        }
    }

    /**
     * Who is being counted.
     *
     * A signed-in caller is counted as themselves, so a whole café behind one address is not
     * throttled because of one busy user; anonymous traffic falls back to the address.
     */
    private fun identityOf(request: ServerHttpRequest): String =
        request.headers
            .getFirst("Authorization")
            ?.hashCode()
            ?.toString()
            ?: request.remoteAddress?.address?.hostAddress
            ?: "unknown"

    private companion object {
        val WINDOW: Duration = Duration.ofMinutes(1)
        const val AUTH_LIMIT = 5
        const val BOOKING_LIMIT = 30
        const val API_LIMIT = 300
        const val FILTER_ORDER = -90
    }
}
