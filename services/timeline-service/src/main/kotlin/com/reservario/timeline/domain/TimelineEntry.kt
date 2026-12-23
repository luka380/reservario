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
    /** Blank for the nightly jobs, which have nobody behind them. */
    val displayName: String,
    val role: String,
)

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
    /** Null for entries from before there was one. */
    val summaryEn: String? = null,
    val payloadJson: String,
    val correlationId: UUID? = null,
    val causationId: UUID? = null,
)
