package com.reservario.contracts

import com.reservario.contracts.common.v1.Money
import kotlin.test.Test
import kotlin.test.assertEquals

class CommonProtoTest {
    @Test
    fun `money round-trips through protobuf`() {
        val money =
            Money
                .newBuilder()
                .setAmountMinor(486_000)
                .setCurrency("RSD")
                .build()

        val parsed = Money.parseFrom(money.toByteArray())

        assertEquals(486_000, parsed.amountMinor)
        assertEquals("RSD", parsed.currency)
    }
}
