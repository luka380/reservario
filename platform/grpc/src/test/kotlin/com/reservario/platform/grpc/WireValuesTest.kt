package com.reservario.platform.grpc

import com.reservario.platform.core.error.DomainError
import org.junit.jupiter.api.Test
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class WireValuesTest {
    @Test
    fun `what was not sent is nothing`() {
        assertNull(WireValues.uuidOrNull(""))
        assertNull(WireValues.dateOrNull(0, 0, 0))
    }

    @Test
    fun `what cannot be read is the caller's mistake`() {
        assertFailsWith<DomainError.Invalid> { WireValues.uuidOrNull("not-an-id") }
        assertFailsWith<DomainError.Invalid> { WireValues.dateOrNull(2026, 2, 30) }
    }

    @Test
    fun `a real date is read as it stands`() {
        assertEquals(LocalDate.of(2026, 2, 28), WireValues.dateOrNull(2026, 2, 28))
    }
}
