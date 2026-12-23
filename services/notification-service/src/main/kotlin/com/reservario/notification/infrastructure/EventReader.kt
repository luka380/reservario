package com.reservario.notification.infrastructure

import com.google.protobuf.InvalidProtocolBufferException
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.platform.grpc.WireValues
import com.reservario.platform.messaging.IdempotentConsumer
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** Every topic this service reads is read the same way: decode, once each, in one transaction. */
@Component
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

    fun once(
        envelope: EventEnvelope,
        consumer: String,
        action: () -> Unit,
    ) {
        transactions.executeWithoutResult {
            idempotency.once(UUID.fromString(envelope.eventId.value), consumer) { action() }
        }
    }
}

internal fun ProtoUuid.toUuidOrNull(): UUID? = WireValues.uuidOrNull(value)

internal fun ProtoUuid.toUuid(): UUID = UUID.fromString(value)
