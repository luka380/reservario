package com.reservario.timeline.domain

import java.time.Instant
import java.util.UUID

enum class StreamType {
    RESERVATION,
    TABLE,
    SCHEDULE,
    ORDER,
    SESSION,
    SHIFT,
    RESTAURANT,
    USER,
}

data class Actor(
    val userId: UUID?,
    val displayName: String,
    val role: String,
) {
    /** "Sistem" covers the nightly jobs, which have nobody behind them. */
    fun label(): String = displayName.ifBlank { "Sistem" }
}

data class TimelineEntry(
    val seq: Long = 0,
    val id: UUID,
    val restaurantId: UUID,
    val streamType: StreamType,
    val streamId: UUID,
    val streamSeq: Int = 0,
    val eventType: String,
    val occurredAt: Instant,
    val actor: Actor,
    val summary: String,
    val payloadJson: String,
    val correlationId: UUID? = null,
    val causationId: UUID? = null,
)
