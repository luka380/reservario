package com.reservario.platform.core.id

import java.security.SecureRandom
import java.util.UUID

/**
 * RFC 9562 version 7 UUIDs: 48 bits of Unix milliseconds, then randomness.
 *
 * Ordered by time, so new keys go to one end of an index instead of all over it. Made here rather
 * than by the database, so that an event can name a row in the transaction that creates it.
 *
 * The shifts and masks are the RFC's bit layout, which is why MagicNumber is suppressed.
 */
@Suppress("MagicNumber")
object Uuid7 {
    private val random = SecureRandom()
    private const val TIMESTAMP_MASK = 0xFFFF_FFFF_FFFFL
    private const val VERSION_7 = 0x7000L
    private const val VARIANT_IETF = 0b10L shl 62

    fun generate(): UUID = generate(System.currentTimeMillis())

    fun generate(epochMillis: Long): UUID {
        val bytes = ByteArray(10).also(random::nextBytes)

        // 48 bits milliseconds | 4-bit version | 12 bits random
        val msb =
            ((epochMillis and TIMESTAMP_MASK) shl 16) or
                VERSION_7 or
                ((bytes[0].toLong() and 0x0FL) shl 8) or
                (bytes[1].toLong() and 0xFFL)

        // 2-bit variant | 62 bits random
        var lsb = 0L
        for (i in 2..9) {
            lsb = (lsb shl 8) or (bytes[i].toLong() and 0xFFL)
        }
        lsb = (lsb and 0x3FFF_FFFF_FFFF_FFFFL) or VARIANT_IETF

        return UUID(msb, lsb)
    }

    /** Unix milliseconds embedded in [id]. Useful in tests and for debugging ordering. */
    fun timestampOf(id: UUID): Long = (id.mostSignificantBits ushr 16) and TIMESTAMP_MASK
}
