package com.reservario.gateway.security

import org.springframework.beans.factory.annotation.Value
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.stereotype.Component
import java.net.InetAddress

/**
 * Where a request really comes from.
 *
 * Behind a proxy every request arrives from the proxy, which says in `X-Forwarded-For` who it
 * is passing on. Anybody can write that header, so it is believed only when it comes from an
 * address in `TRUSTED_PROXIES`, and only as far back as the first one that is not.
 */
@Component
class ClientAddress(
    @Value("\${reservario.trusted-proxies:}") proxies: String,
) {
    private val trusted =
        proxies
            .split(",")
            .map(String::trim)
            .filter(String::isNotEmpty)
            .map(::Network)

    fun of(request: ServerHttpRequest): String {
        val peer = request.remoteAddress?.address?.hostAddress ?: return UNKNOWN
        if (!isTrusted(peer)) return peer
        val hops =
            request.headers
                .getOrEmpty(FORWARDED)
                .flatMap { it.split(",") }
                .map(String::trim)
        // An address that cannot be read ends the trail: whatever stands before it is hearsay.
        return hops.reversed().takeWhile(InetAddresses::isValid).firstOrNull { !isTrusted(it) } ?: peer
    }

    private fun isTrusted(address: String): Boolean = trusted.any { address in it }

    private class Network(
        range: String,
    ) {
        private val base = InetAddress.getByName(literal(range.substringBefore('/'))).address
        private val bits = if ('/' in range) range.substringAfter('/').toInt() else base.size * Byte.SIZE_BITS

        operator fun contains(address: String): Boolean {
            val other = InetAddress.getByName(literal(address)).address
            return other.size == base.size && (0 until bits).all { bit(base, it) == bit(other, it) }
        }

        private fun bit(
            bytes: ByteArray,
            index: Int,
        ): Int = bytes[index / Byte.SIZE_BITS].toInt() shr (Byte.SIZE_BITS - 1 - index % Byte.SIZE_BITS) and 1
    }

    private object InetAddresses {
        private val V4 = Regex("""(\d{1,3}\.){3}\d{1,3}""")

        /** Only literals: a name would have to be looked up, and a header must not make us do that. */
        fun isValid(value: String): Boolean =
            (V4.matches(value) && value.split(".").all { it.toInt() <= MAX_OCTET }) || (':' in value && V6.matches(value))

        private val V6 = Regex("[0-9a-fA-F:.%]+")
        private const val MAX_OCTET = 255
    }

    private companion object {
        const val FORWARDED = "X-Forwarded-For"
        const val UNKNOWN = "unknown"

        fun literal(address: String): String {
            require(InetAddresses.isValid(address)) { "not a network address: $address" }
            return address
        }
    }
}
