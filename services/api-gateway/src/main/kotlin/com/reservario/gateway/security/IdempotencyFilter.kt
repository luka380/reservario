package com.reservario.gateway.security

import org.reactivestreams.Publisher
import org.springframework.core.Ordered
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.core.io.buffer.DefaultDataBufferFactory
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.server.reactive.ServerHttpRequestDecorator
import org.springframework.http.server.reactive.ServerHttpResponse
import org.springframework.http.server.reactive.ServerHttpResponseDecorator
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.ServerWebExchangeDecorator
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration

/**
 * Makes a repeated request harmless: the first answer is kept under the caller's key and given
 * again.
 *
 * The same key with a different body is refused, since the old answer would hide a client's bug.
 * Keys belong to one caller, or the second person to send `Idempotency-Key: 1` would get the first
 * one's booking.
 */
@Component
class IdempotencyFilter(
    private val redis: ReactiveStringRedisTemplate,
    private val guard: RedisGuard,
    private val addresses: ClientAddress,
) : WebFilter,
    Ordered {
    override fun getOrder(): Int = FILTER_ORDER

    override fun filter(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
    ): Mono<Void> {
        if (exchange.request.method != HttpMethod.POST) return chain.filter(exchange)
        // An answer that carries somebody's session is not kept for the next one to ask.
        if (exchange.request.path
                .value()
                .startsWith(SESSIONS)
        ) {
            return chain.filter(exchange)
        }
        val key = exchange.request.headers.getFirst(RequestContextFilter.IDEMPOTENCY_HEADER)
        if (key.isNullOrBlank()) return chain.filter(exchange)

        val caller = callerOf(exchange)
        return DataBufferUtils
            .join(exchange.request.body)
            .map { buffer ->
                val bytes = ByteArray(buffer.readableByteCount())
                buffer.read(bytes)
                DataBufferUtils.release(buffer)
                bytes
            }.defaultIfEmpty(ByteArray(0))
            .flatMap { body -> handle(exchange, chain, "$caller:$key", body) }
    }

    private fun handle(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
        key: String,
        body: ByteArray,
    ): Mono<Void> {
        val fingerprint = digest("${exchange.request.path.value()}\n".toByteArray() + body)
        val redisKey = "idem:$key"
        val replayed = exchange.withReplayedBody(body)

        // Deliberately not `switchIfEmpty`: every branch below returns Mono<Void>, which is
        // empty by definition, so an empty-means-absent test would fire the fallback *after*
        // a successful replay — writing the cached response and then running the request
        // again. "No stored value" is a value of its own instead, and so is "nobody can say":
        // losing idempotency is bad, and losing the ability to book is worse.
        return guard
            .ask<Stored>(Stored.Unknown) {
                redis
                    .opsForValue()
                    .get(redisKey)
                    .map<Stored> { Stored.Answer(it) }
                    .defaultIfEmpty(Stored.Nothing)
            }.flatMap { stored ->
                when (stored) {
                    is Stored.Answer -> replayOrReject(exchange, stored.record, fingerprint)
                    Stored.Nothing -> reserve(replayed, chain, redisKey, fingerprint)
                    Stored.Unknown -> chain.filter(replayed)
                }
            }
    }

    private sealed interface Stored {
        data class Answer(
            val record: String,
        ) : Stored

        data object Nothing : Stored

        data object Unknown : Stored
    }

    /**
     * Claims the key, then runs the request.
     *
     * `SET NX` losing means another request with the same key claimed it a moment ago. That
     * one is in flight, and running this one too is exactly the duplicate the header exists
     * to prevent — so the caller is told to retry rather than served a second booking.
     */
    private fun reserve(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
        redisKey: String,
        fingerprint: String,
    ): Mono<Void> =
        guard
            .ask(otherwise = true) { redis.opsForValue().setIfAbsent(redisKey, fingerprint + SEPARATOR, LONGEST_REQUEST) }
            .flatMap { claimed ->
                if (claimed) {
                    proceed(exchange, chain, redisKey, fingerprint)
                } else {
                    write(exchange.response, HttpStatus.CONFLICT, IN_PROGRESS_BODY)
                }
            }

    private fun replayOrReject(
        exchange: ServerWebExchange,
        stored: String,
        fingerprint: String,
    ): Mono<Void> {
        if (stored.substringBefore(SEPARATOR) != fingerprint) {
            return write(exchange.response, HttpStatus.UNPROCESSABLE_CONTENT, KEY_REUSE_BODY)
        }
        val cached = stored.substringAfter(SEPARATOR)
        if (cached.isBlank()) {
            // The first request is still in flight; telling the client to retry is honest.
            return write(exchange.response, HttpStatus.CONFLICT, IN_PROGRESS_BODY)
        }
        // The original status is replayed too, not just the body. A retry that turned a 201
        // into a 200 would tell the client its booking already existed when in fact this is
        // the very response that created it.
        val status = HttpStatus.valueOf(cached.substringBefore(SEPARATOR).toInt())
        exchange.response.headers.add(REPLAY_HEADER, "true")
        exchange.response.headers.contentType = MediaType.APPLICATION_JSON
        return write(exchange.response, status, cached.substringAfter(SEPARATOR))
    }

    /** Runs the request and remembers its response, so a retry gets the same answer. */
    private fun proceed(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
        redisKey: String,
        fingerprint: String,
    ): Mono<Void> {
        val captured = ByteArrayOutputStream()
        val capturing =
            object : ServerWebExchangeDecorator(exchange) {
                override fun getResponse(): ServerHttpResponse =
                    object : ServerHttpResponseDecorator(exchange.response) {
                        override fun writeWith(body: Publisher<out DataBuffer>): Mono<Void> =
                            super.writeWith(
                                Flux.from(body).doOnNext { buffer ->
                                    val bytes = ByteArray(buffer.readableByteCount())
                                    buffer.toByteBuffer().get(bytes)
                                    captured.writeBytes(bytes)
                                },
                            )
                    }
            }

        // A failed attempt should not be replayed; the key is released so the caller can fix
        // the problem and try again with the same one.
        val release = guard.ask(otherwise = 0L) { redis.delete(redisKey) }.then()
        return chain
            .filter(capturing)
            .onErrorResume { failure -> release.then(Mono.error(failure)) }
            .then(
                Mono.defer {
                    val status = exchange.response.statusCode
                    if (status != null && status.is2xxSuccessful) {
                        val record = fingerprint + SEPARATOR + status.value() + SEPARATOR + captured.toString(StandardCharsets.UTF_8)
                        guard.ask(otherwise = false) { redis.opsForValue().set(redisKey, record, TTL) }.then()
                    } else {
                        release
                    }
                },
            )
    }

    private fun write(
        response: ServerHttpResponse,
        status: HttpStatus,
        body: String,
    ): Mono<Void> {
        response.statusCode = status
        if (response.headers.contentType == null) {
            response.headers.contentType = MediaType.APPLICATION_PROBLEM_JSON
        }
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body.toByteArray())))
    }

    /**
     * Who owns this key.
     *
     * The verified subject when there is one, and otherwise the address, as for the rate limiter.
     */
    private fun callerOf(exchange: ServerWebExchange): String =
        RequestContextFilter
            .of(exchange)
            ?.token
            ?.subject
            ?.toString()
            ?: addresses.of(exchange.request)

    private fun digest(body: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(body)
            .joinToString("") { byte -> "%02x".format(byte) }

    private fun ServerWebExchange.withReplayedBody(body: ByteArray): ServerWebExchange =
        object : ServerWebExchangeDecorator(this) {
            override fun getRequest() =
                object : ServerHttpRequestDecorator(delegate.request) {
                    // The body was drained to fingerprint it, so the handler downstream is
                    // handed a fresh copy rather than an already-consumed stream.
                    override fun getBody(): Flux<DataBuffer> = Flux.just(BUFFERS.wrap(body))
                }
        }

    private companion object {
        val BUFFERS = DefaultDataBufferFactory()
        val TTL: Duration = Duration.ofHours(24)

        /** After this a request nobody answered, because the gateway went down, may be tried again. */
        val LONGEST_REQUEST: Duration = Duration.ofMinutes(1)
        const val SESSIONS = "/api/auth/"
        const val SEPARATOR = " "
        const val REPLAY_HEADER = "Idempotent-Replay"
        const val FILTER_ORDER = -80

        const val KEY_REUSE_BODY =
            """{"type":"/errors/idempotency-key-reuse","title":"IDEMPOTENCY_KEY_REUSE","status":422,""" +
                """"detail":"Isti ključ je već upotrebljen sa drugačijim zahtevom"}"""

        const val IN_PROGRESS_BODY =
            """{"type":"/errors/in-progress","title":"IN_PROGRESS","status":409,""" +
                """"detail":"Isti zahtev se već obrađuje"}"""
    }
}
