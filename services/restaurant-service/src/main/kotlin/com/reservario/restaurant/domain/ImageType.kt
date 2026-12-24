package com.reservario.restaurant.domain

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

/** What a picture is, read from the picture. A file name or a header is only what somebody claims. */
enum class ImageType(
    val contentType: String,
) {
    JPEG("image/jpeg"),
    PNG("image/png"),
    WEBP("image/webp"),
    ;

    companion object {
        private val JPEG_START = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        private val PNG_START = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        private const val WEBP_MARK_AT = 8
        private const val WEBP_CHUNK_AT = 12
        private const val WEBP_HEADER = 20
        private const val RIFF_LENGTH_AT = 4
        private const val RIFF_HEADER = 8
        private val WEBP_CHUNKS = listOf("VP8 ", "VP8L", "VP8X").map { it.toByteArray() }

        /** A guest downloads it whole, and a few kilobytes can unfold into gigabytes. */
        private const val MOST_PIXELS = 50_000_000L

        fun of(content: ByteArray): ImageType? =
            when {
                content.has(JPEG_START) -> JPEG.takeIf { content.opensAsPicture() }
                content.has(PNG_START) -> PNG.takeIf { content.opensAsPicture() }
                content.isWebp() -> WEBP
                else -> null
            }

        /** Decoded to the last row, since a cut-off file has a perfectly good beginning. */
        private fun ByteArray.opensAsPicture(): Boolean =
            try {
                ImageIO.createImageInputStream(inputStream()).use { input ->
                    val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return false
                    try {
                        reader.input = input
                        val pixels = reader.getWidth(0).toLong() * reader.getHeight(0)
                        pixels in 1..MOST_PIXELS && reader.read(0) != null
                    } finally {
                        reader.dispose()
                    }
                }
            } catch (_: IOException) {
                false
            } catch (_: RuntimeException) {
                // What the decoders throw at a file that breaks their own rules.
                false
            }

        /** Java has no decoder for WebP, so this checks how the file is put together: its length and its first chunk. */
        private fun ByteArray.isWebp(): Boolean =
            size > WEBP_HEADER &&
                has("RIFF".toByteArray()) &&
                has("WEBP".toByteArray(), WEBP_MARK_AT) &&
                WEBP_CHUNKS.any { has(it, WEBP_CHUNK_AT) } &&
                littleEndianAt(RIFF_LENGTH_AT) + RIFF_HEADER <= size

        private fun ByteArray.littleEndianAt(at: Int): Long =
            ByteBuffer
                .wrap(this, at, Int.SIZE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
                .int
                .toUInt()
                .toLong()

        private fun ByteArray.has(
            expected: ByteArray,
            at: Int = 0,
        ): Boolean = size >= at + expected.size && expected.indices.all { this[at + it] == expected[it] }
    }
}
