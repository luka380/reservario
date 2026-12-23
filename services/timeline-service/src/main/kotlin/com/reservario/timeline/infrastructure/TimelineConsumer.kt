package com.reservario.timeline.infrastructure

import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.util.JsonFormat
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.timeline.domain.Actor
import com.reservario.timeline.domain.EventNarrator
import com.reservario.timeline.domain.StreamType
import com.reservario.timeline.domain.TimelineEntry
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

/**
 * Records everything, from every service.
 *
 * This is the only consumer that subscribes to all four topics, because the timeline is the
 * one place where the whole evening is in order. An event whose type this build has no
 * wording for is still written down with a plain summary and its full payload — losing
 * history because the renderer has not caught up would defeat the purpose.
 */
@Component
class TimelineConsumer(
    private val repository: TimelineRepository,
    private val idempotency: IdempotentConsumer,
    private val transactions: TransactionTemplate,
    private val json: ObjectMapper,
    private val printer: JsonFormat.Printer,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        topics = [IDENTITY_TOPIC, RESTAURANT_TOPIC, RESERVATION_TOPIC, ORDERING_TOPIC],
        groupId = "timeline-service",
        containerFactory = "protobufListenerContainerFactory",
    )
    fun onMessage(payload: ByteArray) {
        val envelope =
            try {
                EventEnvelope.parseFrom(payload)
            } catch (e: InvalidProtocolBufferException) {
                // A message that is not an envelope cannot become history; recording that it
                // arrived is more useful than dying on it.
                log.error("discarding unreadable event of {} bytes", payload.size, e)
                return
            }
        record(envelope)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun record(envelope: EventEnvelope) {
        val eventId = UUID.fromString(envelope.eventId.value)
        transactions.execute {
            idempotency.once(eventId, TIMELINE_GROUP) { append(envelope) }
        }
    }

    private fun append(envelope: EventEnvelope) {
        val payloadJson = renderPayload(envelope)
        val payloadNode = runCatching { json.readTree(payloadJson) }.getOrElse { json.createObjectNode() }
        val actor =
            Actor(
                userId =
                    envelope.actor.userId.value
                        .takeIf(String::isNotBlank)
                        ?.let(UUID::fromString),
                displayName = envelope.actor.displayName,
                role = envelope.actor.role,
            )

        val sentence = EventNarrator.summarise(envelope.eventType, actor, payloadNode)

        repository.append(
            TimelineEntry(
                id = UUID.fromString(envelope.eventId.value),
                restaurantId = restaurantOf(envelope),
                streamType = streamTypeOf(envelope.eventType),
                streamId = UUID.fromString(envelope.streamId.value),
                eventType = envelope.eventType,
                occurredAt =
                    Instant.ofEpochSecond(envelope.occurredAt.seconds, envelope.occurredAt.nanos.toLong()),
                actor = actor,
                summary = sentence.serbian,
                summaryEn = sentence.english,
                payloadJson = payloadJson,
                correlationId =
                    envelope.correlationId.value
                        .takeIf(String::isNotBlank)
                        ?.let(UUID::fromString),
                causationId =
                    envelope.causationId.value
                        .takeIf(String::isNotBlank)
                        ?.let(UUID::fromString),
            ),
        )
    }

    /**
     * The event's own payload, as JSON.
     *
     * Stored rather than referenced: the labels, names and prices inside it are the reason a
     * two-year-old entry still reads correctly after the table has been retired.
     */
    private fun renderPayload(envelope: EventEnvelope): String =
        runCatching { printer.print(envelope.payload) }
            .getOrElse {
                log.debug("no descriptor for {}; storing the type only", envelope.payload.typeUrl)
                json.writeValueAsString(mapOf("@type" to envelope.payload.typeUrl))
            }

    private fun restaurantOf(envelope: EventEnvelope): UUID =
        envelope.restaurantId.value
            .takeIf(String::isNotBlank)
            ?.let(UUID::fromString)
            // Identity events are not about a restaurant; they still belong on the platform's
            // record, filed under a fixed id rather than dropped.
            ?: PLATFORM_STREAM

    /** Which stream an event belongs to, by the prefix of its type. */
    private fun streamTypeOf(eventType: String): StreamType =
        STREAM_PREFIXES.firstOrNull { (prefix, _) -> eventType.startsWith(prefix) }?.second ?: StreamType.RESTAURANT

    companion object {
        const val IDENTITY_TOPIC = "reservario.identity.events.v1"
        const val RESTAURANT_TOPIC = "reservario.restaurant.events.v1"
        const val RESERVATION_TOPIC = "reservario.reservation.events.v1"
        const val ORDERING_TOPIC = "reservario.ordering.events.v1"
        const val TIMELINE_GROUP = "timeline"

        /** Events with no restaurant of their own are filed here. */
        val PLATFORM_STREAM: UUID = UUID.fromString("00000000-0000-0000-0000-000000000000")

        /** Longest prefixes first, so 'table.divided' is a reservation and 'table.retired' is not. */
        private val STREAM_PREFIXES: List<Pair<String, StreamType>> =
            listOf(
                "table.divided" to StreamType.RESERVATION,
                "table.blocked" to StreamType.TABLE,
                "table.unblocked" to StreamType.TABLE,
                "reservation." to StreamType.RESERVATION,
                "tables." to StreamType.RESERVATION,
                "guest." to StreamType.RESERVATION,
                "table." to StreamType.TABLE,
                "combination." to StreamType.TABLE,
                "area." to StreamType.TABLE,
                "businessday." to StreamType.SCHEDULE,
                "schedule." to StreamType.SCHEDULE,
                "turntimes." to StreamType.SCHEDULE,
                "session." to StreamType.SESSION,
                // One table's evening is one story: what it ordered, what came off, what it paid.
                "order." to StreamType.SESSION,
                "bill." to StreamType.SESSION,
                "discount." to StreamType.SESSION,
                "payment." to StreamType.SESSION,
                "receipt." to StreamType.SESSION,
                "shift." to StreamType.SHIFT,
                "assignment." to StreamType.SHIFT,
                "user." to StreamType.USER,
                "role." to StreamType.USER,
                "password." to StreamType.USER,
                "email." to StreamType.USER,
                "staff." to StreamType.SHIFT,
            )
    }
}
