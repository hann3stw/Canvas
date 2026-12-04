package com.hannes.canvas.brush

import kotlin.math.PI
import kotlin.math.atan2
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
 * -> spacing walk with pressure / tilt / jitter dynamics.
 */
class StrokeBuilder {
    private class State {
        var hasStab = false
        var sx = 0f; var sy = 0f; var sp = 0f; var st = 0f; var so = 0f
        var lastTime = 0.0
        val cp = FloatArray(4 * CP)
        var cpCount = 0
        var distToNext = 0f
        var rng = 1234567
        var dir = 0f

        fun copyFrom(o: State) {
            hasStab = o.hasStab; sx = o.sx; sy = o.sy; sp = o.sp; st = o.st; so = o.so
            lastTime = o.lastTime
            System.arraycopy(o.cp, 0, cp, 0, cp.size)
            cpCount = o.cpCount; distToNext = o.distToNext; rng = o.rng; dir = o.dir
        }
    }

    private var brush: Brush = BuiltinBrushes.ink
    private var baseRadius = 4f
    private var smoothing = 0f
    private val state = State()
    private val saved = State()
    private var out: DabBuffer = DabBuffer()

    fun begin(brush: Brush, sizePx: Float, smoothingOverride: Float? = null, seed: Int = 1234567) {
        this.brush = brush
        baseRadius = max(0.5f, sizePx / 2f)
        smoothing = (smoothingOverride ?: brush.smoothing).coerceIn(0f, 1f)
        state.hasStab = false
        state.cpCount = 0
        state.distToNext = 0f
        state.rng = if (seed == 0) 1 else seed
        state.dir = 0f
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
            pushControl(last.x, last.y, last.pressure, last.tilt, last.orientation)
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
        pushControl(last.x, last.y, last.pressure, last.tilt, last.orientation)
        flushTail()
        state.copyFrom(saved)
    }

    private fun stabilizeAndPush(p: InputPoint) {
        val s = state
        if (!s.hasStab) {
            s.hasStab = true
            s.sx = p.x; s.sy = p.y; s.sp = p.pressure; s.st = p.tilt; s.so = p.orientation
            s.lastTime = p.timeMs
            pushControl(s.sx, s.sy, s.sp, s.st, s.so)
            // First dab right at the pen-down location so taps leave a mark.
            placeDab(s.sx, s.sy, s.sp, s.st, s.so)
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
        s.so = p.orientation
        pushControl(s.sx, s.sy, s.sp, s.st, s.so)
    }

    private fun pushControl(x: Float, y: Float, p: Float, t: Float, o: Float) {
        val s = state
        if (s.cpCount > 0) {
            val i = (s.cpCount - 1) * CP
            if (hypot(x - s.cp[i], y - s.cp[i + 1]) < 0.6f) {
                // Too close: just update pressure / tilt of the last point.
                s.cp[i + 2] = p; s.cp[i + 3] = t; s.cp[i + 4] = o
                return
            }
        }
        if (s.cpCount == 4) {
            System.arraycopy(s.cp, CP, s.cp, 0, 3 * CP)
            s.cpCount = 3
        }
        val i = s.cpCount * CP
        s.cp[i] = x; s.cp[i + 1] = y; s.cp[i + 2] = p; s.cp[i + 3] = t; s.cp[i + 4] = o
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
            val p0 = c[i0 * CP + k]; val p1 = c[i1 * CP + k]; val p2 = c[i2 * CP + k]; val p3 = c[i3 * CP + k]
            r[k] = 0.5f * ((2 * p1) + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 +
                (-p0 + 3 * p1 - 3 * p2 + p3) * t3)
        }
        r[2] = c[i1 * CP + 2] + (c[i2 * CP + 2] - c[i1 * CP + 2]) * t
        r[3] = c[i1 * CP + 3] + (c[i2 * CP + 3] - c[i1 * CP + 3]) * t
    }

    private fun renderSegment(i0: Int, i1: Int, i2: Int, i3: Int) {
        val c = state.cp
        val len = hypot(c[i2 * CP] - c[i1 * CP], c[i2 * CP + 1] - c[i1 * CP + 1])
        val steps = ceil(len / 1.5f).toInt().coerceIn(1, 96)
        val orient = c[i2 * CP + 4]
        var px = c[i1 * CP]; var py = c[i1 * CP + 1]; var pp = c[i1 * CP + 2]; var pt = c[i1 * CP + 3]
        for (s in 1..steps) {
            catmull(i0, i1, i2, i3, s / steps.toFloat(), tmp)
            walk(px, py, pp, pt, tmp[0], tmp[1], tmp[2], tmp[3], orient)
            px = tmp[0]; py = tmp[1]; pp = tmp[2]; pt = tmp[3]
        }
    }

    private fun walk(
        ax: Float, ay: Float, ap: Float, at: Float,
        bx: Float, by: Float, bp: Float, bt: Float, orient: Float,
    ) {
        val len = hypot(bx - ax, by - ay)
        if (len <= 0f) return
        state.dir = atan2(by - ay, bx - ax)
        var pos = 0f
        var guard = 0
        while (state.distToNext <= len - pos && guard < 4096) {
            pos += state.distToNext
            val f = pos / len
            val x = ax + (bx - ax) * f
            val y = ay + (by - ay) * f
            val p = ap + (bp - ap) * f
            val t = at + (bt - at) * f
            placeDab(x, y, p, t, orient)
            state.distToNext = spacingAt(p, t)
            guard++
        }
        state.distToNext -= (len - pos)
    }

    private fun radiusAt(p: Float, tilt: Float): Float {
        val b = brush
        val ps = b.pressureSize.coerceIn(0f, 1f)
        val tiltN = (tilt / (PI / 2).toFloat()).coerceIn(0f, 1f)
        val sizeF = (1f - ps + ps * p) * (1f + b.tiltSize * tiltN)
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

    private fun placeDab(x: Float, y: Float, p: Float, tilt: Float, orientation: Float) {
        val b = brush
        var r = radiusAt(p, tilt)
        if (b.sizeJitter > 0f) r = max(0.35f, r * (1f + (nextRandom() - 0.5f) * 2f * b.sizeJitter))
        val po = b.pressureOpacity.coerceIn(0f, 1f)
        val tiltN = (tilt / (PI / 2).toFloat()).coerceIn(0f, 1f)
        var a = b.flow * (1f - po + po * p) * (1f - b.tiltOpacity * tiltN)
        if (b.opacityJitter > 0f) a *= 1f - nextRandom() * b.opacityJitter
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
        var angle = Math.toRadians(b.angle.toDouble()).toFloat()
        when (b.rotationMode) {
            RotationMode.DIRECTION -> angle += state.dir
            RotationMode.PEN -> angle += orientation
            RotationMode.FIXED -> Unit
        }
        if (b.rotationJitter > 0f) {
            angle += Math.toRadians(((nextRandom() - 0.5f) * 2f * b.rotationJitter).toDouble()).toFloat()
        }
        out.add(dx, dy, rr, min(1f, a), angle)
    }

    private companion object {
        /** Floats per control point: x, y, pressure, tilt, orientation. */
        const val CP = 5
    }
}
