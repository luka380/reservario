package com.reservario.platform.core.outage

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class BreakerTest {
    private var now = 0L
    private var asked = 0
    private val failures = mutableListOf<String?>()
    private val breaker = Breaker(Duration.ofSeconds(5)) { now }

    private fun ask(answer: () -> String): String =
        breaker.ask("without", { failures += it.message }) {
            asked++
            answer()
        }

    @Test
    fun `a store that failed is left alone for a moment and then asked again`() {
        assertEquals("answer", ask { "answer" })
        assertEquals("without", ask { error("gone") })
        assertEquals("without", ask { "answer" })
        assertEquals(2, asked, "the third question was not put to it")

        now = Duration.ofSeconds(6).toNanos()

        assertEquals("answer", ask { "answer" })
        assertEquals(listOf<String?>("gone"), failures)
    }
}
