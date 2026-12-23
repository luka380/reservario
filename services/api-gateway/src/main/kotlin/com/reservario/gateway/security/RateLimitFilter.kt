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
 * Signing in is held far tighter than everything else, because that is worth guessing at. If
 * Redis is unavailable the limiter **fails open**: taking the whole site down with it would be
 * a worse outage than the one it guards against.
 */
@Component
class RateLimitFilter(
    private val redis: ReactiveStringRedisTemplate,
    private val addresses: ClientAddress,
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
        val key = "rl:${limit.first}:${identityOf(exchange, limit.first)}:$window"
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
                method == "POST" && GUESSABLE.containsMatchIn(path) -> AUTH to AUTH_LIMIT
                method == "POST" && LOOKUPS.containsMatchIn(path) -> LOOKUP to LOOKUP_LIMIT
                method == "POST" && BOOKINGS.containsMatchIn(path) -> "booking" to BOOKING_LIMIT
                path.startsWith("/api/") -> "api" to API_LIMIT
                else -> null
            }

        /** Everything that takes a password, or sends somebody an email. */
        private val GUESSABLE = Regex("^/api/auth/(login|register|password/.+|email/.+)$")

        /** Asking whether a booking code or somebody's address exists. */
        private val LOOKUPS = Regex("^/api/(reservations/lookup|restaurants/[^/]+/users/lookup)$")
        private val BOOKINGS = Regex("^/api/restaurants/[^/]+/(reservations|holds)$")
        const val AUTH = "auth"
        const val LOOKUP = "lookup"
        const val AUTH_LIMIT = 5
        const val LOOKUP_LIMIT = 10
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
     * Somebody signed in is counted as themselves, so a whole café behind one address is not
     * slowed down by one busy person. Signing in is always counted by address: whoever is
     * guessing passwords has an account to do it from, or can make one. A token that does not
     * verify counts for nothing, or every made-up one would start a new count.
     */
    private fun identityOf(
        exchange: ServerWebExchange,
        bucket: String,
    ): String {
        val signedIn = RequestContextFilter.of(exchange)?.token?.subject
        return if (bucket == AUTH || signedIn == null) addresses.of(exchange.request) else signedIn.toString()
    }
}
