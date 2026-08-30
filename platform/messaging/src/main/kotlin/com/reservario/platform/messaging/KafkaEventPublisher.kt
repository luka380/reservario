package com.reservario.platform.messaging

import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.header.internals.RecordHeader
import org.springframework.kafka.core.KafkaTemplate
import java.nio.charset.StandardCharsets

/**
 * Sends drained outbox records to Kafka.
 *
 * Sends are awaited rather than fired and forgotten: the publisher marks a record published
 * only once the broker has acknowledged it, so a failed send leaves the record pending and
 * the next drain retries it.
 */
class KafkaEventPublisher(
    private val kafka: KafkaTemplate<String, ByteArray>,
) : EventPublisher {
    override fun publish(record: OutboxRecord) {
        val message =
            ProducerRecord(record.topic, record.partitionKey, record.payload).apply {
                headers().add(RecordHeader("event-type", record.eventType.toByteArray(StandardCharsets.UTF_8)))
                record.headers.forEach { (key, value) ->
                    headers().add(RecordHeader(key, value.toByteArray(StandardCharsets.UTF_8)))
                }
            }
        kafka.send(message).get()
    }
}
