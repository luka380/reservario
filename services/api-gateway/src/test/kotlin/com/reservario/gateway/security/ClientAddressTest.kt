package com.reservario.gateway.security

import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ClientAddressTest {
    private fun request(
        from: String,
        vararg forwarded: String,
    ) = MockServerHttpRequest
        .get("/")
        .remoteAddress(InetSocketAddress(InetAddress.getByName(from), 40_000))
        .header("X-Forwarded-For", *forwarded)
        .build()

    @Test
    fun `without a proxy the header is only what somebody wrote`() {
        assertEquals("198.51.100.7", ClientAddress("").of(request("198.51.100.7", "203.0.113.1")))
        assertEquals("198.51.100.7", ClientAddress("10.0.0.0/8").of(request("198.51.100.7", "203.0.113.1")))
    }

    @Test
    fun `a proxy is believed about the last address it did not know`() {
        val addresses = ClientAddress("10.0.0.0/8, 192.0.2.10")

        assertEquals("203.0.113.1", addresses.of(request("10.1.2.3", "203.0.113.1")))
        assertEquals("203.0.113.1", addresses.of(request("192.0.2.10", "1.1.1.1, 203.0.113.1, 10.9.9.9")), "the visitor wrote 1.1.1.1")
        assertEquals("203.0.113.1", addresses.of(request("10.1.2.3", "1.1.1.1", "203.0.113.1")))
    }

    @Test
    fun `nonsense in the header is not looked up`() {
        val addresses = ClientAddress("10.0.0.0/8")

        assertEquals("10.1.2.3", addresses.of(request("10.1.2.3", "evil.example.com")))
        assertEquals("10.1.2.3", addresses.of(request("10.1.2.3")))
        assertEquals("2001:db8::1", addresses.of(request("10.1.2.3", "2001:db8::1")))
        assertFailsWith<IllegalArgumentException> { ClientAddress("proxy.internal") }
    }
}
