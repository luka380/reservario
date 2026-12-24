package com.reservario.restaurant.domain

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ImageTypeTest {
    private fun picture(format: String): ByteArray =
        ByteArrayOutputStream()
            .also { ImageIO.write(BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB), format, it) }
            .toByteArray()

    private fun webp(
        chunk: String,
        length: Int = 16,
    ): ByteArray =
        ByteBuffer
            .allocate(24)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray())
            .putInt(length)
            .put("WEBP".toByteArray())
            .put(chunk.toByteArray())
            .putInt(4)
            .array()

    @Test
    fun `a picture is what it opens as`() {
        assertEquals(ImageType.PNG, ImageType.of(picture("png")))
        assertEquals(ImageType.JPEG, ImageType.of(picture("jpg")))
        assertEquals(ImageType.WEBP, ImageType.of(webp("VP8 ")))
    }

    @Test
    fun `a file that only starts like a picture is not one`() {
        assertNull(ImageType.of(picture("png").copyOf(8) + "<script>alert(1)</script>".toByteArray()))
        assertNull(ImageType.of(picture("png").let { it.copyOf(it.size / 2) }))
        assertNull(ImageType.of(picture("jpg").copyOf(4) + ByteArray(100)))
        assertNull(ImageType.of(webp("HTML")))
        assertNull(ImageType.of(webp("VP8 ", length = 9_000)))
        assertNull(ImageType.of("<script>".toByteArray()))
        assertNull(ImageType.of(ByteArray(0)))
    }
}
