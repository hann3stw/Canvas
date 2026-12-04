package com.hannes.canvas.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import kotlin.random.Random

class StorageTest {
    private fun px(w: Int, h: Int, f: (Int, Int) -> IntArray): ByteArray {
        val out = ByteArray(w * h * 4)
        for (y in 0 until h) for (x in 0 until w) {
            val c = f(x, y)
            for (k in 0 until 4) out[(y * w + x) * 4 + k] = c[k].toByte()
        }
        return out
    }

    private fun at(b: ByteArray, w: Int, x: Int, y: Int) = IntArray(4) { b[(y * w + x) * 4 + it].toInt() and 0xFF }

    @Test
    fun layerFileKeepsOnlyThePaintedPart() {
        val w = 50; val h = 40
        val full = px(w, h) { x, y -> if (x in 10..19 && y in 5..7) intArrayOf(x, y, 9, 200) else intArrayOf(0, 0, 0, 0) }
        val crop = LayerCodec.crop(full, w, h)
        assertEquals(10, crop.left); assertEquals(5, crop.top); assertEquals(10, crop.width); assertEquals(3, crop.height)
        val bo = ByteArrayOutputStream()
        LayerCodec.write(bo, w, h, crop)
        val back = LayerCodec.read(ByteArrayInputStream(bo.toByteArray()), w, h)
        assertEquals(10, back.left); assertEquals(3, back.height)
        assertArrayEquals(crop.data, back.data)
        assertEquals(200, back.alphaAt(12, 6))
        assertEquals(0, back.alphaAt(9, 6))
    }

    @Test
    fun emptyLayerRoundTrips() {
        val crop = LayerCodec.crop(ByteArray(8 * 8 * 4), 8, 8)
        assertTrue(crop.isEmpty)
        val bo = ByteArrayOutputStream()
        LayerCodec.write(bo, 8, 8, crop)
        assertTrue(LayerCodec.read(ByteArrayInputStream(bo.toByteArray()), 8, 8).isEmpty)
        assertNull(LayerCodec.bounds(ByteArray(16), 2, 2))
    }

    @Test(expected = java.io.IOException::class)
    fun layerOfAnotherSizeIsRejected() {
        val bo = ByteArrayOutputStream()
        LayerCodec.write(bo, 8, 8, LayerPixels.EMPTY)
        LayerCodec.read(ByteArrayInputStream(bo.toByteArray()), 9, 8)
    }

    private fun full(w: Int, h: Int, c: IntArray) = LayerPixels(0, 0, w, h, px(w, h) { _, _ -> c })

    @Test
    fun normalBlendOverBackground() {
        // 50 % red (premultiplied) over white
        val out = Compositor.flatten(1, 1, 0xFFFFFFFF.toInt(), listOf(FlatLayer(full(1, 1, intArrayOf(128, 0, 0, 128)), 1f, true, "NORMAL", false)))
        val c = at(out, 1, 0, 0)
        assertEquals(255, c[0]); assertEquals(127, c[1], ); assertEquals(255, c[3])
    }

    @Test
    fun multiplyOpacityHiddenAndClipping() {
        val gray = full(2, 1, intArrayOf(128, 128, 128, 255))
        val out = Compositor.flatten(2, 1, 0xFFFFFFFF.toInt(), listOf(FlatLayer(gray, 1f, true, "MULTIPLY", false)))
        assertEquals(128, at(out, 2, 0, 0)[0])
        // hidden layer does nothing
        val hidden = Compositor.flatten(2, 1, 0xFFFFFFFF.toInt(), listOf(FlatLayer(gray, 1f, false, "NORMAL", false)))
        assertEquals(255, at(hidden, 2, 1, 0)[0])
        // clipping: only where the base below has paint (left pixel)
        val base = LayerPixels(0, 0, 1, 1, byteArrayOf(0, 0, 0, -1))
        val red = full(2, 1, intArrayOf(255, 0, 0, 255))
        val clip = Compositor.flatten(2, 1, null, listOf(
            FlatLayer(base, 1f, true, "NORMAL", false),
            FlatLayer(red, 0.5f, true, "NORMAL", true),
        ))
        val l = at(clip, 2, 0, 0)
        val r = at(clip, 2, 1, 0)
        assertEquals(128, l[0]); assertEquals(255, l[3])
        assertEquals(0, r[3])
    }

    @Test
    fun packBitsRoundTrips() {
        val rnd = Random(3)
        repeat(50) {
            val n = rnd.nextInt(1, 600)
            val src = ByteArray(n) { i -> if (rnd.nextInt(4) == 0) rnd.nextInt(256).toByte() else (i / 37).toByte() }
            val enc = PackBits.encode(src, 0, n)
            assertArrayEquals(src, PackBits.decode(enc, n))
        }
    }

    @Test
    fun psdHasConsistentSections() {
        val w = 6; val h = 4
        val l1 = LayerPixels(1, 1, 2, 2, px(2, 2) { _, _ -> intArrayOf(100, 50, 0, 200) })
        val layers = listOf(
            PsdLayer("Hintergrund", full(w, h, intArrayOf(255, 255, 255, 255)), 1f, true, "NORMAL", false),
            PsdLayer("Ebene 1", l1, 0.5f, false, "MULTIPLY", false),
            PsdLayer("leer", LayerPixels.EMPTY, 1f, true, "NORMAL", true),
        )
        val merged = px(w, h) { _, _ -> intArrayOf(255, 255, 255, 255) }
        val bo = ByteArrayOutputStream()
        PsdWriter.write(bo, w, h, layers, merged, transparent = false)
        val bytes = bo.toByteArray()
        val d = DataInputStream(ByteArrayInputStream(bytes))
        val sig = ByteArray(4); d.readFully(sig)
        assertEquals("8BPS", String(sig))
        assertEquals(1, d.readShort().toInt())
        d.skipBytes(6)
        assertEquals(3, d.readShort().toInt())
        assertEquals(h, d.readInt()); assertEquals(w, d.readInt())
        assertEquals(8, d.readShort().toInt()); assertEquals(3, d.readShort().toInt())
        assertEquals(0, d.readInt()); assertEquals(0, d.readInt())
        val lmLen = d.readInt()
        val layerInfoLen = d.readInt()
        assertEquals(lmLen, 4 + layerInfoLen + 4)
        assertEquals(3, d.readShort().toInt())
        // first record: bounds and channels
        assertEquals(0, d.readInt()); assertEquals(0, d.readInt()); assertEquals(h, d.readInt()); assertEquals(w, d.readInt())
        assertEquals(4, d.readShort().toInt())
        // merged image starts after the layer section: compression RLE + 3 * h row counts
        val mergedStart = 26 + 4 + 4 + 4 + lmLen
        val m = DataInputStream(ByteArrayInputStream(bytes, mergedStart, bytes.size - mergedStart))
        assertEquals(1, m.readShort().toInt())
        var total = 0
        repeat(3 * h) { total += m.readShort().toInt() }
        assertEquals(bytes.size - mergedStart - 2 - 3 * h * 2, total)
    }
}
