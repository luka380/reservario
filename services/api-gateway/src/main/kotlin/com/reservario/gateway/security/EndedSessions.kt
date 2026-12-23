package com.reservario.gateway.security

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.platform.security.AccessToken
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Access tokens that would still verify and should no longer be believed: those of a session that
 * was signed out, and those issued before a person's password or roles changed.
 *
 * The page answers a refusal by renewing its token, so somebody whose role has changed carries on
 * with the new one, and somebody who was signed out cannot. Without Redis a token is good until it
 * expires.
 */
@Component
class EndedSessions(
    private val redis: ReactiveStringRedisTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val ended: Sinks.Many<UUID> = Sinks.many().multicast().directBestEffort()

    fun isOver(token: AccessToken): Mono<Boolean> =
        Mono
            .zip(
                redis.hasKey(sessionKey(token.sessionId)),
                redis.opsForValue().get(personKey(token.subject)).defaultIfEmpty(NEVER),
            ) { signedOut, changedAt -> signedOut || token.issuedAt.epochSecond < changedAt.toLong() }
            .onErrorResume { failure ->
                log.warn("cannot tell whether the session has ended, believing the token", failure)
                Mono.just(false)
            }

    /** Fires when everything [userId] had open ends, for whatever is still being sent to them. */
    fun of(userId: UUID): Flux<UUID> = ended.asFlux().filter { it == userId }

    fun endSession(token: AccessToken): Mono<Boolean> {
        val left = Duration.between(Instant.now(clock), token.expiresAt).plus(LEEWAY)
        if (left.isNegative) return Mono.just(true)
        return redis.opsForValue().set(sessionKey(token.sessionId), "", left).onErrorResume(::unavailable)
    }

    fun endAllOf(
        userId: UUID,
        at: Instant = Instant.now(clock),
    ): Mono<Boolean> =
        redis
            .opsForValue()
            .set(personKey(userId), at.epochSecond.toString(), LONGEST_TOKEN)
            .onErrorResume(::unavailable)
            .doOnSuccess { ended.tryEmitNext(userId) }

    @KafkaListener(topics = [TOPIC])
    fun onMessage(payload: ByteArray) {
        try {
            follow(EventEnvelope.parseFrom(payload))
        } catch (e: InvalidProtocolBufferException) {
            log.warn("discarding unreadable event of {} bytes", payload.size, e)
        }
    }

    /** On the listener's own thread, so waiting is allowed. */
    fun follow(envelope: EventEnvelope) {
        if (envelope.eventType in CHANGES) {
            endAllOf(UUID.fromString(envelope.streamId.value), Instant.ofEpochSecond(envelope.occurredAt.seconds)).block()
        }
    }

    private fun unavailable(failure: Throwable): Mono<Boolean> {
        log.warn("cannot record that a session has ended", failure)
        return Mono.just(false)
    }

    private fun sessionKey(sessionId: UUID) = "ended:session:$sessionId"

    private fun personKey(userId: UUID) = "ended:person:$userId"

    private companion object {
        const val TOPIC = "reservario.identity.events.v1"
        const val NEVER = "0"
        val CHANGES = setOf("role.assigned", "role.revoked", "password.changed")

        /** What the verifier allows a clock to be off by. */
        val LEEWAY: Duration = Duration.ofSeconds(30)

        /** Longer than any access token is good for. */
        val LONGEST_TOKEN: Duration = Duration.ofDays(1)
    }
}
