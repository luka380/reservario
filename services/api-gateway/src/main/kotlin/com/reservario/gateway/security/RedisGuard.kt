package com.reservario.gateway.security

import com.reservario.platform.core.outage.Breaker
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import reactor.core.publisher.Mono
import java.time.Duration

/**
 * Every question the gateway puts to Redis, with what to do when it does not answer.
 *
 * Only the question is covered. What a request goes on to do with the answer fails in its own way,
 * and must never be run a second time because of it.
 */
@Component
class RedisGuard {
    private val log = LoggerFactory.getLogger(javaClass)
    private val breaker = Breaker()

    fun <T : Any> ask(
        otherwise: T,
        question: () -> Mono<T>,
    ): Mono<T> =
        Mono.defer {
            if (breaker.isOpen) {
                Mono.just(otherwise)
            } else {
                question().timeout(PATIENCE).onErrorResume { failure ->
                    breaker.trip()
                    log.warn("Redis does not answer, going on without it", failure)
                    Mono.just(otherwise)
                }
            }
        }

    private companion object {
        val PATIENCE: Duration = Duration.ofSeconds(1)
    }
}
