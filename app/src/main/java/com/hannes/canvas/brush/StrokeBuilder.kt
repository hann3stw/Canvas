package com.hannes.canvas.brush

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Input sample in document coordinates. Pressure already mapped through the curve. */
data class InputPoint(
    val x: Float,
    val y: Float,
    val pressure: Float,
    /** 0 = pen perpendicular, PI/2 = flat. */
    val tilt: Float,
    val orientation: Float,
    val timeMs: Double,
)

/** Packed list of dabs: x, y, radius, alpha, angle. */
class DabBuffer(initial: Int = 256) {
    var data = FloatArray(initial * STRIDE)
        private set
    var count = 0
        private set

    fun add(x: Float, y: Float, r: Float, a: Float, angle: Float) {
        val o = count * STRIDE
        if (o + STRIDE > data.size) data = data.copyOf(data.size * 2)
        data[o] = x; data[o + 1] = y; data[o + 2] = r; data[o + 3] = a; data[o + 4] = angle
        count++
    }

    fun clear() { count = 0 }

    fun snapshot(): DabBuffer = DabBuffer(max(count, 1)).also { b ->
        System.arraycopy(data, 0, b.data, 0, count * STRIDE)
        b.count = count
    }

    companion object { const val STRIDE = 5 }
}

/**
 * Converts raw stylus samples into evenly spaced dabs:
 * stabilization (time-based exponential smoothing) -> Catmull-Rom interpolation
 * -> spacing walk with pressure / tilt dynamics.
 */
class StrokeBuilder {
    private class State {
        var hasStab = false
        var sx = 0f; var sy = 0f; var sp = 0f; var st = 0f
        var lastTime = 0.0
        val cp = FloatArray(4 * 4) // up to 4 control points: x, y, p, t
        var cpCount = 0
        var distToNext = 0f
        var rng = 1234567

        fun copyFrom(o: State) {
            hasStab = o.hasStab; sx = o.sx; sy = o.sy; sp = o.sp; st = o.st
            lastTime = o.lastTime
            System.arraycopy(o.cp, 0, cp, 0, cp.size)
            cpCount = o.cpCount; distToNext = o.distToNext; rng = o.rng
        }
    }

    private var brush: Brush = BrushPresets.pen
    private var baseRadius = 4f
    private var smoothing = 0f
    private val state = State()
    private val saved = State()
    private var out: DabBuffer = DabBuffer()

    fun begin(brush: Brush, sizePx: Float, smoothingOverride: Float? = null) {
        this.brush = brush
        baseRadius = max(0.5f, sizePx / 2f)
        smoothing = (smoothingOverride ?: brush.smoothing).coerceIn(0f, 1f)
        state.hasStab = false
        state.cpCount = 0
        state.distToNext = 0f
        state.rng = 1234567
    }

    /** Adds a sample; resulting dabs are appended to [dst]. */
    fun add(p: InputPoint, dst: DabBuffer) {
        out = dst
        stabilizeAndPush(p)
    }

    /** Finishes the stroke at the last raw sample. */
    fun end(last: InputPoint?, dst: DabBuffer) {
        out = dst
        if (last != null && state.hasStab) {
            // Catch up to the real pen position (stabilizer lag).
            pushControl(last.x, last.y, last.pressure, last.tilt)
        }
        flushTail()
    }

    /** Dabs for predicted samples without altering the stroke state. */
    fun predict(points: List<InputPoint>, dst: DabBuffer) {
        if (points.isEmpty() || !state.hasStab) return
        saved.copyFrom(state)
        out = dst
        for (p in points) stabilizeAndPush(p)
        val last = points.last()
        pushControl(last.x, last.y, last.pressure, last.tilt)
        flushTail()
        state.copyFrom(saved)
    }

    private fun stabilizeAndPush(p: InputPoint) {
        val s = state
        if (!s.hasStab) {
            s.hasStab = true
            s.sx = p.x; s.sy = p.y; s.sp = p.pressure; s.st = p.tilt
            s.lastTime = p.timeMs
            pushControl(s.sx, s.sy, s.sp, s.st)
            // First dab right at the pen-down location so taps leave a mark.
            placeDab(s.sx, s.sy, s.sp, s.st)
            s.distToNext = spacingAt(s.sp, s.st)
            return
        }
        val dt = max(0.5, p.timeMs - s.lastTime)
        s.lastTime = p.timeMs
        val tau = 110.0 * smoothing * smoothing
        val k = if (tau <= 0.01) 1f else (1.0 - exp(-dt / tau)).toFloat()
        val kp = if (tau <= 0.01) 1f else (1.0 - exp(-dt / (tau * 0.35 + 0.01))).toFloat()
        s.sx += (p.x - s.sx) * k
        s.sy += (p.y - s.sy) * k
        s.sp += (p.pressure - s.sp) * kp
        s.st += (p.tilt - s.st) * kp
        pushControl(s.sx, s.sy, s.sp, s.st)
    }

    private fun pushControl(x: Float, y: Float, p: Float, t: Float) {
        val s = state
        if (s.cpCount > 0) {
            val o = (s.cpCount - 1) * 4
            if (hypot(x - s.cp[o], y - s.cp[o + 1]) < 0.6f) {
                // Too close: just update pressure / tilt of the last point.
                s.cp[o + 2] = p; s.cp[o + 3] = t
                return
            }
        }
        if (s.cpCount == 4) {
            System.arraycopy(s.cp, 4, s.cp, 0, 12)
            s.cpCount = 3
        }
        val o = s.cpCount * 4
        s.cp[o] = x; s.cp[o + 1] = y; s.cp[o + 2] = p; s.cp[o + 3] = t
        s.cpCount++
        if (s.cpCount >= 3) {
            val n = s.cpCount
            val i0 = if (n >= 4) n - 4 else n - 3
            renderSegment(i0, n - 3, n - 2, n - 1)
        }
    }

    private fun flushTail() {
        val n = state.cpCount
        if (n >= 2) renderSegment(if (n >= 3) n - 3 else n - 2, n - 2, n - 1, n - 1)
    }

    private val tmp = FloatArray(4)

    private fun catmull(i0: Int, i1: Int, i2: Int, i3: Int, t: Float, r: FloatArray) {
        val c = state.cp
        val t2 = t * t
        val t3 = t2 * t
        for (k in 0..1) {
            val p0 = c[i0 * 4 + k]; val p1 = c[i1 * 4 + k]; val p2 = c[i2 * 4 + k]; val p3 = c[i3 * 4 + k]
            r[k] = 0.5f * ((2 * p1) + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 +
                (-p0 + 3 * p1 - 3 * p2 + p3) * t3)
        }
        r[2] = c[i1 * 4 + 2] + (c[i2 * 4 + 2] - c[i1 * 4 + 2]) * t
        r[3] = c[i1 * 4 + 3] + (c[i2 * 4 + 3] - c[i1 * 4 + 3]) * t
    }

    private fun renderSegment(i0: Int, i1: Int, i2: Int, i3: Int) {
        val c = state.cp
        val len = hypot(c[i2 * 4] - c[i1 * 4], c[i2 * 4 + 1] - c[i1 * 4 + 1])
        val steps = ceil(len / 1.5f).toInt().coerceIn(1, 96)
        var px = c[i1 * 4]; var py = c[i1 * 4 + 1]; var pp = c[i1 * 4 + 2]; var pt = c[i1 * 4 + 3]
        for (s in 1..steps) {
            catmull(i0, i1, i2, i3, s / steps.toFloat(), tmp)
            walk(px, py, pp, pt, tmp[0], tmp[1], tmp[2], tmp[3])
            px = tmp[0]; py = tmp[1]; pp = tmp[2]; pt = tmp[3]
        }
    }

    private fun walk(ax: Float, ay: Float, ap: Float, at: Float, bx: Float, by: Float, bp: Float, bt: Float) {
        val len = hypot(bx - ax, by - ay)
        if (len <= 0f) return
        var pos = 0f
        var guard = 0
        while (state.distToNext <= len - pos && guard < 4096) {
            pos += state.distToNext
            val f = pos / len
            val x = ax + (bx - ax) * f
            val y = ay + (by - ay) * f
            val p = ap + (bp - ap) * f
            val t = at + (bt - at) * f
            placeDab(x, y, p, t)
            state.distToNext = spacingAt(p, t)
            guard++
        }
        state.distToNext -= (len - pos)
    }

    private fun radiusAt(p: Float, tilt: Float): Float {
        val b = brush
        val ps = b.pressureSize.coerceIn(0f, 1f)
        val tiltN = (tilt / (PI / 2).toFloat()).coerceIn(0f, 1f)
        val sizeF = (1f - ps + ps * p) * (1f + b.tiltSize * tiltN * 2f)
        return max(0.35f, baseRadius * sizeF)
    }

    private fun spacingAt(p: Float, t: Float): Float =
        max(0.35f, brush.spacing * 2f * radiusAt(p, t))

    private fun nextRandom(): Float {
        var x = state.rng
        x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
        state.rng = x
        return (x and 0xFFFFFF) / 16777215f
    }

    private fun placeDab(x: Float, y: Float, p: Float, tilt: Float) {
        val b = brush
        val r = radiusAt(p, tilt)
        val po = b.pressureOpacity.coerceIn(0f, 1f)
        val tiltN = (tilt / (PI / 2).toFloat()).coerceIn(0f, 1f)
        var a = b.flow * (1f - po + po * p) * (1f - b.tiltOpacity * tiltN)
        var rr = r
        if (rr < 1f) {
            // Sub-pixel tips: keep the visual weight via alpha.
            a *= rr * rr
            rr = 1f
        }
        var dx = x
        var dy = y
        if (b.scatter > 0f) {
            dx += (nextRandom() - 0.5f) * 2f * b.scatter * r * 2f
            dy += (nextRandom() - 0.5f) * 2f * b.scatter * r * 2f
        }
        out.add(dx, dy, rr, min(1f, a), 0f)
    }
}
