package com.reservario.platform.messaging

import org.slf4j.LoggerFactory
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * Drains the outbox to the event bus.
 *
 * Claim, publish and mark all happen inside one transaction, because the row lock taken by
 * `FOR UPDATE SKIP LOCKED` only lasts until that transaction ends.
 *
 * When the broker cannot be reached the batch stops where it is and starts again from there
 * next time, for as long as it takes: nothing is lost and nothing overtakes. Only an event the
 * broker will never accept is set aside, as FAILED, for somebody to look at.
 */
class OutboxPublisher(
    private val transactions: TransactionTemplate,
    private val repository: OutboxRepository,
    private val publisher: EventPublisher,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Returns how many records were published. */
    fun drainOnce(): Int =
        transactions.execute { _ ->
            val batch = repository.claimBatch(batchSize)
            if (batch.isEmpty()) return@execute 0

            val published = mutableListOf<UUID>()
            for (record in batch) {
                try {
                    publisher.publish(record)
                    published += record.id
                } catch (e: UnpublishableException) {
                    log.error("the broker will not take event {} ({}); setting it aside", record.id, record.eventType, e)
                    repository.markFailed(record.id, e.message ?: e.javaClass.name)
                } catch (e: Exception) {
                    log.warn("publishing event {} ({}) failed and will be tried again", record.id, record.eventType, e)
                    repository.markAttempt(record.id, e.message ?: e.javaClass.name)
                    break
                }
            }
            repository.markPublished(published)
            published.size
        }

    private companion object {
        const val DEFAULT_BATCH_SIZE = 100
    }
}
