package com.reservario.platform.core.error

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DomainErrorTest {
    @Test
    fun `slot taken carries alternatives in metadata`() {
        val error = DomainError.SlotTaken(listOf("2026-09-12T17:30:00Z", "2026-09-12T18:00:00Z"))

        assertEquals("SLOT_TAKEN", error.code)
        assertEquals(
            2,
            error.metadata
                .getValue("alternatives")
                .split(",")
                .size,
        )
    }

    @Test
    fun `every error code is unique`() {
        val codes = DomainError.allCodes()

        assertEquals(codes.size, codes.toSet().size)
    }

    @Test
    fun `not found names the entity and the id`() {
        val error = DomainError.NotFound("reservation", "8f3k2")

        assertEquals("reservation", error.metadata.getValue("entity"))
        assertEquals("8f3k2", error.metadata.getValue("id"))
    }

    @Test
    fun `domain errors are exceptions so they can cross a call boundary`() {
        val error: Throwable = DomainError.PermissionDenied("order:void")

        assertTrue(error is RuntimeException)
    }
}
