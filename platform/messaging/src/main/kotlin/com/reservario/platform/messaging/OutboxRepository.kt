package com.reservario.platform.messaging

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.sql.ResultSet
import java.util.UUID

class OutboxRepository(
    private val jdbc: JdbcClient,
    private val json: ObjectMapper = ObjectMapper(),
) {
    /**
     * Records an event for publication.
     *
     * MANDATORY on purpose: this must ride along with the caller's transaction. Calling it
     * without one is a dual write, and failing loudly at the call site is far better than
     * discovering months later that some events were silently lost on rollback.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun stash(record: OutboxRecord) {
        // Checked explicitly as well as declared: the guarantee must not depend on Spring's
        // proxying being wired correctly in every service that ever calls this.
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

    /** Increments the attempt counter, and gives up once [maxAttempts] is reached. */
    fun markAttemptFailed(
        id: UUID,
        error: String,
        maxAttempts: Int,
    ) {
        jdbc
            .sql(
                """
                UPDATE outbox_event
                SET attempts = attempts + 1,
                    last_error = :error,
                    status = CASE WHEN attempts + 1 >= :maxAttempts THEN 'FAILED' ELSE 'PENDING' END
                WHERE id = :id
                """.trimIndent(),
            ).param("id", id)
            .param("error", error.take(MAX_ERROR_LENGTH))
            .param("maxAttempts", maxAttempts)
            .update()
    }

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

    /** Puts records that exhausted their retries back in the queue, for an operator to trigger. */
    fun requeueFailed(): Int =
        jdbc
            .sql("UPDATE outbox_event SET status = 'PENDING', attempts = 0 WHERE status = 'FAILED'")
            .update()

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
