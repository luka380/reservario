package com.reservario.timeline

import com.google.protobuf.Message
import com.google.protobuf.Timestamp
import com.google.protobuf.TypeRegistry
import com.google.protobuf.util.JsonFormat
import com.reservario.contracts.common.v1.ActorRef
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.common.v1.PageRequest
import com.reservario.contracts.reservation.v1.Reservation
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.contracts.restaurant.v1.TableRetired
import com.reservario.contracts.timeline.v1.GetStreamRequest
import com.reservario.contracts.timeline.v1.SearchTimelineRequest
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.events.EventReader
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.platform.security.JwtVerifier
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.platform.testing.Containers
import com.reservario.platform.testing.TestTokens
import com.reservario.timeline.api.TimelineGrpcService
import com.reservario.timeline.domain.StreamType
import com.reservario.timeline.infrastructure.TimelineConsumer
import com.reservario.timeline.infrastructure.TimelineFilter
import com.reservario.timeline.infrastructure.TimelineRepository
import io.grpc.Context
import io.grpc.Status
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

@Tag("integration")
class TimelineIT {
    private val dataSource = Containers.migrated("timeline_it", "classpath:db/shared", "classpath:db/migration")
    private val jdbc = JdbcClient.create(dataSource)
    private val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    private val json = ObjectMapper()
    private val printer =
        JsonFormat
            .printer()
            .usingTypeRegistry(
                TypeRegistry
                    .newBuilder()
                    .add(ReservationChanged.getDescriptor())
                    .add(TableRetired.getDescriptor())
                    .build(),
            ).omittingInsignificantWhitespace()

    private val repository = TimelineRepository(jdbc, json)
    private val consumer = TimelineConsumer(repository, EventReader(IdempotentConsumer(jdbc), transactions), json, printer)

    private val restaurantId = UUID.randomUUID()
    private val reservationId = UUID.randomUUID()

    @BeforeEach
    fun clean() {
        // The table refuses TRUNCATE, which is the point; tests get their own schema instead.
        jdbc.sql("TRUNCATE processed_event").update()
    }

    private fun protoUuid(id: UUID) = ProtoUuid.newBuilder().setValue(id.toString()).build()

    private fun envelope(
        type: String,
        payload: Message,
        streamId: UUID = reservationId,
        actorName: String = "Marko Petrović",
        occurredAt: Instant = Instant.now(),
    ) = EventEnvelope
        .newBuilder()
        .setEventId(protoUuid(Uuid7.generate()))
        .setEventType(type)
        .setRestaurantId(protoUuid(restaurantId))
        .setStreamId(protoUuid(streamId))
        .setOccurredAt(Timestamp.newBuilder().setSeconds(occurredAt.epochSecond).build())
        .setActor(
            ActorRef
                .newBuilder()
                .setDisplayName(actorName)
                .setRole("HOST")
                .build(),
        ).setPayload(ProtoAny.pack(payload))
        .build()

    private fun reservationEvent(
        change: String,
        code: String = "RSV-8F3K2",
        tables: List<String> = listOf("T12"),
        party: Int = 4,
    ) = envelope(
        "reservation.$change",
        ReservationChanged
            .newBuilder()
            .setRestaurantId(protoUuid(restaurantId))
            .setChange(change)
            .setReservation(
                Reservation
                    .newBuilder()
                    .setId(protoUuid(reservationId))
                    .setCode(code)
                    .setContactName("Ana Jovanović")
                    .setPartySize(party)
                    .addAllTableLabels(tables)
                    .build(),
            ).build(),
    )

    // ---- immutability ------------------------------------------------------

    @Test
    fun `an entry cannot be updated`() {
        consumer.record(reservationEvent("confirmed"))

        val failure =
            assertFailsWith<DataAccessException> {
                jdbc.sql("UPDATE timeline_event SET summary = 'izmenjeno'").update()
            }

        assertTrue(failure.message.orEmpty().contains("append-only"))
    }

    @Test
    fun `an entry cannot be deleted`() {
        consumer.record(reservationEvent("confirmed"))

        val failure = assertFailsWith<DataAccessException> { jdbc.sql("DELETE FROM timeline_event").update() }

        assertTrue(failure.message.orEmpty().contains("append-only"))
    }

    @Test
    fun `the table cannot be truncated`() {
        consumer.record(reservationEvent("confirmed"))

        assertFailsWith<DataAccessException> { jdbc.sql("TRUNCATE timeline_event").update() }
    }

    // ---- recording ---------------------------------------------------------

    @Test
    fun `an event becomes a readable line`() {
        consumer.record(reservationEvent("confirmed"))

        val entry = repository.stream(StreamType.RESERVATION, reservationId, 10, null).single()
        assertEquals(
            "Marko Petrović: potvrđena rezervacija RSV-8F3K2 — Ana Jovanović, 4 osobe, T12",
            entry.summary,
        )
        assertEquals("Marko Petrović", entry.actor.displayName)
    }

    @Test
    fun `redelivering an event records it once`() {
        val event = reservationEvent("confirmed")

        consumer.record(event)
        consumer.record(event)
        consumer.record(event)

        assertEquals(1, repository.stream(StreamType.RESERVATION, reservationId, 10, null).size)
    }

    @Test
    fun `events in one stream are numbered in order`() {
        consumer.record(reservationEvent("confirmed"))
        consumer.record(reservationEvent("seated"))
        consumer.record(reservationEvent("completed"))

        val entries = repository.stream(StreamType.RESERVATION, reservationId, 10, null)

        assertEquals(listOf(1, 2, 3), entries.map { it.streamSeq })
        assertEquals(
            listOf("reservation.confirmed", "reservation.seated", "reservation.completed"),
            entries.map { it.eventType },
        )
    }

    @Test
    fun `two reservations are numbered independently`() {
        val other = UUID.randomUUID()
        consumer.record(reservationEvent("confirmed"))
        consumer.record(
            envelope(
                "reservation.confirmed",
                ReservationChanged
                    .newBuilder()
                    .setRestaurantId(protoUuid(restaurantId))
                    .setReservation(
                        Reservation
                            .newBuilder()
                            .setId(protoUuid(other))
                            .setCode("RSV-OTHER")
                            .build(),
                    ).build(),
                streamId = other,
            ),
        )

        assertEquals(1, repository.stream(StreamType.RESERVATION, reservationId, 10, null).single().streamSeq)
        assertEquals(1, repository.stream(StreamType.RESERVATION, other, 10, null).single().streamSeq)
    }

    // ---- the point of the whole thing --------------------------------------

    @Test
    fun `a reservation still names its table long after the table is retired`() {
        val tableId = UUID.randomUUID()
        consumer.record(reservationEvent("confirmed", tables = listOf("T12")))

        // A year later the table is taken out of the restaurant entirely.
        consumer.record(
            envelope(
                "table.retired",
                TableRetired
                    .newBuilder()
                    .setRestaurantId(protoUuid(restaurantId))
                    .setTableId(protoUuid(tableId))
                    .setTableLabel("T12")
                    .build(),
                streamId = tableId,
            ),
        )

        val entry = repository.stream(StreamType.RESERVATION, reservationId, 10, null).first()
        assertTrue(entry.summary.contains("T12"), "the entry carries its own snapshot: ${entry.summary}")
        assertTrue(entry.payloadJson.contains("T12"))
        assertTrue(entry.summary.contains("Ana Jovanović"), "and the guest's name as it was")
    }

    @Test
    fun `the payload is stored as readable json, not as opaque bytes`() {
        consumer.record(reservationEvent("confirmed"))

        val payload = json.readTree(repository.stream(StreamType.RESERVATION, reservationId, 10, null).single().payloadJson)

        assertEquals("RSV-8F3K2", payload.path("reservation").path("code").asString())
        assertEquals(4, payload.path("reservation").path("partySize").asInt())
    }

    // ---- queries -----------------------------------------------------------

    @Test
    fun `the restaurant timeline comes back newest first`() {
        consumer.record(reservationEvent("confirmed", code = "RSV-1"))
        consumer.record(reservationEvent("seated", code = "RSV-1"))
        consumer.record(reservationEvent("completed", code = "RSV-1"))

        val entries = repository.search(restaurantId, TimelineFilter(), 10, null)

        assertEquals("reservation.completed", entries.first().eventType)
        assertEquals(3, entries.size)
    }

    @Test
    fun `the timeline can be searched by what was written`() {
        consumer.record(reservationEvent("confirmed", code = "RSV-AAAAA"))
        consumer.record(reservationEvent("confirmed", code = "RSV-BBBBB"))

        val found = repository.search(restaurantId, TimelineFilter(text = "rsv-bbbbb"), 10, null)

        assertEquals(1, found.size)
        assertTrue(found.single().summary.contains("RSV-BBBBB"))
    }

    @Test
    fun `the timeline can be filtered by event type`() {
        consumer.record(reservationEvent("confirmed"))
        consumer.record(reservationEvent("cancelled"))

        val found = repository.search(restaurantId, TimelineFilter(eventType = "reservation.cancelled"), 10, null)

        assertEquals(1, found.size)
    }

    @Test
    fun `an event type this build has no wording for is still recorded`() {
        consumer.record(
            envelope(
                "something.entirely.new",
                ReservationChanged.newBuilder().setRestaurantId(protoUuid(restaurantId)).build(),
            ),
        )

        val entries = repository.search(restaurantId, TimelineFilter(), 10, null)
        assertEquals(1, entries.size)
        assertTrue(entries.single().summary.contains("something.entirely.new"))
    }

    // ---- over the wire ------------------------------------------------------

    private val reader = TestTokens.sign(scopes = listOf(restaurantId to listOf("MANAGER")))

    private fun <T> asking(
        token: String?,
        call: suspend (TimelineGrpcService) -> T,
    ): T {
        val permissions = PermissionEvaluator { role -> if (role == "MANAGER") setOf("timeline:read") else emptySet() }
        val service = TimelineGrpcService(repository, permissions, JwtVerifier(TestTokens.jwkSource))
        return Context.current().withValue(CallContext.TOKEN, token).call { runBlocking { call(service) } }
    }

    private fun searching(
        cursor: String = "",
        configure: SearchTimelineRequest.Builder.() -> Unit = {},
    ) = SearchTimelineRequest
        .newBuilder()
        .setRestaurantId(protoUuid(restaurantId))
        .setPage(PageRequest.newBuilder().setSize(2).setCursor(cursor))
        .apply(configure)
        .build()

    @Test
    fun `a filtered history can be read to its end, a page at a time`() {
        repeat(5) { consumer.record(reservationEvent("modified", code = "RSV-$it")) }
        consumer.record(envelope("table.retired", TableRetired.newBuilder().setTableLabel("T9").build(), UUID.randomUUID()))

        val seen = mutableListOf<String>()
        var cursor = ""
        var pages = 0
        do {
            val page = asking(reader) { it.search(searching(cursor) { streamType = "RESERVATION" }) }
            seen += page.entriesList.map { it.summary }
            cursor = page.page.nextCursor
            pages++
        } while (page.page.hasMore)

        assertEquals(3, pages)
        assertEquals(5, seen.toSet().size)
        assertTrue(seen.none { "T9" in it })
    }

    @Test
    fun `history is read by those who may, and by nobody without signing in`() {
        consumer.record(reservationEvent("confirmed"))
        val stream =
            GetStreamRequest
                .newBuilder()
                .setStreamType("RESERVATION")
                .setStreamId(protoUuid(reservationId))
                .build()
        val stranger = TestTokens.sign(scopes = listOf(UUID.randomUUID() to listOf("MANAGER")))

        assertTrue(asking(reader) { it.getStream(stream) }.entriesCount > 0)
        assertEquals(Status.Code.PERMISSION_DENIED, refused { asking(stranger) { it.getStream(stream) } })
        assertEquals(Status.Code.PERMISSION_DENIED, refused { asking(stranger) { it.search(searching()) } })
        val unknown = stream.toBuilder().setStreamId(protoUuid(UUID.randomUUID())).build()
        assertEquals(Status.Code.UNAUTHENTICATED, refused { asking(null) { it.getStream(unknown) } })
    }

    private fun refused(call: () -> Unit): Status.Code = Status.fromThrowable(assertFails { call() }).code
}
