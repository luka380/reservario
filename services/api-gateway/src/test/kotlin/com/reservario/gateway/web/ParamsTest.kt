package com.reservario.gateway.web

import org.springframework.http.HttpStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Bad input from a URL is a client mistake, not a server error.
 *
 * Each of these would otherwise surface as a 500 from a parse exception, which tells the
 * person on the other end nothing about what to fix.
 */
class ParamsTest {
    @Test
    fun `a date parses into the restaurant's own calendar type`() {
        val date = Params.date("2026-09-12")

        assertEquals(2026, date.year)
        assertEquals(9, date.month)
        assertEquals(12, date.day)
    }

    @Test
    fun `a malformed date says which field was wrong`() {
        val failure = assertFailsWith<GatewayException> { Params.date("12.09.2026.", "date") }

        assertEquals(HttpStatus.BAD_REQUEST, failure.status)
        assertEquals("date", failure.metadata["field"])
    }

    @Test
    fun `a malformed identifier is rejected before any service is called`() {
        val failure = assertFailsWith<GatewayException> { Params.uuid("not-a-uuid", "restaurantId") }

        assertEquals(HttpStatus.BAD_REQUEST, failure.status)
        assertEquals("restaurantId", failure.metadata["field"])
    }

    @Test
    fun `an absent instant stays absent rather than defaulting to now`() {
        assertEquals(null, Params.instant(null))
        assertEquals(null, Params.instant(""))
    }

    @Test
    fun `an instant keeps its nanoseconds`() {
        val instant = Params.instant("2026-09-12T18:30:00.123456789Z")

        assertEquals(123456789, instant?.nanos)
    }
}
