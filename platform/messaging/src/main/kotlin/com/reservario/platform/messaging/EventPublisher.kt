package com.reservario.platform.messaging

/** Where a drained outbox record goes: Kafka, or in a test wherever the test wants to look. */
fun interface EventPublisher {
    fun publish(record: OutboxRecord)
}

/** The broker will never accept this one, so there is no point in trying it again. */
class UnpublishableException(
    message: String,
    cause: Throwable?,
) : RuntimeException(message, cause)
