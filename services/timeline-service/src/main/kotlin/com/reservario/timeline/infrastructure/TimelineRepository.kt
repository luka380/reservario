package com.reservario.timeline.infrastructure

import com.reservario.timeline.domain.Actor
import com.reservario.timeline.domain.StreamType
import com.reservario.timeline.domain.TimelineEntry
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import tools.jackson.databind.ObjectMapper
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** What to narrow a restaurant's history to. Null leaves that part open. */
data class TimelineFilter(
    val actorUserId: UUID? = null,
    val streamType: StreamType? = null,
    val eventType: String? = null,
    val text: String? = null,
    val from: Instant? = null,
    val to: Instant? = null,
)

@Repository
class TimelineRepository(
    private val jdbc: JdbcClient,
    private val json: ObjectMapper,
) {
    /**
     * Appends an entry, numbering it within its stream.
     *
     * The stream number is derived in the insert itself rather than read and then written, so
     * two events for one reservation cannot both claim position three. If they race, the
     * unique constraint rejects one and the retry picks up the next number.
     */
    fun append(entry: TimelineEntry): Boolean {
        repeat(MAX_ATTEMPTS) {
            try {
                val inserted =
                    jdbc
                        .sql(
                            """
                            INSERT INTO timeline_event (id, restaurant_id, stream_type, stream_id, stream_seq,
                                                        event_type, occurred_at, actor_user_id, actor_snapshot,
                                                        summary, summary_en, payload, correlation_id, causation_id)
                            SELECT :id, :restaurant, :streamType, :streamId,
                                   coalesce(max(stream_seq), 0) + 1,
                                   :eventType, :occurredAt, :actorId, CAST(:actor AS jsonb),
                                   :summary, :summaryEn, CAST(:payload AS jsonb), :correlation, :causation
                            FROM timeline_event
                            WHERE stream_type = :streamType AND stream_id = :streamId
                            ON CONFLICT (id) DO NOTHING
                            """.trimIndent(),
                        ).param("id", entry.id)
                        .param("restaurant", entry.restaurantId)
                        .param("streamType", entry.streamType.name)
                        .param("streamId", entry.streamId)
                        .param("eventType", entry.eventType)
                        .param("occurredAt", Timestamp.from(entry.occurredAt))
                        .param("actorId", entry.actor.userId)
                        .param("actor", actorJson(entry.actor))
                        .param("summary", entry.summary)
                        .param("summaryEn", entry.summaryEn)
                        .param("payload", entry.payloadJson)
                        .param("correlation", entry.correlationId)
                        .param("causation", entry.causationId)
                        .update()
                return inserted > 0
            } catch (race: DuplicateKeyException) {
                // Another entry took that position in this stream; the next attempt takes the
                // one after it.
                if (it == MAX_ATTEMPTS - 1) throw race
            }
        }
        return false
    }

    fun stream(
        streamType: StreamType,
        streamId: UUID,
        limit: Int,
        afterSeq: Long?,
    ): List<TimelineEntry> =
        jdbc
            .sql(
                """
                SELECT * FROM timeline_event
                WHERE stream_type = :streamType AND stream_id = :streamId
                  AND (CAST(:afterSeq AS bigint) IS NULL OR seq > CAST(:afterSeq AS bigint))
                ORDER BY stream_seq
                LIMIT :limit
                """.trimIndent(),
            ).param("streamType", streamType.name)
            .param("streamId", streamId)
            .param("afterSeq", afterSeq)
            .param("limit", limit)
            .query(::map)
            .list()

    /** A restaurant's history, newest first, narrowed by whatever [filter] says. */
    fun search(
        restaurantId: UUID,
        filter: TimelineFilter,
        limit: Int,
        beforeSeq: Long?,
    ): List<TimelineEntry> =
        jdbc
            .sql(
                """
                SELECT * FROM timeline_event
                WHERE restaurant_id = :restaurant
                  AND (CAST(:actor AS uuid) IS NULL OR actor_user_id = CAST(:actor AS uuid))
                  AND (CAST(:streamType AS text) IS NULL OR stream_type = CAST(:streamType AS text))
                  AND (CAST(:eventType AS text) IS NULL OR event_type = CAST(:eventType AS text))
                  AND (CAST(:text AS text) IS NULL OR position(lower(CAST(:text AS text)) IN lower(summary || ' ' || coalesce(summary_en, ''))) > 0)
                  AND (CAST(:from AS timestamptz) IS NULL OR occurred_at >= CAST(:from AS timestamptz))
                  AND (CAST(:to AS timestamptz) IS NULL OR occurred_at < CAST(:to AS timestamptz))
                  AND (CAST(:beforeSeq AS bigint) IS NULL OR seq < CAST(:beforeSeq AS bigint))
                ORDER BY seq DESC
                LIMIT :limit
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("actor", filter.actorUserId)
            .param("streamType", filter.streamType?.name)
            .param("eventType", filter.eventType)
            .param("text", filter.text)
            .param("from", filter.from?.let(Timestamp::from))
            .param("to", filter.to?.let(Timestamp::from))
            .param("beforeSeq", beforeSeq)
            .param("limit", limit)
            .query(::map)
            .list()

    private fun actorJson(actor: Actor): String =
        json.writeValueAsString(
            mapOf(
                "userId" to actor.userId?.toString(),
                "displayName" to actor.displayName,
                "role" to actor.role,
            ),
        )

    @Suppress("UNUSED_PARAMETER")
    private fun map(
        rs: ResultSet,
        rowNum: Int,
    ) = TimelineEntry(
        seq = rs.getLong("seq"),
        id = rs.getObject("id", UUID::class.java),
        restaurantId = rs.getObject("restaurant_id", UUID::class.java),
        streamType = StreamType.valueOf(rs.getString("stream_type")),
        streamId = rs.getObject("stream_id", UUID::class.java),
        streamSeq = rs.getInt("stream_seq"),
        eventType = rs.getString("event_type"),
        occurredAt = rs.getTimestamp("occurred_at").toInstant(),
        actor =
            Actor(
                userId = rs.getObject("actor_user_id", UUID::class.java),
                displayName = readActorField(rs.getString("actor_snapshot"), "displayName"),
                role = readActorField(rs.getString("actor_snapshot"), "role"),
            ),
        summary = rs.getString("summary"),
        summaryEn = rs.getString("summary_en"),
        payloadJson = rs.getString("payload"),
        correlationId = rs.getObject("correlation_id", UUID::class.java),
        causationId = rs.getObject("causation_id", UUID::class.java),
    )

    private fun readActorField(
        raw: String?,
        field: String,
    ): String =
        raw
            ?.let { runCatching { json.readTree(it).path(field).asString("") }.getOrDefault("") }
            .orEmpty()

    private companion object {
        const val MAX_ATTEMPTS = 3
    }
}
