package com.reservario.timeline.api

import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.ActorRef
import com.reservario.contracts.common.v1.PageInfo
import com.reservario.contracts.timeline.v1.GetRestaurantTimelineRequest
import com.reservario.contracts.timeline.v1.GetStreamRequest
import com.reservario.contracts.timeline.v1.SearchTimelineRequest
import com.reservario.contracts.timeline.v1.TimelinePage
import com.reservario.contracts.timeline.v1.TimelineServiceGrpcKt
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.grpc.WireValues
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.platform.security.JwtVerifier
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.timeline.domain.StreamType
import com.reservario.timeline.domain.TimelineEntry
import com.reservario.timeline.infrastructure.TimelineRepository
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID
import com.reservario.contracts.common.v1.Uuid as ProtoUuid
import com.reservario.contracts.timeline.v1.TimelineEntry as ProtoEntry

@Component
class TimelineGrpcService(
    private val repository: TimelineRepository,
    private val permissions: PermissionEvaluator,
    private val verifier: JwtVerifier,
) : TimelineServiceGrpcKt.TimelineServiceCoroutineImplBase() {
    override suspend fun getStream(request: GetStreamRequest): TimelinePage =
        mapDomainErrors {
            val streamId = requireId(request.streamId.toUuidOrNull())
            val entries =
                repository.stream(
                    streamType = streamTypeOf(request.streamType),
                    streamId = streamId,
                    limit = pageSize(request.page.size),
                    afterSeq = request.page.cursor.toLongOrNull(),
                )
            // The permission is checked against the restaurant the entries belong to: reading
            // one reservation's history is still reading that restaurant's records.
            entries.firstOrNull()?.let { permissions.require(caller(), "timeline:read", it.restaurantId) }
            page(entries)
        }

    override suspend fun getRestaurantTimeline(request: GetRestaurantTimelineRequest): TimelinePage =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller(), "timeline:read", restaurantId)
            page(
                repository.forRestaurant(
                    restaurantId = restaurantId,
                    from = if (request.hasFrom()) Instant.ofEpochSecond(request.from.seconds) else null,
                    to = if (request.hasTo()) Instant.ofEpochSecond(request.to.seconds) else null,
                    limit = pageSize(request.page.size),
                    beforeSeq = request.page.cursor.toLongOrNull(),
                ),
            )
        }

    override suspend fun search(request: SearchTimelineRequest): TimelinePage =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller(), "timeline:read", restaurantId)
            page(
                repository.search(
                    restaurantId = restaurantId,
                    actorUserId = request.actorUserId.toUuidOrNull(),
                    eventType = request.eventType.ifBlank { null },
                    text = request.text.ifBlank { null },
                    from = if (request.hasFrom()) Instant.ofEpochSecond(request.from.seconds) else null,
                    to = if (request.hasTo()) Instant.ofEpochSecond(request.to.seconds) else null,
                    limit = pageSize(request.page.size),
                ),
            )
        }

    private fun caller() = verifier.verify(CallContext.token() ?: throw DomainError.Unauthenticated("Nedostaje pristupni token"))

    private fun page(entries: List<TimelineEntry>): TimelinePage =
        TimelinePage
            .newBuilder()
            .addAllEntries(entries.map(::toProto))
            .setPage(
                PageInfo
                    .newBuilder()
                    .setTotal(entries.size)
                    .setHasMore(entries.size >= DEFAULT_PAGE)
                    .setNextCursor(
                        entries
                            .lastOrNull()
                            ?.seq
                            ?.toString()
                            .orEmpty(),
                    ).build(),
            ).build()

    private fun toProto(entry: TimelineEntry): ProtoEntry =
        ProtoEntry
            .newBuilder()
            .setSeq(entry.seq)
            .setId(uuid(entry.id))
            .setRestaurantId(uuid(entry.restaurantId))
            .setStreamType(entry.streamType.name)
            .setStreamId(uuid(entry.streamId))
            .setStreamSeq(entry.streamSeq)
            .setEventType(entry.eventType)
            .setOccurredAt(
                Timestamp
                    .newBuilder()
                    .setSeconds(entry.occurredAt.epochSecond)
                    .setNanos(entry.occurredAt.nano)
                    .build(),
            ).setActor(
                ActorRef
                    .newBuilder()
                    .apply { entry.actor.userId?.let { setUserId(uuid(it)) } }
                    .setDisplayName(entry.actor.displayName)
                    .setRole(entry.actor.role)
                    .build(),
            ).setSummary(entry.summary)
            .setPayloadJson(entry.payloadJson)
            .apply { entry.correlationId?.let { setCorrelationId(uuid(it)) } }
            .build()

    private fun streamTypeOf(raw: String): StreamType =
        runCatching { StreamType.valueOf(raw) }
            .getOrElse { throw DomainError.Invalid("streamType", "Nepoznat tip: $raw") }

    private fun pageSize(requested: Int): Int = if (requested in 1..MAX_PAGE) requested else DEFAULT_PAGE

    private fun uuid(value: UUID) = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private fun ProtoUuid.toUuidOrNull(): UUID? = WireValues.uuidOrNull(value)

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")

    private companion object {
        const val DEFAULT_PAGE = 50
        const val MAX_PAGE = 200
    }
}
