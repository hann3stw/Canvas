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

    /** A 40 x 40 ring like a grainy pencil line: 3 px wide with 1 px holes straight through. */
    private fun grainyRing(): ByteArray {
        val w = 40
        val px = ByteArray(w * w * 4) { 0xFF.toByte() }
        for (y in 0 until w) for (x in 0 until w) {
            val d = maxOf(kotlin.math.abs(x - 20), kotlin.math.abs(y - 20))
            if (d in 12..14 && x % 6 != 0 && y % 6 != 0) {
                val o = (y * w + x) * 4
                px[o] = 0; px[o + 1] = 0; px[o + 2] = 0
            }
        }
        return px
    }

    @Test
    fun grainyLineLeaksWithoutGapClosing() {
        val r = FloodFill.run(grainyRing(), 40, 40, 20, 20, tolerance = 10, expand = 0, gap = 0)!!
        assertEquals(0, r.rect.left) // leaked to the border
    }

    @Test
    fun gapClosingKeepsFillInsideGrainyLine() {
        val r = FloodFill.run(grainyRing(), 40, 40, 20, 20, tolerance = 10, expand = 1, gap = 2)!!
        // inside is 9..31, the ring 6..8 / 32..34; with gap + expand it reaches into the line only
        assert(r.rect.left >= 6) { "left ${r.rect.left}" }
        assert(r.rect.right <= 35) { "right ${r.rect.right}" }
        // the whole inside is covered
        val inside = (23 * 23)
        assert(r.mask.count { it != 0.toByte() } >= inside)
    }

    @Test
    fun narrowSpotStillFillsWithSmallerGap() {
        // tap inside a 3 px wide channel: gap 4 would block the seed, so it falls back
        val w = 20
        val px = ByteArray(w * w * 4) { 0xFF.toByte() }
        for (y in 0 until w) for (x in 0 until w) if (x == 8 || x == 12) {
            val o = (y * w + x) * 4; px[o] = 0; px[o + 1] = 0; px[o + 2] = 0
        }
        val r = FloodFill.run(px, w, w, 10, 10, tolerance = 10, expand = 0, gap = 4)!!
        assertEquals(9, r.rect.left); assertEquals(12, r.rect.right)
    }

    @Test
    fun wandRimStaysOutOfTheLines() {
        val r = FloodFill.run(ring(), 10, 10, 5, 5, tolerance = 10, expand = 2, gap = 1, rimIntoBarrier = false)!!
        // inside only: the ring pixels are never part of the result
        assertEquals(16, r.mask.count { it != 0.toByte() })
    }

    @Test
    fun wandTakesTheSoftEdgeOfAStroke() {
        // transparent 7 x 1 row: opaque red core, half transparent red edge, empty outside
        val px = ByteArray(7 * 4)
        fun put(x: Int, r: Int, a: Int) { px[x * 4] = r.toByte(); px[x * 4 + 3] = a.toByte() }
        put(2, 128, 128); put(3, 255, 255); put(4, 128, 128); put(5, 40, 40)
        val r = FloodFill.run(px, 7, 1, 3, 0, tolerance = 20, expand = 0, gap = 4, rimIntoBarrier = false)!!
        val sel = (0 until 7).filter { x -> x - r.rect.left in 0 until r.rect.width && r.mask[x - r.rect.left] != 0.toByte() }
        assertEquals(listOf(2, 3, 4, 5), sel)
        // seed on the transparent outside: the stroke and its edge are not taken
        val o = FloodFill.run(px, 7, 1, 0, 0, tolerance = 20, expand = 0, gap = 4, rimIntoBarrier = false)!!
        val sel2 = (0 until 7).filter { x -> x - o.rect.left in 0 until o.rect.width && o.mask[x - o.rect.left] != 0.toByte() }
        assertEquals(listOf(0, 1), sel2)
    }

    @Test
    fun wandOnEmptyAreaLeavesEvenFaintPaintOut() {
        val px = ByteArray(6 * 4)
        px[2 * 4 + 3] = 30   // faint edge, within a high tolerance
        px[3 * 4 + 3] = -1   // the stroke
        val r = FloodFill.run(px, 6, 1, 0, 0, tolerance = 80, expand = 0, gap = 0, rimIntoBarrier = false)!!
        val sel = (0 until 6).filter { x -> x - r.rect.left in 0 until r.rect.width && r.mask[x - r.rect.left] != 0.toByte() }
        assertEquals(listOf(0, 1), sel)
        // the fill tool keeps its tolerance there
        val f = FloodFill.run(px, 6, 1, 0, 0, tolerance = 80, expand = 0, gap = 0)!!
        assertEquals(3, f.mask.count { it == FloodFill.CORE })
    }

    @Test
    fun wandOnBareBackgroundColorLeavesEvenFaintPaintOut() {
        // opaque white background (all layers): a light grey stroke edge, then the stroke
        val px = ByteArray(6 * 4) { -1 }
        for (k in 0..2) { px[2 * 4 + k] = 230.toByte(); px[3 * 4 + k] = 0 }
        val r = FloodFill.run(px, 6, 1, 0, 0, tolerance = 80, expand = 0, gap = 0, rimIntoBarrier = false,
            emptyColor = 0xFFFFFFFF.toInt())!!
        val sel = (0 until 6).filter { x -> x - r.rect.left in 0 until r.rect.width && r.mask[x - r.rect.left] != 0.toByte() }
        assertEquals(listOf(0, 1), sel)
    }
}
