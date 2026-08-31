package com.reservario.gateway.security

import org.reactivestreams.Publisher
import org.slf4j.LoggerFactory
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
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration

/**
 * Makes a repeated create harmless.
 *
 * A guest whose phone loses signal at the wrong moment will press the button again, and a
 * mobile client will retry on its own. Both must produce one reservation, so the first
 * response is remembered against the caller's key and replayed.
 *
 * The same key with a *different* body is refused rather than served the old answer: that is
 * a client bug, and quietly returning yesterday's booking for today's request would hide it.
 */
@Component
class IdempotencyFilter(
    private val redis: ReactiveStringRedisTemplate,
) : WebFilter,
    Ordered {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun getOrder(): Int = FILTER_ORDER

    override fun filter(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
    ): Mono<Void> {
        if (exchange.request.method != HttpMethod.POST) return chain.filter(exchange)
        val key = exchange.request.headers.getFirst(RequestContextFilter.IDEMPOTENCY_HEADER)
        if (key.isNullOrBlank()) return chain.filter(exchange)

        return DataBufferUtils
            .join(exchange.request.body)
            .map { buffer ->
                val bytes = ByteArray(buffer.readableByteCount())
                buffer.read(bytes)
                DataBufferUtils.release(buffer)
                bytes
            }.defaultIfEmpty(ByteArray(0))
            .flatMap { body -> handle(exchange, chain, key, body) }
    }

    private fun handle(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
        key: String,
        body: ByteArray,
    ): Mono<Void> {
        val fingerprint = digest(body)
        val redisKey = "idem:$key"
        val replayed = exchange.withReplayedBody(body)

        return redis
            .opsForValue()
            .get(redisKey)
            .flatMap { stored -> replayOrReject(exchange, stored, fingerprint) }
            .switchIfEmpty(
                Mono.defer {
                    redis
                        .opsForValue()
                        .setIfAbsent(redisKey, fingerprint + SEPARATOR, TTL)
                        .flatMap { proceed(replayed, chain, redisKey, fingerprint) }
                },
            ).onErrorResume { failure ->
                // Losing idempotency is bad; losing the ability to book is worse.
                log.warn("idempotency store unavailable, processing without replay protection", failure)
                chain.filter(replayed)
            }
    }

    private fun replayOrReject(
        exchange: ServerWebExchange,
        stored: String,
        fingerprint: String,
    ): Mono<Void> {
        if (stored.substringBefore(SEPARATOR) != fingerprint) {
            return write(exchange.response, HttpStatus.UNPROCESSABLE_ENTITY, KEY_REUSE_BODY)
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
        val captured = StringBuilder()
        val capturing =
            object : ServerWebExchangeDecorator(exchange) {
                override fun getResponse(): ServerHttpResponse =
                    object : ServerHttpResponseDecorator(exchange.response) {
                        override fun writeWith(body: Publisher<out DataBuffer>): Mono<Void> =
                            super.writeWith(
                                Flux.from(body).doOnNext { buffer ->
                                    captured.append(buffer.toString(StandardCharsets.UTF_8))
                                },
                            )
                    }
            }

        return chain.filter(capturing).then(
            Mono.defer {
                val status = exchange.response.statusCode
                if (status != null && status.is2xxSuccessful) {
                    val record = fingerprint + SEPARATOR + status.value() + SEPARATOR + captured
                    redis.opsForValue().set(redisKey, record, TTL).then()
                } else {
                    // A failed attempt should not be replayed; release the key so the caller
                    // can fix the problem and try again with the same one.
                    redis.delete(redisKey).then()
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
        const val SEPARATOR = " "
        const val REPLAY_HEADER = "Idempotent-Replay"
        const val FILTER_ORDER = -80

        const val KEY_REUSE_BODY =
            """{"type":"/errors/idempotency-key-reuse","title":"IDEMPOTENCY_KEY_REUSE","status":422,""" +
                """"detail":"Isti kljuc je vec upotrebljen sa drugacijim zahtevom"}"""

        const val IN_PROGRESS_BODY =
            """{"type":"/errors/in-progress","title":"IN_PROGRESS","status":409,""" +
                """"detail":"Isti zahtev se vec obradjuje"}"""
    }
}
