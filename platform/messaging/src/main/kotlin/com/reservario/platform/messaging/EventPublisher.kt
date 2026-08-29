package com.reservario.platform.messaging

/**
 * Where a drained outbox record goes. Kafka in production, a recording double in tests.
 *
 * Kept behind an interface so the outbox mechanics can be tested exhaustively against a
 * real database without also needing a broker.
 */
fun interface EventPublisher {
    fun publish(record: OutboxRecord)
}
