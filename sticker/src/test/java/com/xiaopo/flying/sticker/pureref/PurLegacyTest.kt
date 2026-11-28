package com.xiaopo.flying.sticker.pureref

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.math.abs

class PurLegacyTest {
    private fun png(w: Int, h: Int): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, 0xff0000)
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    private fun assertTransform(expected: QtTransform, actual: QtTransform) {
        val e = listOf(expected.m11, expected.m12, expected.m21, expected.m22, expected.dx, expected.dy)
        val a = listOf(actual.m11, actual.m12, actual.m21, actual.m22, actual.dx, actual.dy)
        e.zip(a).forEach { (x, y) -> assertTrue("expected $expected, got $actual", abs(x - y) < 1e-9) }
    }

    @Test
    fun roundTripKeepsTransformsCropsOrderAndSharedImages() {
        val a = png(40, 20)
        val b = png(10, 30)
        val rotated = QtTransform(0.0, 2.0, -2.0, 0.0, 100.0, 50.0) // 90° and 2x
        val flipped = QtTransform(-1.0, 0.0, 0.0, 1.0, 300.0, 0.0)
        val images = listOf(
            PurLegacy.OutImage(a, 40, 20, rotated, PixelRect(5.0, 2.0, 30.0, 18.0), key = "a"),
            PurLegacy.OutImage(b, 10, 30, QtTransform.translate(-7.0, 9.0), null, key = "b"),
            PurLegacy.OutImage(a, 40, 20, flipped, null, key = "a")
        )
        val file = ByteArrayOutputStream().also { PurLegacy.write(images, it) }.toByteArray()

        val scene = PurLegacy.read(file)
        assertEquals("1.10", scene.formatVersion)
        assertEquals(0, scene.skippedCount)
        assertEquals(3, scene.images.size)
        // Read back bottom to top in the order written.
        assertTransform(rotated, scene.images[0].pixelToWorld)
        assertTransform(QtTransform.translate(-7.0, 9.0), scene.images[1].pixelToWorld)
        assertTransform(flipped, scene.images[2].pixelToWorld)
        assertEquals(PixelRect(5.0, 2.0, 30.0, 18.0), scene.images[0].crop)
        assertNull(scene.images[1].crop)
        assertArrayEquals(a, scene.images[0].data)
        assertArrayEquals(a, scene.images[2].data)
        assertArrayEquals(b, scene.images[1].data)
        assertEquals(10, scene.images[1].width)
        assertEquals(30, scene.images[1].height)

        // The shared image is stored once.
        val occurrences = (0..file.size - a.size).count { i -> a.indices.all { file[i + it] == a[it] } }
        assertEquals(1, occurrences)
    }

    @Test
    fun headerChecksumCoversTheRestOfTheFile() {
        val file = ByteArrayOutputStream().also {
            PurLegacy.write(listOf(PurLegacy.OutImage(png(4, 4), 4, 4, QtTransform.IDENTITY, null, "k")), it)
        }.toByteArray()
        val md5 = MessageDigest.getInstance("MD5").digest(file.copyOfRange(108, file.size))
            .joinToString("") { "%02x".format(it) }
        assertEquals(md5, String(file, 44, 64, Charsets.UTF_16BE))
        assertEquals("1.10", PureRefFiles.formatVersion(file))
        assertEquals(8, ByteBuffer.wrap(file).getInt(0))
    }

    @Test
    fun emptySceneRoundTrips() {
        val file = ByteArrayOutputStream().also { PurLegacy.write(emptyList(), it) }.toByteArray()
        assertEquals(0, PurLegacy.read(file).images.size)
    }

    @Test(expected = PurFormatException::class)
    fun rejectsOtherFiles() {
        PurLegacy.read(png(2, 2))
    }

    @Test
    fun transformMath() {
        val t = QtTransform(0.0, 1.0, -1.0, 0.0, 10.0, 0.0) // 90°, then +10 x
        assertEquals(Pair(10.0, 1.0), t.map(1.0, 0.0).let { Pair(it.first + 0.0, it.second + 0.0) })
        val composed = QtTransform.translate(5.0, 5.0).after(t)
        assertEquals(Pair(15.0, 6.0), composed.map(1.0, 0.0).let { Pair(it.first + 0.0, it.second + 0.0) })
        assertTransform(QtTransform.IDENTITY, t.after(t.inverse()))
        assertSame(null, Pur2.decodeTransform(ByteArray(3)))
    }
}
