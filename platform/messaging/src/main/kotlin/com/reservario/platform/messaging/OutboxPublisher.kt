package com.reservario.platform.messaging

import org.slf4j.LoggerFactory
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * Drains the outbox to the event bus.
 *
 * Claim, publish and mark all happen inside one transaction, because the row lock taken by
 * `FOR UPDATE SKIP LOCKED` only lasts until that transaction ends. A publish failure is a
 * broker problem, not a database one, so the transaction stays usable and the attempt
 * counter is still recorded.
 */
class OutboxPublisher(
    private val transactions: TransactionTemplate,
    private val repository: OutboxRepository,
    private val publisher: EventPublisher,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Returns how many records were published. */
    fun drainOnce(): Int =
        transactions.execute { _ ->
            val batch = repository.claimBatch(batchSize)
            if (batch.isEmpty()) return@execute 0

            val published = mutableListOf<UUID>()
            batch.forEach { record ->
                try {
                    publisher.publish(record)
                    published += record.id
                } catch (e: Exception) {
                    log.warn("outbox publish failed for {} ({})", record.id, record.eventType, e)
                    repository.markAttemptFailed(record.id, e.message ?: e.javaClass.name, maxAttempts)
                }
            }
            repository.markPublished(published)
            published.size
        } ?: 0

    private companion object {
        const val DEFAULT_BATCH_SIZE = 100
        const val DEFAULT_MAX_ATTEMPTS = 5
    }
}
