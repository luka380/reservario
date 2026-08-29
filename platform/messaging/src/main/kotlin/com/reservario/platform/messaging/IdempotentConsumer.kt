package com.reservario.platform.messaging

import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID

/**
 * Makes at-least-once delivery safe.
 *
 * The claim and the handler run in the caller's transaction, so a handler that throws also
 * rolls back its claim and the event is retried rather than silently swallowed.
 */
class IdempotentConsumer(
    private val jdbc: JdbcClient,
) {
    /** Runs [handler] only the first time [eventId] is seen. Returns true when it ran. */
    fun once(
        eventId: UUID,
        topic: String,
        handler: () -> Unit,
    ): Boolean {
        val claimed =
            jdbc
                .sql("INSERT INTO processed_event (event_id, topic) VALUES (:id, :topic) ON CONFLICT DO NOTHING")
                .param("id", eventId)
                .param("topic", topic)
                .update()
        if (claimed == 0) return false
        handler()
        return true
    }
}
