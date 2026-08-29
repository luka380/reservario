package com.reservario.platform.messaging

import java.time.Instant
import java.util.UUID

enum class OutboxStatus { PENDING, PUBLISHED, FAILED }

/**
 * An event waiting to reach Kafka, written in the same transaction as the state change
 * that produced it.
 *
 * Not a data class: it holds a ByteArray payload, and a generated `equals` would compare
 * that by reference. Two records are the same record when they have the same id — entity
 * identity, which is what callers actually mean.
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
