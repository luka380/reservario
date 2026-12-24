package com.reservario.platform.core.id

import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * RFC 9562 version 7 UUIDs: 48 bits of Unix milliseconds, then randomness.
 *
 * Ordered by time, so new keys go to one end of an index instead of all over it. Made here rather
 * than by the database, so that an event can name a row in the transaction that creates it.
 *
 * Ids from [generate] go up by the call, also within one millisecond. Two events of one transaction
 * have the same `created_at` in the outbox, and only their ids say which came first.
 *
 * The shifts and masks are the RFC's bit layout, which is why MagicNumber is suppressed.
 */
@Suppress("MagicNumber")
object Uuid7 {
    private val random = SecureRandom()
    private const val TIMESTAMP_MASK = 0xFFFF_FFFF_FFFFL
    private const val VERSION_7 = 0x7000L
    private const val VARIANT_IETF = 0b10L shl 62

    /** The milliseconds and the 12 bits after them of the last id given out. */
    private val last = AtomicLong()

    fun generate(): UUID {
        val fresh = stamp(System.currentTimeMillis())
        return build(last.updateAndGet { maxOf(it + 1, fresh) })
    }

    fun generate(epochMillis: Long): UUID = build(stamp(epochMillis))

    private fun stamp(epochMillis: Long): Long = ((epochMillis and TIMESTAMP_MASK) shl 12) or random.nextInt(1 shl 12).toLong()

    /** [stamp] is 48 bits of milliseconds and 12 bits that are random, or count on from the last. */
    private fun build(stamp: Long): UUID {
        val bytes = ByteArray(8).also(random::nextBytes)
        val msb = ((stamp ushr 12) shl 16) or VERSION_7 or (stamp and 0xFFFL)

        // 2-bit variant | 62 bits random
        var lsb = 0L
        for (i in 0..7) {
            lsb = (lsb shl 8) or (bytes[i].toLong() and 0xFFL)
        }
        lsb = (lsb and 0x3FFF_FFFF_FFFF_FFFFL) or VARIANT_IETF

        return UUID(msb, lsb)
    }

    /** Unix milliseconds embedded in [id]. Useful in tests and for debugging ordering. */
    fun timestampOf(id: UUID): Long = (id.mostSignificantBits ushr 16) and TIMESTAMP_MASK
}
