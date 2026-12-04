package com.hannes.canvas

import com.hannes.canvas.engine.FloodFill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class FloodFillTest {
    /** w x h white image with a black 1 px ring (closed square) from 2..7. */
    private fun ring(w: Int = 10, h: Int = 10): ByteArray {
        val px = ByteArray(w * h * 4) { 0xFF.toByte() }
        for (y in 2..7) for (x in 2..7) {
            if (x == 2 || x == 7 || y == 2 || y == 7) {
                val o = (y * w + x) * 4
                px[o] = 0; px[o + 1] = 0; px[o + 2] = 0
            }
        }
        return px
    }

    @Test
    fun fillsInsideClosedShapeOnly() {
        val r = FloodFill.run(ring(), 10, 10, 5, 5, tolerance = 10, expand = 0)
        assertNotNull(r)
        r!!
        assertEquals(3, r.rect.left); assertEquals(3, r.rect.top)
        assertEquals(7, r.rect.right); assertEquals(7, r.rect.bottom)
        assertEquals(16, r.mask.count { it == FloodFill.CORE })
    }

    @Test
    fun outsideFillDoesNotLeakIn() {
        val r = FloodFill.run(ring(), 10, 10, 0, 0, tolerance = 10, expand = 0)!!
        // 100 px - 20 ring - 16 inside
        assertEquals(64, r.mask.count { it == FloodFill.CORE })
    }

    @Test
    fun expandAddsRimUnderTheLine() {
        val r = FloodFill.run(ring(), 10, 10, 5, 5, tolerance = 10, expand = 1)!!
        assertEquals(16, r.mask.count { it == FloodFill.CORE })
        assertEquals(20, r.mask.count { it == FloodFill.RIM }) // the ring itself
    }

    @Test
    fun rimPaintsBehindExistingPaint() {
        // one opaque black pixel (rim) and one transparent pixel (rim) and one core pixel
        val dst = byteArrayOf(0, 0, 0, -1, 0, 0, 0, 0, 10, 10, 10, -1)
        FloodFill.apply(dst, byteArrayOf(FloodFill.RIM, FloodFill.RIM, FloodFill.CORE), 0xFF0000, alphaLock = false)
        assertEquals(0, dst[0].toInt() and 0xFF)        // line stays black
        assertEquals(255, dst[4].toInt() and 0xFF)      // empty rim gets the color
        assertEquals(255, dst[8].toInt() and 0xFF)      // core recolored
        assertEquals(0, dst[9].toInt() and 0xFF)
    }

    @Test
    fun alphaLockKeepsAlpha() {
        val dst = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 128.toByte())
        FloodFill.apply(dst, byteArrayOf(FloodFill.CORE, FloodFill.CORE), 0x00FF00, alphaLock = true)
        assertEquals(0, dst[3].toInt() and 0xFF)
        assertEquals(128, dst[7].toInt() and 0xFF)
        assertEquals(128, dst[5].toInt() and 0xFF)
    }
}
