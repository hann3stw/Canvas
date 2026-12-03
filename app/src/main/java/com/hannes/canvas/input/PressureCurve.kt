package com.hannes.canvas.input

import kotlin.math.abs

/**
 * Pressure response curve: cubic Bezier from (0,0) to (1,1) with two
 * user-adjustable control points. Evaluated through a lookup table.
 */
data class PressureCurve(
    val x1: Float, val y1: Float,
    val x2: Float, val y2: Float,
) {
    private val lut: FloatArray by lazy { buildLut() }

    fun map(pressure: Float): Float {
        val p = pressure.coerceIn(0f, 1f) * (LUT_SIZE - 1)
        val i = p.toInt().coerceAtMost(LUT_SIZE - 2)
        val f = p - i
        return lut[i] + (lut[i + 1] - lut[i]) * f
    }

    private fun bez(a: Float, b: Float, t: Float): Float {
        val u = 1 - t
        return 3 * u * u * t * a + 3 * u * t * t * b + t * t * t
    }

    /** y for a given x (solve x(t) = x by bisection). */
    fun evaluate(x: Float): Float {
        var lo = 0f
        var hi = 1f
        var t = x
        repeat(30) {
            t = (lo + hi) / 2
            val bx = bez(x1, x2, t)
            if (abs(bx - x) < 1e-5f) return bez(y1, y2, t).coerceIn(0f, 1f)
            if (bx < x) lo = t else hi = t
        }
        return bez(y1, y2, t).coerceIn(0f, 1f)
    }

    private fun buildLut() = FloatArray(LUT_SIZE) { evaluate(it / (LUT_SIZE - 1f)) }

    fun encode(): String = "$x1;$y1;$x2;$y2"

    companion object {
        private const val LUT_SIZE = 256
        val DEFAULT = PressureCurve(0.25f, 0.25f, 0.75f, 0.75f)
        val SOFT = PressureCurve(0.1f, 0.45f, 0.5f, 0.95f)
        val FIRM = PressureCurve(0.5f, 0.05f, 0.9f, 0.55f)

        fun decode(s: String): PressureCurve? = runCatching {
            val p = s.split(';').map { it.toFloat() }
            PressureCurve(p[0], p[1], p[2], p[3])
        }.getOrNull()
    }
}
