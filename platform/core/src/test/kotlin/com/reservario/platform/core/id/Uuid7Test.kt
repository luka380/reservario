package com.reservario.platform.core.id

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Uuid7Test {
    @Test
    fun `generates version 7 uuids`() {
        assertEquals(7, Uuid7.generate().version())
    }

    @Test
    fun `generates the IETF variant`() {
        assertEquals(2, Uuid7.generate().variant())
    }

    @Test
    fun `ids generated later sort after ids generated earlier`() {
        val first = Uuid7.generate(1_756_000_000_000)
        val second = Uuid7.generate(1_756_000_000_001)

        assertTrue(first.toString() < second.toString(), "$first should sort before $second")
    }

    /** The outbox goes by it: what happened first in a transaction is told first. */
    @Test
    fun `ids sort in the order they were asked for, also within one millisecond`() {
        val ids = List(20_000) { Uuid7.generate().toString() }

        assertEquals(ids.sorted(), ids)
    }

    @Test
    fun `ids within the same millisecond are still unique`() {
        val ids = (1..10_000).map { Uuid7.generate(1_756_000_000_000) }.toSet()

        assertEquals(10_000, ids.size)
    }

    @Test
    fun `the embedded timestamp is recoverable`() {
        val millis = 1_756_000_000_000

        assertEquals(millis, Uuid7.timestampOf(Uuid7.generate(millis)))
    }
}
