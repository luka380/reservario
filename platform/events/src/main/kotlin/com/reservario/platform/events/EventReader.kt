package com.reservario.platform.events

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.platform.messaging.IdempotentConsumer
import org.slf4j.LoggerFactory
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/** Every topic is read the same way: decode, then once each, in one transaction with what it changes. */
class EventReader(
    private val idempotency: IdempotentConsumer,
    private val transactions: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Null, and a line in the log, for bytes that are not an event: retrying would not change them. */
    fun decode(payload: ByteArray): EventEnvelope? =
        try {
            EventEnvelope.parseFrom(payload)
        } catch (e: InvalidProtocolBufferException) {
            log.error("discarding unreadable event of {} bytes", payload.size, e)
            null
        }

    /** Runs [action] unless this event has been handled before. Returns whether it ran. */
    fun once(
        envelope: EventEnvelope,
        topic: String,
        action: () -> Unit,
    ): Boolean = transactions.execute { idempotency.once(UUID.fromString(envelope.eventId.value), topic, action) }
}
