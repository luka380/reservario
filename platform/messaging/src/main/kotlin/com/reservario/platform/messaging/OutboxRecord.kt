package com.reservario.platform.messaging

import java.time.Instant
import java.util.UUID

enum class OutboxStatus { PENDING, PUBLISHED, FAILED }

/**
 * An event waiting to reach Kafka, written in the transaction that caused it.
 *
 * Not a data class: the generated `equals` would compare the payload by reference. Two records are
 * the same when their ids are.
 */
class OutboxRecord(
    val id: UUID,
    val aggregateType: String,
    val aggregateId: UUID,
    val eventType: String,
    val topic: String,
    val partitionKey: String,
    val payload: ByteArray,
    val headers: Map<String, String> = emptyMap(),
    val status: OutboxStatus = OutboxStatus.PENDING,
    val attempts: Int = 0,
    val lastError: String? = null,
    val createdAt: Instant = Instant.EPOCH,
    val publishedAt: Instant? = null,
) {
    override fun equals(other: Any?): Boolean = other is OutboxRecord && other.id == id

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "OutboxRecord($eventType, $id, $status, attempts=$attempts)"
}
