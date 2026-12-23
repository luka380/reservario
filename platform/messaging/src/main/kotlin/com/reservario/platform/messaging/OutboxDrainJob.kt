package com.reservario.platform.messaging

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Drains the outbox on a short interval.
 *
 * Half a second is deliberately unremarkable: projections do not need to be faster, and a
 * tighter loop would mostly generate empty queries. Several instances can run this at once
 * because the publisher claims rows with SKIP LOCKED.
 */
class OutboxDrainJob(
    private val publisher: OutboxPublisher,
    private val repository: OutboxRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${reservario.outbox.drain-interval-ms:500}")
    fun drain() {
        runCatching { publisher.drainOnce() }
            .onSuccess { if (it > 0) log.debug("published {} outbox record(s)", it) }
            .onFailure { log.error("outbox drain failed", it) }
    }

    /** Kafka and the timeline have these by now, and the table would only grow. */
    @Scheduled(initialDelay = 1, fixedDelay = 24, timeUnit = TimeUnit.HOURS)
    fun tidy() {
        val removed = repository.deletePublishedBefore(Instant.now().minus(KEEP))
        if (removed > 0) log.info("removed {} published outbox record(s)", removed)
    }

    private companion object {
        val KEEP: Duration = Duration.ofDays(7)
    }
}
