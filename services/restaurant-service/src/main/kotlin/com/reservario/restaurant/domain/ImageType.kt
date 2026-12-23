package com.reservario.restaurant.domain

/** What a picture is, read from its first bytes. A file name or a header is only what somebody claims. */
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

        fun of(content: ByteArray): ImageType? =
            when {
                content.has(JPEG_START) -> JPEG
                content.has(PNG_START) -> PNG
                content.has("RIFF".toByteArray()) && content.has("WEBP".toByteArray(), WEBP_MARK_AT) -> WEBP
                else -> null
            }

        private fun ByteArray.has(
            expected: ByteArray,
            at: Int = 0,
        ): Boolean = size >= at + expected.size && expected.indices.all { this[at + it] == expected[it] }
    }
}
