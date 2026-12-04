package com.hannes.canvas

import com.hannes.canvas.engine.IRect
import com.hannes.canvas.engine.SelectOp
import com.hannes.canvas.engine.SelectionMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionMaskTest {
    private fun at(mask: ByteArray, w: Int, x: Int, y: Int) = mask[y * w + x].toInt() and 0xFF

    private fun rasterInto(mask: ByteArray, w: Int, h: Int, pts: FloatArray, op: SelectOp) {
        val (r, cov) = SelectionMask.rasterPolygon(pts, w, h)!!
        SelectionMask.combine(mask, w, r, cov, op)
    }

    @Test
    fun rectangleCoversInsideFullyAndOutsideNot() {
        val w = 20; val h = 20
        val mask = ByteArray(w * h)
        rasterInto(mask, w, h, SelectionMask.rect(5f, 5f, 15f, 12f), SelectOp.NEW)
        assertEquals(255, at(mask, w, 10, 8))
        assertEquals(255, at(mask, w, 5, 5))
        assertEquals(255, at(mask, w, 14, 11))
        assertEquals(0, at(mask, w, 15, 8))
        assertEquals(0, at(mask, w, 4, 8))
        assertEquals(0, at(mask, w, 10, 12))
        assertEquals(IRect(5, 5, 15, 12), SelectionMask.bounds(mask, w, h))
    }

    @Test
    fun halfPixelEdgeIsAntiAliased() {
        val w = 10; val h = 10
        val mask = ByteArray(w * h)
        rasterInto(mask, w, h, SelectionMask.rect(2.5f, 2f, 7f, 8f), SelectOp.NEW)
        val edge = at(mask, w, 2, 5)
        assertTrue("edge $edge", edge in 120..135)
    }

    @Test
    fun lassoFollowsTheShape() {
        // triangle: (0,0) (20,0) (0,20); (2,2) is inside, (15,15) outside
        val w = 20; val h = 20
        val mask = ByteArray(w * h)
        rasterInto(mask, w, h, floatArrayOf(0f, 0f, 20f, 0f, 0f, 20f), SelectOp.NEW)
        assertEquals(255, at(mask, w, 2, 2))
        assertEquals(0, at(mask, w, 15, 15))
    }

    @Test
    fun addAndSubtract() {
        val w = 20; val h = 20
        val mask = ByteArray(w * h)
        rasterInto(mask, w, h, SelectionMask.rect(0f, 0f, 10f, 10f), SelectOp.NEW)
        rasterInto(mask, w, h, SelectionMask.rect(10f, 0f, 20f, 10f), SelectOp.ADD)
        assertEquals(255, at(mask, w, 15, 5))
        rasterInto(mask, w, h, SelectionMask.rect(5f, 0f, 15f, 10f), SelectOp.SUBTRACT)
        assertEquals(0, at(mask, w, 10, 5))
        assertEquals(255, at(mask, w, 2, 5))
        assertEquals(255, at(mask, w, 17, 5))
    }

    @Test
    fun invertAndShift() {
        val w = 10; val h = 10
        val mask = ByteArray(w * h)
        rasterInto(mask, w, h, SelectionMask.rect(0f, 0f, 2f, 2f), SelectOp.NEW)
        SelectionMask.shift(mask, w, h, 3, 4)
        assertEquals(255, at(mask, w, 3, 4))
        assertEquals(0, at(mask, w, 0, 0))
        assertEquals(IRect(3, 4, 5, 6), SelectionMask.bounds(mask, w, h))
        SelectionMask.invert(mask)
        assertEquals(0, at(mask, w, 3, 4))
        assertEquals(255, at(mask, w, 0, 0))
    }

    @Test
    fun featherSoftensTheEdgeOnly() {
        val w = 60; val h = 60
        val mask = ByteArray(w * h)
        rasterInto(mask, w, h, SelectionMask.rect(10f, 10f, 50f, 50f), SelectOp.NEW)
        SelectionMask.feather(mask, w, h, IRect(0, 0, w, h), 6)
        assertEquals(255, at(mask, w, 30, 30))
        val edge = at(mask, w, 10, 30)
        assertTrue("edge $edge", edge in 80..175)
        assertTrue(at(mask, w, 7, 30) in 1..120)
        assertEquals(0, at(mask, w, 0, 30))
    }

    @Test
    fun limitWeightsAnEditBySelection() {
        val w = 2
        val mask = byteArrayOf(0, 255.toByte())
        val before = ByteArray(8)
        val after = ByteArray(8) { 200.toByte() }
        SelectionMask.limit(before, after, mask, w, IRect(0, 0, 2, 1))
        assertEquals(0, after[0].toInt() and 0xFF)
        assertEquals(200, after[4].toInt() and 0xFF)
    }

    @Test
    fun emptyMaskHasNoBounds() {
        assertNull(SelectionMask.bounds(ByteArray(16), 4, 4))
        assertNotNull(SelectionMask.ellipse(0f, 0f, 10f, 10f))
    }

    @Test
    fun solidifyEdgesFillsPartialEdgeWithoutGrowing() {
        val w = 5; val h = 1
        val m = byteArrayOf(0, 100, -1, -1, 0)
        SelectionMask.solidifyEdges(m, w, h)
        assertEquals(0, at(m, w, 0, 0))
        assertEquals(255, at(m, w, 1, 0))
        assertEquals(0, at(m, w, 4, 0))
    }
}
