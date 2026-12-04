package com.hannes.canvas

import com.hannes.canvas.brush.BuiltinBrushes
import com.hannes.canvas.brush.DabBuffer
import com.hannes.canvas.brush.InputPoint
import com.hannes.canvas.brush.StrokeBuilder
import com.hannes.canvas.input.PressureCurve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class StrokeBuilderTest {
    private fun line(n: Int, dx: Float, t0: Double = 0.0) =
        (0 until n).map { InputPoint(10f + it * dx, 50f, 0.8f, 0f, 0f, t0 + it * 4.0) }

    @Test
    fun evenSpacingAlongLine() {
        val b = StrokeBuilder()
        val out = DabBuffer()
        b.begin(BuiltinBrushes.ink.copy(smoothing = 0f), 20f)
        val pts = line(50, 3f)
        pts.forEach { b.add(it, out) }
        b.end(pts.last(), out)
        assertTrue(out.count > 50)
        var maxGap = 0f
        for (i in 1 until out.count) {
            val o = i * DabBuffer.STRIDE
            val p = (i - 1) * DabBuffer.STRIDE
            maxGap = maxOf(maxGap, hypot(out.data[o] - out.data[p], out.data[o + 1] - out.data[p + 1]))
        }
        // spacing 6% of diameter (~20 * 0.83 pressure) -> ~1px, never big holes
        assertTrue("max gap $maxGap", maxGap < 2.5f)
        val last = (out.count - 1) * DabBuffer.STRIDE
        assertEquals(10f + 49 * 3f, out.data[last], 2f)
    }

    @Test
    fun predictionDoesNotChangeState() {
        val a = StrokeBuilder()
        val b = StrokeBuilder()
        val outA = DabBuffer()
        val outB = DabBuffer()
        a.begin(BuiltinBrushes.ink, 10f); b.begin(BuiltinBrushes.ink, 10f)
        val pts = line(30, 2f)
        pts.take(15).forEach { a.add(it, outA); b.add(it, outB) }
        a.predict(line(5, 2f, 60.0).map { it.copy(x = it.x + 30f) }, DabBuffer())
        pts.drop(15).forEach { a.add(it, outA); b.add(it, outB) }
        assertEquals(outB.count, outA.count)
        for (i in 0 until outA.count * DabBuffer.STRIDE) assertEquals(outB.data[i], outA.data[i], 1e-4f)
    }

    @Test
    fun predictionDoesNotChangeJitteredState() {
        for (brush in BuiltinBrushes.all) {
            val a = StrokeBuilder()
            val b = StrokeBuilder()
            val outA = DabBuffer()
            val outB = DabBuffer()
            a.begin(brush, 30f); b.begin(brush, 30f)
            val pts = line(40, 2f)
            pts.take(20).forEach { a.add(it, outA); b.add(it, outB) }
            a.predict(line(5, 2f, 80.0).map { it.copy(x = it.x + 40f) }, DabBuffer())
            pts.drop(20).forEach { a.add(it, outA); b.add(it, outB) }
            assertEquals(brush.id, outB.count, outA.count)
            for (i in 0 until outA.count * DabBuffer.STRIDE) assertEquals(brush.id, outB.data[i], outA.data[i], 1e-4f)
        }
    }

    @Test
    fun tapLeavesDot() {
        val b = StrokeBuilder()
        val out = DabBuffer()
        b.begin(BuiltinBrushes.ink, 10f)
        val p = InputPoint(5f, 5f, 0.5f, 0f, 0f, 0.0)
        b.add(p, out)
        b.end(p, out)
        assertTrue(out.count >= 1)
    }

    @Test
    fun pressureCurveEndpoints() {
        for (c in listOf(PressureCurve.DEFAULT, PressureCurve.SOFT, PressureCurve.FIRM)) {
            assertEquals(0f, c.map(0f), 0.01f)
            assertEquals(1f, c.map(1f), 0.01f)
        }
        assertEquals(0.5f, PressureCurve.DEFAULT.map(0.5f), 0.02f)
        assertTrue(PressureCurve.SOFT.map(0.3f) > 0.3f)
        assertTrue(PressureCurve.FIRM.map(0.3f) < 0.3f)
    }
}
