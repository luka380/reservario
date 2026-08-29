package com.reservario.platform.messaging

import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Tag("integration")
class IdempotentConsumerIT {
    private val dataSource = Containers.migrated("idempotent_it", "classpath:db/shared")
    private val jdbc = JdbcClient.create(dataSource)
    private val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    private val consumer = IdempotentConsumer(jdbc)

    @BeforeEach
    fun clean() {
        jdbc.sql("TRUNCATE processed_event").update()
    }

    @Test
    fun `runs the handler once no matter how many times the event is delivered`() {
        val eventId = UUID.randomUUID()
        var runs = 0

        repeat(3) { transactions.execute { consumer.once(eventId, "test.topic") { runs++ } } }

        assertEquals(1, runs)
    }

    @Test
    fun `reports whether the handler ran`() {
        val eventId = UUID.randomUUID()

        assertTrue(transactions.execute { consumer.once(eventId, "test.topic") { } }!!)
        assertFalse(transactions.execute { consumer.once(eventId, "test.topic") { } }!!)
    }

    @Test
    fun `a failing handler leaves the event unclaimed so redelivery retries it`() {
        val eventId = UUID.randomUUID()

        assertFailsWith<IllegalStateException> {
            transactions.execute { consumer.once(eventId, "test.topic") { error("handler blew up") } }
        }

        var ranOnRetry = false
        transactions.execute { consumer.once(eventId, "test.topic") { ranOnRetry = true } }
        assertTrue(ranOnRetry, "the claim must roll back with the handler")
    }

    @Test
    fun `different events are not confused with each other`() {
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        var runs = 0

        transactions.execute { consumer.once(first, "test.topic") { runs++ } }
        transactions.execute { consumer.once(second, "test.topic") { runs++ } }

        assertEquals(2, runs)
    }
}
