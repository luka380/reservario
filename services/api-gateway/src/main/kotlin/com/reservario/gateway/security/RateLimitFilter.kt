package com.reservario.gateway.security

import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono
import java.time.Clock
import java.time.Duration

/**
 * A one-minute window per caller and route class.
 *
 * A fixed window, not a rolling one: a caller can in principle spend two windows' worth
 * across a boundary. That is the standard trade and it is fine here — the limit exists to
 * stop password guessing and runaway clients, not to meter a paid API to the request.
 *
 * The window number is part of the key rather than something a TTL has to enforce. Counting
 * into one key and expiring it afterwards means a failed `EXPIRE` leaves a counter that never
 * resets, and the caller is locked out for good by the mechanism meant to slow them down.
 * A new key each minute cannot fail that way.
 *
 * Login is held far tighter than everything else, because that is the endpoint worth
 * guessing at. If Redis is unavailable the limiter **fails open**: a rate limiter that
 * takes the whole site down when its counter store blinks has caused a worse outage than
 * the one it was guarding against.
 */
@Component
class RateLimitFilter(
    private val redis: ReactiveStringRedisTemplate,
    private val clock: Clock,
) : WebFilter,
    Ordered {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun getOrder(): Int = FILTER_ORDER

    override fun filter(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
    ): Mono<Void> {
        // A preflight is the browser asking permission, not the client doing work.
        if (exchange.request.method == HttpMethod.OPTIONS) return chain.filter(exchange)

        val limit = limitFor(exchange.request)
        if (limit == null) return chain.filter(exchange)

        val window = clock.instant().epochSecond / WINDOW.seconds
        val key = "rl:${limit.first}:${identityOf(exchange.request)}:$window"
        return redis
            .opsForValue()
            .increment(key)
            .flatMap { count ->
                // Two windows of grace so a clock skew between instances cannot drop a
                // counter that is still being written to.
                if (count == 1L) redis.expire(key, WINDOW.multipliedBy(2)).thenReturn(count) else Mono.just(count)
            }.flatMap { count ->
                if (count > limit.second) {
                    tooMany(exchange)
                } else {
                    chain.filter(exchange)
                }
            }.onErrorResume { failure ->
                log.warn("rate limiter unavailable, allowing the request through", failure)
                chain.filter(exchange)
            }
    }

    private fun tooMany(exchange: ServerWebExchange): Mono<Void> {
        val response = exchange.response
        response.statusCode = HttpStatus.TOO_MANY_REQUESTS
        response.headers.add("Retry-After", WINDOW.seconds.toString())
        response.headers.contentType = MediaType.APPLICATION_PROBLEM_JSON
        return response.writeWith(Mono.just(response.bufferFactory().wrap(TOO_MANY_BODY.toByteArray())))
    }

    /** Which bucket a request falls in, and how many are allowed a minute. */
    internal fun limitFor(request: ServerHttpRequest): Pair<String, Int>? = bucketFor(request.path.value(), request.method.name())

    internal companion object Buckets {
        /**
         * Split out from the request so it can be asserted directly.
         *
         * The booking bucket used to match `/api/reservations`, a path this gateway does not
         * serve — bookings quietly fell into the general limit instead. A limit that matches
         * nothing fails silently, so the mapping is tested rather than read.
         */
        fun bucketFor(
            path: String,
            method: String,
        ): Pair<String, Int>? =
            when {
                path.startsWith("/api/auth/login") || path.startsWith("/api/auth/register") -> "auth" to AUTH_LIMIT
                method == "POST" && RESERVATIONS.containsMatchIn(path) -> "booking" to BOOKING_LIMIT
                path.startsWith("/api/") -> "api" to API_LIMIT
                else -> null
            }

        private val RESERVATIONS = Regex("^/api/restaurants/[^/]+/reservations$")
        const val AUTH_LIMIT = 5
        const val BOOKING_LIMIT = 30
        const val API_LIMIT = 300

        val WINDOW: Duration = Duration.ofMinutes(1)
        const val FILTER_ORDER = -90
        const val TOO_MANY_BODY =
            """{"type":"/errors/rate-limited","title":"RATE_LIMITED","status":429,""" +
                """"detail":"Previše zahteva. Pokušajte ponovo za minut."}"""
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
}
