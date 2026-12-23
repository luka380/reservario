package com.reservario.platform.messaging

import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class OutboxIT {
    private val dataSource = Containers.migrated("outbox_it", "classpath:db/shared")
    private val jdbc = JdbcClient.create(dataSource)
    private val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    private val repository = OutboxRepository(jdbc)

    private class Recorder(
        private val failWith: Exception? = null,
    ) : EventPublisher {
        val published = ConcurrentLinkedQueue<UUID>()

        override fun publish(record: OutboxRecord) {
            failWith?.let { throw it }
            published += record.id
        }
    }

    @BeforeEach
    fun clean() {
        jdbc.sql("TRUNCATE outbox_event, processed_event").update()
    }

    private fun event(name: String = "reservation.confirmed") =
        OutboxRecord(
            id = Uuid7.generate(),
            aggregateType = "reservation",
            aggregateId = Uuid7.generate(),
            eventType = name,
            topic = "reservario.reservation.events.v1",
            partitionKey = UUID.randomUUID().toString(),
            payload = name.toByteArray(),
            headers = mapOf("correlationId" to UUID.randomUUID().toString()),
        )

    private fun stash(record: OutboxRecord) = transactions.execute { repository.stash(record) }

    @Test
    fun `stashing outside a transaction fails loudly instead of losing the event`() {
        val failure = assertFailsWith<IllegalStateException> { repository.stash(event()) }

        assertTrue(failure.message!!.contains("dual write"))
    }

    @Test
    fun `publishes pending records in insertion order and marks them published`() {
        val ids = (1..5).map { event("event.$it").also(::stash).id }
        val recorder = Recorder()

        val count = OutboxPublisher(transactions, repository, recorder).drainOnce()

        assertEquals(5, count)
        assertContentEquals(ids, recorder.published.toList())
        assertEquals(5, repository.countByStatus(OutboxStatus.PUBLISHED))
        assertEquals(0, repository.countByStatus(OutboxStatus.PENDING))
        assertNotNull(repository.findById(ids.first())!!.publishedAt)
    }

    @Test
    fun `a second drain finds nothing left to do`() {
        stash(event())
        val publisher = OutboxPublisher(transactions, repository, Recorder())

        assertEquals(1, publisher.drainOnce())
        assertEquals(0, publisher.drainOnce())
    }

    @Test
    fun `two publishers draining concurrently never publish the same record twice`() {
        val total = 200
        repeat(total) { stash(event("event.$it")) }
        val recorderA = Recorder()
        val recorderB = Recorder()
        val start = CountDownLatch(1)
        val done = CountDownLatch(2)

        listOf(recorderA, recorderB).forEach { recorder ->
            Thread {
                // Small batches so both publishers are in flight at the same time.
                val publisher = OutboxPublisher(transactions, repository, recorder, batchSize = 10)
                start.await()
                while (publisher.drainOnce() > 0) {
                    // keep draining until the table is empty
                }
                done.countDown()
            }.start()
        }
        start.countDown()
        assertTrue(done.await(60, TimeUnit.SECONDS), "publishers did not finish")

        val all = recorderA.published.toList() + recorderB.published.toList()
        assertEquals(total, all.size, "every record must be published exactly once")
        assertEquals(total, all.toSet().size, "no record may be published twice")
        assertEquals(total, repository.countByStatus(OutboxStatus.PUBLISHED))
        assertTrue(recorderA.published.isNotEmpty() && recorderB.published.isNotEmpty(), "both publishers should have done work")
    }

    @Test
    fun `an outage loses nothing and lets nothing overtake, however long it lasts`() {
        val ids = (1..3).map { event("event.$it").also(::stash).id }
        val away = OutboxPublisher(transactions, repository, Recorder(RuntimeException("broker down")))

        repeat(20) { assertEquals(0, away.drainOnce()) }

        val first = repository.findById(ids.first())!!
        assertEquals(OutboxStatus.PENDING, first.status)
        assertEquals(20, first.attempts)
        assertTrue(first.lastError!!.contains("broker down"))
        assertNull(first.publishedAt)
        assertEquals(0, repository.findById(ids.last())!!.attempts, "the ones behind it wait")

        val back = Recorder()
        assertEquals(3, OutboxPublisher(transactions, repository, back).drainOnce())
        assertContentEquals(ids, back.published.toList())
    }

    @Test
    fun `an event the broker will never take is set aside and the rest go on`() {
        val ids = (1..2).map { event("event.$it").also(::stash).id }
        val published = mutableListOf<UUID>()
        val picky =
            EventPublisher { record ->
                if (record.id == ids.first()) throw UnpublishableException("too large", null)
                published += record.id
            }

        assertEquals(1, OutboxPublisher(transactions, repository, picky).drainOnce())

        assertEquals(OutboxStatus.FAILED, repository.findById(ids.first())!!.status)
        assertEquals(ids.drop(1), published)
    }

    @Test
    fun `what was published long ago is removed, and nothing else`() {
        val old = event().also(::stash).id
        OutboxPublisher(transactions, repository, Recorder()).drainOnce()
        jdbc.sql("UPDATE outbox_event SET published_at = now() - interval '8 days'").update()
        val fresh = event().also(::stash).id
        OutboxPublisher(transactions, repository, Recorder()).drainOnce()
        val waiting = event().also(::stash).id

        assertEquals(1, repository.deletePublishedBefore(Instant.now().minus(Duration.ofDays(7))))

        assertNull(repository.findById(old))
        assertNotNull(repository.findById(fresh))
        assertNotNull(repository.findById(waiting))
    }

    @Test
    fun `headers survive the round trip`() {
        val record = event()
        stash(record)

        val loaded = repository.findById(record.id)!!

        assertEquals(record.headers, loaded.headers)
        assertContentEquals(record.payload, loaded.payload)
    }
}
