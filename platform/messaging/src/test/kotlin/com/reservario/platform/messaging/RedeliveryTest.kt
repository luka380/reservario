package com.reservario.platform.messaging

import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.kafka.KafkaException
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.util.backoff.BackOffExecution
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RedeliveryTest {
    /** As the listener container hands it over, wrapped. */
    private fun waits(failure: Exception): List<Long> {
        val execution = backOffFor(KafkaException("listener failed", failure)).start()
        return List(200) { execution.nextBackOff() }
    }

    @Test
    fun `an event is kept for as long as the database is away`() {
        listOf(CannotCreateTransactionException("no connection"), DataAccessResourceFailureException("gone")).forEach { outage ->
            val waits = waits(outage)

            assertTrue(waits.none { it == BackOffExecution.STOP })
            assertEquals(1_000, waits.first())
            assertEquals(30_000, waits.last())
        }
    }

    @Test
    fun `an event nobody can handle does not hold up the others for good`() {
        val waits = waits(IllegalStateException("a bug"))

        assertEquals(5, waits.takeWhile { it != BackOffExecution.STOP }.size)
    }
}
