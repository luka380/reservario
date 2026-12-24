package com.reservario.gateway.events

import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.admin.AdminClientConfig
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.kafka.core.KafkaAdmin
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import java.util.concurrent.TimeUnit

/**
 * Whether what happens in a restaurant still reaches the gateway.
 *
 * A consumer whose broker has gone hears nothing, just as on a quiet evening, so the broker is
 * asked. The screens are told, or they would go on saying that they are live.
 */
@Component
class FeedHealth(
    kafka: KafkaAdmin,
) : DisposableBean {
    private val log = LoggerFactory.getLogger(javaClass)
    private val states: Sinks.Many<Boolean> = Sinks.many().replay().latestOrDefault(true)
    private val admin by lazy {
        AdminClient.create(
            kafka.configurationProperties +
                mapOf(
                    AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG to PATIENCE_MS,
                    AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG to PATIENCE_MS,
                ),
        )
    }

    @Volatile
    private var up = true

    /** Nothing while all is well, then every time that changes. */
    fun changes(): Flux<Boolean> = states.asFlux().distinctUntilChanged().skipWhile { it }

    @Scheduled(initialDelayString = "\${reservario.feed.check-ms:5000}", fixedDelayString = "\${reservario.feed.check-ms:5000}")
    fun check() {
        val answered =
            runCatching {
                admin
                    .describeCluster()
                    .nodes()
                    .get(PATIENCE_MS.toLong(), TimeUnit.MILLISECONDS)
                    .isNotEmpty()
            }.getOrDefault(false)
        if (answered == up) return
        up = answered
        if (answered) log.info("Kafka is back, the screens are live again") else log.warn("Kafka does not answer, the screens are not live")
        states.tryEmitNext(answered)
    }

    override fun destroy() = admin.close()

    private companion object {
        const val PATIENCE_MS = 3_000
    }
}
