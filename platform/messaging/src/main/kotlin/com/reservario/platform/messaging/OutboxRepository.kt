package com.reservario.platform.messaging

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.support.TransactionSynchronizationManager
import tools.jackson.databind.ObjectMapper
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

class OutboxRepository(
    private val jdbc: JdbcClient,
    private val json: ObjectMapper = ObjectMapper(),
) {
    /**
     * Records an event for publication. Must run inside the caller's transaction.
     *
     * Enforced by an explicit check rather than `@Transactional(MANDATORY)`: the annotation
     * would only work through a Spring proxy, which needs this class to be open and the
     * caller to go through the container. The check works everywhere — in a unit test, in a
     * plain constructor call, in a service that forgot to annotate something — and calling
     * this outside a transaction is a dual write, where the event is lost on rollback.
     */
    fun stash(record: OutboxRecord) {
        check(TransactionSynchronizationManager.isActualTransactionActive()) {
            "OutboxRepository.stash must run inside the caller's transaction — " +
                "publishing outside one is a dual write and the event can be lost on rollback"
        }
        jdbc
            .sql(
                """
                INSERT INTO outbox_event (id, aggregate_type, aggregate_id, event_type, topic,
                                          partition_key, payload, headers)
                VALUES (:id, :aggregateType, :aggregateId, :eventType, :topic,
                        :partitionKey, :payload, :headers::jsonb)
                """.trimIndent(),
            ).param("id", record.id)
            .param("aggregateType", record.aggregateType)
            .param("aggregateId", record.aggregateId)
            .param("eventType", record.eventType)
            .param("topic", record.topic)
            .param("partitionKey", record.partitionKey)
            .param("payload", record.payload)
            .param("headers", json.writeValueAsString(record.headers))
            .update()
    }

    /**
     * Takes ownership of up to [limit] pending records for the duration of the caller's
     * transaction.
     *
     * SKIP LOCKED is what lets several publishers drain the same table at once: a row another
     * instance already holds is passed over instead of blocking behind it.
     */
    fun claimBatch(limit: Int): List<OutboxRecord> =
        jdbc
            .sql(
                """
                SELECT * FROM outbox_event
                WHERE status = 'PENDING'
                ORDER BY created_at, id
                FOR UPDATE SKIP LOCKED
                LIMIT :limit
                """.trimIndent(),
            ).param("limit", limit)
            .query(::mapRow)
            .list()

    fun markPublished(ids: Collection<UUID>) {
        if (ids.isEmpty()) return
        jdbc
            .sql("UPDATE outbox_event SET status = 'PUBLISHED', published_at = now() WHERE id = ANY(:ids)")
            .param("ids", ids.toTypedArray())
            .update()
    }

    /** Notes that it was tried, and leaves it to be tried again. */
    fun markAttempt(
        id: UUID,
        error: String,
    ) = noteFailure(id, error, OutboxStatus.PENDING)

    /** Sets it aside for good, with the reason. */
    fun markFailed(
        id: UUID,
        error: String,
    ) = noteFailure(id, error, OutboxStatus.FAILED)

    private fun noteFailure(
        id: UUID,
        error: String,
        status: OutboxStatus,
    ) {
        jdbc
            .sql("UPDATE outbox_event SET attempts = attempts + 1, last_error = :error, status = :status WHERE id = :id")
            .param("id", id)
            .param("error", error.take(MAX_ERROR_LENGTH))
            .param("status", status.name)
            .update()
    }

    /** What the broker has had for a while is of no more use here. */
    fun deletePublishedBefore(moment: Instant): Int =
        jdbc
            .sql("DELETE FROM outbox_event WHERE status = 'PUBLISHED' AND published_at < :moment")
            .param("moment", Timestamp.from(moment))
            .update()

    fun findById(id: UUID): OutboxRecord? =
        jdbc
            .sql("SELECT * FROM outbox_event WHERE id = :id")
            .param("id", id)
            .query(::mapRow)
            .optional()
            .orElse(null)

    fun countByStatus(status: OutboxStatus): Int =
        jdbc
            .sql("SELECT count(*) FROM outbox_event WHERE status = :status")
            .param("status", status.name)
            .query(Int::class.java)
            .single()

    @Suppress("UNUSED_PARAMETER")
    private fun mapRow(
        rs: ResultSet,
        rowNum: Int,
    ): OutboxRecord =
        OutboxRecord(
            id = rs.getObject("id", UUID::class.java),
            aggregateType = rs.getString("aggregate_type"),
            aggregateId = rs.getObject("aggregate_id", UUID::class.java),
            eventType = rs.getString("event_type"),
            topic = rs.getString("topic"),
            partitionKey = rs.getString("partition_key"),
            payload = rs.getBytes("payload"),
            headers = readHeaders(rs.getString("headers")),
            status = OutboxStatus.valueOf(rs.getString("status")),
            attempts = rs.getInt("attempts"),
            lastError = rs.getString("last_error"),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            publishedAt = rs.getTimestamp("published_at")?.toInstant(),
        )

    private fun readHeaders(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        @Suppress("UNCHECKED_CAST")
        return json.readValue(raw, Map::class.java) as Map<String, String>
    }

    private companion object {
        const val MAX_ERROR_LENGTH = 2000
    }
}
