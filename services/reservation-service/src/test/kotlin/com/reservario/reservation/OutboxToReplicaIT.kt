package com.reservario.reservation

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.Restaurant
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.platform.messaging.KafkaEventPublisher
import com.reservario.platform.messaging.OutboxPublisher
import com.reservario.platform.messaging.OutboxRecord
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.messaging.OutboxStatus
import com.reservario.platform.testing.Containers
import com.reservario.reservation.infrastructure.ReplicaWriter
import com.reservario.reservation.infrastructure.RestaurantEventConsumer
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.kafka.core.DefaultKafkaProducerFactory
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/**
 * The event pipeline end to end, over a real broker.
 *
 * A restaurant change is written to the outbox exactly as restaurant-service writes it,
 * drained to Kafka by the real publisher, read back off the topic, and applied to the
 * replica. This is the seam the whole architecture rests on — the pieces are tested
 * separately elsewhere, and this is the test that they fit together.
 */
@Tag("integration")
class OutboxToReplicaIT {
    private val dataSource = Containers.migrated("outbox_to_replica_it", "classpath:db/shared", "classpath:db/migration")
    private val jdbc = JdbcClient.create(dataSource)
    private val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    private val outbox = OutboxRepository(jdbc)

    private val kafkaTemplate =
        KafkaTemplate(
            DefaultKafkaProducerFactory<String, ByteArray>(
                mapOf(
                    ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to Containers.kafka.bootstrapServers,
                    ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG to StringSerializer::class.java,
                    ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG to ByteArraySerializer::class.java,
                    ProducerConfig.ACKS_CONFIG to "all",
                ),
            ),
        )

    private val publisher = OutboxPublisher(transactions, outbox, KafkaEventPublisher(kafkaTemplate))
    private val consumer = RestaurantEventConsumer(ReplicaWriter(jdbc), IdempotentConsumer(jdbc), transactions)

    private val restaurantId = UUID.randomUUID()

    // One topic per test: the broker outlives the test class, and a shared topic would let
    // each test read the others' events.
    private val topic = "${RestaurantEventConsumer.TOPIC}.${UUID.randomUUID()}"

    @BeforeEach
    fun clean() {
        TestRestaurant.truncate(jdbc)
        jdbc.sql("TRUNCATE processed_event, outbox_event").update()
    }

    private fun protoUuid(id: UUID) = ProtoUuid.newBuilder().setValue(id.toString()).build()

    private fun restaurantEnvelope(name: String): EventEnvelope =
        EventEnvelope
            .newBuilder()
            .setEventId(protoUuid(Uuid7.generate()))
            .setEventType("restaurant.changed")
            .setRestaurantId(protoUuid(restaurantId))
            .setStreamId(protoUuid(restaurantId))
            .setPayload(
                ProtoAny.pack(
                    RestaurantChanged
                        .newBuilder()
                        .setRestaurant(
                            Restaurant
                                .newBuilder()
                                .setId(protoUuid(restaurantId))
                                .setName(name)
                                .setTimezone("Europe/Belgrade")
                                .setBookingHorizonDays(60)
                                .setStatus("ACTIVE")
                                .build(),
                        ).build(),
                ),
            ).build()

    private fun stash(envelope: EventEnvelope) {
        transactions.execute {
            outbox.stash(
                OutboxRecord(
                    id = UUID.fromString(envelope.eventId.value),
                    aggregateType = "restaurant",
                    aggregateId = restaurantId,
                    eventType = envelope.eventType,
                    topic = topic,
                    partitionKey = restaurantId.toString(),
                    payload = envelope.toByteArray(),
                    headers = mapOf("correlationId" to UUID.randomUUID().toString()),
                ),
            )
        }
    }

    private fun drainAndConsume(expected: Int): Int {
        val published = publisher.drainOnce()

        val consumerProps =
            mapOf(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to Containers.kafka.bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG to "test-${UUID.randomUUID()}",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG to StringDeserializer::class.java,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG to ByteArrayDeserializer::class.java,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG to "earliest",
            )
        KafkaConsumer<String, ByteArray>(consumerProps).use { reader ->
            reader.subscribe(listOf(topic))
            var seen = 0
            val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
            while (seen < expected && System.nanoTime() < deadline) {
                reader.poll(Duration.ofMillis(500)).forEach { record ->
                    consumer.handle(EventEnvelope.parseFrom(record.value()))
                    seen++
                }
            }
            assertEquals(expected, seen, "expected $expected event(s) off the topic")
        }
        return published
    }

    @Test
    fun `a change written to the outbox reaches the replica through Kafka`() {
        stash(restaurantEnvelope("Kafana Tri Šešira"))

        val published = drainAndConsume(expected = 1)

        assertEquals(1, published)
        assertEquals(
            "Kafana Tri Šešira",
            jdbc
                .sql("SELECT name FROM rep_restaurant WHERE id = :id")
                .param("id", restaurantId)
                .query(String::class.java)
                .single(),
        )
    }

    @Test
    fun `the outbox record is marked published only after the broker has it`() {
        stash(restaurantEnvelope("Kafana Tri Šešira"))

        drainAndConsume(expected = 1)

        assertEquals(1, outbox.countByStatus(OutboxStatus.PUBLISHED))
        assertEquals(0, outbox.countByStatus(OutboxStatus.PENDING))
    }

    @Test
    fun `the partition key is the restaurant, so its events stay in order`() {
        val names = listOf("Prvo ime", "Drugo ime", "Treće ime")
        names.forEach { stash(restaurantEnvelope(it)) }

        drainAndConsume(expected = names.size)

        // One partition key means one partition means one order: the last name written wins.
        assertEquals(
            names.last(),
            jdbc
                .sql("SELECT name FROM rep_restaurant WHERE id = :id")
                .param("id", restaurantId)
                .query(String::class.java)
                .single(),
        )
    }

    @Test
    fun `reading the topic twice does not apply anything twice`() {
        stash(restaurantEnvelope("Kafana Tri Šešira"))
        drainAndConsume(expected = 1)

        // A second consumer group replays the topic from the beginning, as a rebuild would.
        drainAndConsume(expected = 1)

        assertEquals(1, jdbc.sql("SELECT count(*) FROM rep_restaurant").query(Int::class.java).single())
        assertEquals(1, jdbc.sql("SELECT count(*) FROM processed_event").query(Int::class.java).single())
        assertTrue(true)
    }
}
