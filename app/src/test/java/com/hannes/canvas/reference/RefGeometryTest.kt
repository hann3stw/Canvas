package com.hannes.canvas.reference

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RefGeometryTest {
    private fun map(m: FloatArray, x: Float, y: Float) =
        floatArrayOf(m[0] * x + m[1] * y + m[2], m[3] * x + m[4] * y + m[5])

    @Test
    fun fitOnCanvasCentersAndNeverEnlarges() {
        val small = RefGeometry.fitOnCanvas(100, 50, 1000, 800)
        assertArrayEquals(floatArrayOf(1f, 0f, 450f, 0f, 1f, 375f), small, 1e-4f)
        val big = RefGeometry.fitOnCanvas(4000, 1000, 1000, 800)
        assertEquals(0.2f, big[0], 1e-5f) // 80 % of the width
        val c = map(big, 2000f, 500f)
        assertEquals(500f, c[0], 1e-3f)
        assertEquals(400f, c[1], 1e-3f)
    }

    @Test
    fun thenAppliesSecondMapAfterFirst() {
        val m = floatArrayOf(2f, 0f, 10f, 0f, 2f, 20f)
        val a = floatArrayOf(0f, -1f, 5f, 1f, 0f, 0f) // rotate 90° then move
        val r = RefGeometry.then(m, a)
        val p = map(m, 3f, 4f)
        assertArrayEquals(map(a, p[0], p[1]), map(r, 3f, 4f), 1e-4f)
    }

    @Test
    fun invertPointUndoesTheMap() {
        val m = floatArrayOf(0.5f, -0.3f, 100f, 0.2f, 0.7f, -40f)
        val p = map(m, 37f, 81f)
        val back = RefGeometry.invertPoint(m, p[0], p[1])
        assertNotNull(back)
        assertArrayEquals(floatArrayOf(37f, 81f), back, 1e-3f)
        assertNull(RefGeometry.invertPoint(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f), 3f, 3f))
    }

    @Test
    fun imagePixelHonorsFitZoomPanAndFlip() {
        // 200x100 image in a 400x400 box: scale 2, image spans y 100..300
        assertArrayEquals(intArrayOf(0, 0), RefGeometry.imagePixel(0.5f, 100.5f, 400f, 400f, 200, 100, 1f, 0f, 0f, false))
        assertNull(RefGeometry.imagePixel(10f, 50f, 400f, 400f, 200, 100, 1f, 0f, 0f, false))
        assertArrayEquals(intArrayOf(199, 0), RefGeometry.imagePixel(0.5f, 100.5f, 400f, 400f, 200, 100, 1f, 0f, 0f, true))
        // moved right by 20 px
        assertArrayEquals(intArrayOf(0, 0), RefGeometry.imagePixel(20.5f, 100.5f, 400f, 400f, 200, 100, 1f, 20f, 0f, false))
    }

    @Test
    fun zoomKeepsThePointUnderTheFingers() {
        val box = 400f
        val before = RefGeometry.imagePixel(300f, 220f, box, box, 200, 100, 1f, 0f, 0f, false)!!
        val r = RefGeometry.zoomPan(box, box, 200, 100, 1f, 0f, 0f, 3f, 300f, 220f, 0f, 0f)
        assertEquals(3f, r[0], 1e-5f)
        val after = RefGeometry.imagePixel(300f, 220f, box, box, 200, 100, r[0], r[1], r[2], false)!!
        assertArrayEquals(before, after)
        // zoom is limited
        assertEquals(30f, RefGeometry.zoomPan(box, box, 200, 100, 20f, 0f, 0f, 5f, 0f, 0f, 0f, 0f)[0], 1e-5f)
    }

    @Test
    fun clampWindowKeepsItOnScreen() {
        val w = RefGeometry.clampWindow(RefWindow(900f, -30f, 50f, 2000f), 1000f, 800f, 200f, 150f)
        assertEquals(RefWindow(800f, 0f, 200f, 800f), w)
    }
}
