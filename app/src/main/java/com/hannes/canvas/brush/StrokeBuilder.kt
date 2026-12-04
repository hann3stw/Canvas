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

/** Packed list of dabs: x, y, radius, alpha, angle, red, green, blue, wetness, roundness factor. */
class DabBuffer(initial: Int = 256) {
    var data = FloatArray(initial * STRIDE)
        private set
    var count = 0
        private set

    fun add(
        x: Float, y: Float, r: Float, a: Float, angle: Float,
        cr: Float = 0f, cg: Float = 0f, cb: Float = 0f, wet: Float = 0f, round: Float = 1f,
    ) {
        val o = count * STRIDE
        if (o + STRIDE > data.size) data = data.copyOf(data.size * 2)
        data[o] = x; data[o + 1] = y; data[o + 2] = r; data[o + 3] = a; data[o + 4] = angle
        data[o + 5] = cr; data[o + 6] = cg; data[o + 7] = cb; data[o + 8] = wet; data[o + 9] = round
        count++
    }

    fun clear() { count = 0 }

    fun snapshot(): DabBuffer = DabBuffer(max(count, 1)).also { b ->
        System.arraycopy(data, 0, b.data, 0, count * STRIDE)
        b.count = count
    }

    companion object { const val STRIDE = 10 }
}

/**
 * Converts raw stylus samples into evenly spaced dabs:
 * stabilization (time-based exponential smoothing) -> Catmull-Rom interpolation
 * -> spacing walk with pressure / tilt / speed / jitter / taper / color dynamics.
 */
class StrokeBuilder {
    private class State {
        var hasStab = false
        var sx = 0f; var sy = 0f; var sp = 0f; var st = 0f; var so = 0f
        var lastTime = 0.0
        var rawX = 0f; var rawY = 0f
        var speed = 0f
        val cp = FloatArray(4 * CP)
        var cpCount = 0
        var distToNext = 0f
        var rng = 1234567
        var dir = 0f
        /** Arc length walked so far (document px). */
        var traveled = 0f

        fun copyFrom(o: State) {
            hasStab = o.hasStab; sx = o.sx; sy = o.sy; sp = o.sp; st = o.st; so = o.so
            lastTime = o.lastTime; rawX = o.rawX; rawY = o.rawY; speed = o.speed
            System.arraycopy(o.cp, 0, cp, 0, cp.size)
            cpCount = o.cpCount; distToNext = o.distToNext; rng = o.rng; dir = o.dir
            traveled = o.traveled
        }
    }

    private var brush: Brush = BuiltinBrushes.ink
    private var baseRadius = 4f
    private var smoothing = 0f
    private val state = State()
    private val saved = State()
    private var out: DabBuffer = DabBuffer()
    private var predicting = false

    // stroke color after per-stroke jitter (HSV) and the secondary color (RGB)
    private val strokeHsv = FloatArray(3)
    private val secondaryRgb = FloatArray(3)
    private val baseRgb = FloatArray(3)
    private val tmpHsv = FloatArray(3)
    private val tmpRgb = FloatArray(3)

    // history of the real stroke for the end taper: raw radius, raw alpha, distance
    private val history = DabBuffer(512)
    private var histR = FloatArray(512)
    private var histA = FloatArray(512)
    private var histD = FloatArray(512)

    /** True if [finishedStroke] should replace the live stroke when it ends. */
    val needsEndTaper: Boolean get() = brush.taperEnd > 0f && (brush.taperSize > 0f || brush.taperOpacity > 0f)

    fun begin(
        brush: Brush,
        sizePx: Float,
        smoothingOverride: Float? = null,
        color: Int = 0xFF000000.toInt(),
        secondaryColor: Int = 0xFFFFFFFF.toInt(),
        seed: Int = 1234567,
    ) {
        this.brush = brush
        baseRadius = max(0.5f, sizePx / 2f)
        smoothing = (smoothingOverride ?: brush.smoothing).coerceIn(0f, 1f)
        state.hasStab = false
        state.cpCount = 0
        state.distToNext = 0f
        state.rng = if (seed == 0) 1 else seed
        state.dir = 0f
        state.traveled = 0f
        state.speed = 0f
        history.clear()

        ColorMath.unpack(color, baseRgb)
        ColorMath.unpack(secondaryColor, secondaryRgb)
        ColorMath.rgbToHsv(baseRgb, strokeHsv)
        // per-stroke color jitter
        val b = brush
        if (b.strokeJitterHue > 0f) strokeHsv[0] = ColorMath.wrap01(strokeHsv[0] + (nextRandom() - 0.5f) * b.strokeJitterHue)
        if (b.strokeJitterSaturation > 0f) {
            strokeHsv[1] = (strokeHsv[1] + (nextRandom() - 0.5f) * 2f * b.strokeJitterSaturation).coerceIn(0f, 1f)
        }
        if (b.strokeJitterLightness > 0f) strokeHsv[2] += nextRandom() * b.strokeJitterLightness * (1f - strokeHsv[2])
        if (b.strokeJitterDarkness > 0f) strokeHsv[2] -= nextRandom() * b.strokeJitterDarkness * strokeHsv[2]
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
        predicting = true
        for (p in points) stabilizeAndPush(p)
        val last = points.last()
        pushControl(last.x, last.y, last.pressure, last.tilt, last.orientation)
        flushTail()
        predicting = false
        state.copyFrom(saved)
    }

    /** The complete stroke with the end taper applied (call after [end]). */
    fun finishedStroke(): DabBuffer {
        val n = history.count
        val result = DabBuffer(max(n, 1))
        val total = state.traveled
        val b = brush
        var startLen = b.taperStart * Brush.TAPER_LENGTH_PX
        var endLen = b.taperEnd * Brush.TAPER_LENGTH_PX
        if (startLen + endLen > total && total > 0f) {
            val k = total / (startLen + endLen)
            startLen *= k; endLen *= k
        }
        val d = history.data
        for (i in 0 until n) {
            val o = i * DabBuffer.STRIDE
            val te = if (endLen > 0f) ((total - histD[i]) / endLen).coerceIn(0f, 1f) else 1f
            val f = ease(te)
            var r = histR[i] * (1f - b.taperSize.coerceIn(0f, 1f) * (1f - f))
            var a = histA[i] * (1f - b.taperOpacity.coerceIn(0f, 1f) * (1f - f))
            r = max(0.35f, r)
            if (r < 1f) { a *= r * r; r = 1f }
            result.add(d[o], d[o + 1], r, min(1f, a), d[o + 4], d[o + 5], d[o + 6], d[o + 7], d[o + 8], d[o + 9])
        }
        return result
    }

    private fun stabilizeAndPush(p: InputPoint) {
        val s = state
        if (!s.hasStab) {
            s.hasStab = true
            s.sx = p.x; s.sy = p.y; s.sp = p.pressure; s.st = p.tilt; s.so = p.orientation
            s.lastTime = p.timeMs
            s.rawX = p.x; s.rawY = p.y
            pushControl(s.sx, s.sy, s.sp, s.st, s.so)
            // First dab right at the pen-down location so taps leave a mark.
            placeDab(s.sx, s.sy, s.sp, s.st, s.so)
            s.distToNext = spacingAt(s.sp, s.st)
            return
        }
        val dt = max(0.5, p.timeMs - s.lastTime)
        s.lastTime = p.timeMs
        val rawSpeed = (hypot(p.x - s.rawX, p.y - s.rawY) / dt).toFloat()
        s.speed += (rawSpeed - s.speed) * 0.25f
        s.rawX = p.x; s.rawY = p.y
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
        val start = state.traveled
        while (state.distToNext <= len - pos && guard < 4096) {
            pos += state.distToNext
            val f = pos / len
            state.traveled = start + pos
            val x = ax + (bx - ax) * f
            val y = ay + (by - ay) * f
            val p = ap + (bp - ap) * f
            val t = at + (bt - at) * f
            placeDab(x, y, p, t, orient)
            state.distToNext = spacingAt(p, t)
            guard++
        }
        state.distToNext -= (len - pos)
        state.traveled = start + len
    }

    /**
     * How far the pen lies on its side, 0..1. In a normal writing grip (up to 50° from upright)
     * the tip draws; from there the side of the lead touches more and more, fully at ~60°
     * (about the most a stylus reports).
     */
    private fun tiltNorm(tilt: Float): Float {
        val t = ((tilt - TILT_SIDE_START) / (TILT_SIDE_FULL - TILT_SIDE_START)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun speedNorm() = (state.speed / 4f).coerceIn(0f, 1f)

    private fun radiusAt(p: Float, tilt: Float): Float {
        val b = brush
        val ps = b.pressureSize.coerceIn(0f, 1f)
        val pc = Brush.evalCurve(b.pressureSizeCurve, p)
        val sizeF = (1f - ps + ps * pc) * (1f + b.tiltSize * tiltNorm(tilt)) * (1f - b.speedSize * 0.7f * speedNorm())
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

    private fun ease(t: Float) = t * t * (3f - 2f * t)

    private fun placeDab(x: Float, y: Float, p: Float, tilt: Float, orientation: Float) {
        val b = brush
        val tiltN = tiltNorm(tilt)
        var r = radiusAt(p, tilt)
        if (b.sizeJitter > 0f) r = max(0.35f, r * (1f + (nextRandom() - 0.5f) * 2f * b.sizeJitter))
        val po = b.pressureOpacity.coerceIn(0f, 1f)
        val pc = Brush.evalCurve(b.pressureOpacityCurve, p)
        var a = b.flow * (1f - po + po * pc) * (1f - b.tiltOpacity * tiltN) * (1f - b.speedOpacity * 0.8f * speedNorm())
        if (b.opacityJitter > 0f) a *= 1f - nextRandom() * b.opacityJitter

        // start taper (end taper is applied to the finished stroke)
        if (b.taperStart > 0f) {
            val ts = ease((state.traveled / (b.taperStart * Brush.TAPER_LENGTH_PX)).coerceIn(0f, 1f))
            r *= 1f - b.taperSize.coerceIn(0f, 1f) * (1f - ts)
            a *= 1f - b.taperOpacity.coerceIn(0f, 1f) * (1f - ts)
            r = max(0.35f, r)
        }

        // wet mix: diluted paint is thinner and the brush can run dry
        var wet = 0f
        if (b.wetDilution > 0f) {
            wet = (b.wetDilution * (1f + 0.5f * b.wetPull)).coerceIn(0f, 1f)
            if (b.wetJitter > 0f) wet *= 1f - nextRandom() * b.wetJitter
            a *= 1f - 0.5f * b.wetDilution
        }
        if (b.wetCharge > 0f) {
            a *= (1f - state.traveled / (b.wetCharge * 4000f)).coerceIn(0.05f, 1f)
        }

        dabColor(p, tiltN)

        val n = if (b.shapeCount <= 1) 1 else {
            max(1, (b.shapeCount * (1f - nextRandom() * b.shapeCountJitter) + 0.5f).toInt())
        }
        for (k in 0 until n) {
            var dx = x
            var dy = y
            if (b.scatter > 0f) {
                dx += (nextRandom() - 0.5f) * 2f * b.scatter * r * 2f
                dy += (nextRandom() - 0.5f) * 2f * b.scatter * r * 2f
            }
            var angle = Math.toRadians(b.angle.toDouble()).toFloat()
            // tilted pen: the tip touches with its side, an ellipse along the pen
            val round = if (b.tiltRoundness > 0f) (1f - b.tiltRoundness.coerceIn(0f, 0.95f) * tiltN) else 1f
            when (b.rotationMode) {
                RotationMode.DIRECTION -> angle += state.dir
                RotationMode.PEN -> angle += orientation
                RotationMode.FIXED -> Unit
            }
            if (b.rotationJitter > 0f) {
                angle += Math.toRadians(((nextRandom() - 0.5f) * 2f * b.rotationJitter).toDouble()).toFloat()
            }
            var rr = r
            var aa = a
            if (rr < 1f) {
                // Sub-pixel tips: keep the visual weight via alpha.
                aa *= rr * rr
                rr = 1f
            }
            out.add(dx, dy, rr, min(1f, aa), angle, tmpRgb[0], tmpRgb[1], tmpRgb[2], wet, round)
            if (!predicting) record(r, a)
        }
    }

    private fun record(rawR: Float, rawA: Float) {
        val o = out.count - 1
        if (o < 0) return
        val d = out.data
        val so = o * DabBuffer.STRIDE
        val i = history.count
        history.add(d[so], d[so + 1], d[so + 2], d[so + 3], d[so + 4], d[so + 5], d[so + 6], d[so + 7], d[so + 8], d[so + 9])
        if (i >= histR.size) {
            histR = histR.copyOf(histR.size * 2)
            histA = histA.copyOf(histA.size * 2)
            histD = histD.copyOf(histD.size * 2)
        }
        histR[i] = rawR; histA[i] = rawA; histD[i] = state.traveled
    }

    /** Per-dab color into [tmpRgb]. */
    private fun dabColor(p: Float, tiltN: Float) {
        val b = brush
        if (!b.hasColorDynamics) {
            tmpRgb[0] = baseRgb[0]; tmpRgb[1] = baseRgb[1]; tmpRgb[2] = baseRgb[2]
            return
        }
        val h = tmpHsv
        h[0] = strokeHsv[0]; h[1] = strokeHsv[1]; h[2] = strokeHsv[2]
        val lp = 1f - p // light pressure
        if (b.pressureHue > 0f) h[0] = ColorMath.wrap01(h[0] + lp * b.pressureHue * 0.5f)
        if (b.tiltHue > 0f) h[0] = ColorMath.wrap01(h[0] + tiltN * b.tiltHue * 0.5f)
        if (b.pressureSaturation > 0f) h[1] *= 1f - lp * b.pressureSaturation
        if (b.tiltSaturation > 0f) h[1] *= 1f - tiltN * b.tiltSaturation
        if (b.pressureBrightness > 0f) h[2] *= 1f - lp * b.pressureBrightness
        if (b.tiltBrightness > 0f) h[2] *= 1f - tiltN * b.tiltBrightness
        if (b.colorJitterHue > 0f) h[0] = ColorMath.wrap01(h[0] + (nextRandom() - 0.5f) * b.colorJitterHue)
        if (b.colorJitterSaturation > 0f) h[1] = (h[1] + (nextRandom() - 0.5f) * 2f * b.colorJitterSaturation).coerceIn(0f, 1f)
        if (b.colorJitterLightness > 0f) h[2] += nextRandom() * b.colorJitterLightness * (1f - h[2])
        if (b.colorJitterDarkness > 0f) h[2] -= nextRandom() * b.colorJitterDarkness * h[2]
        ColorMath.hsvToRgb(h, tmpRgb)
        val sec = (p * b.pressureSecondary + tiltN * b.tiltSecondary).coerceIn(0f, 1f)
        if (sec > 0f) for (i in 0..2) tmpRgb[i] += (secondaryRgb[i] - tmpRgb[i]) * sec
    }

    private companion object {
        /** Floats per control point: x, y, pressure, tilt, orientation. */
        const val CP = 5
        /** Pen tilt (radians from upright) where the side of the lead starts / fully touches. */
        const val TILT_SIDE_START = 0.87f // 50°
        const val TILT_SIDE_FULL = 1.05f // 60°
    }
}

/** Small color helpers without android.graphics (usable in unit tests). */
object ColorMath {
    fun unpack(c: Int, out: FloatArray) {
        out[0] = ((c shr 16) and 0xFF) / 255f
        out[1] = ((c shr 8) and 0xFF) / 255f
        out[2] = (c and 0xFF) / 255f
    }

    fun wrap01(h: Float): Float = h - kotlin.math.floor(h)

    /** h, s, v in 0..1. */
    fun rgbToHsv(rgb: FloatArray, out: FloatArray) {
        val r = rgb[0]; val g = rgb[1]; val b = rgb[2]
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        var h = 0f
        if (d > 1e-6f) {
            h = when (mx) {
                r -> ((g - b) / d) / 6f
                g -> ((b - r) / d + 2f) / 6f
                else -> ((r - g) / d + 4f) / 6f
            }
            h = wrap01(h)
        }
        out[0] = h
        out[1] = if (mx > 1e-6f) d / mx else 0f
        out[2] = mx
    }

    fun hsvToRgb(hsv: FloatArray, out: FloatArray) {
        val h = wrap01(hsv[0]) * 6f
        val s = hsv[1].coerceIn(0f, 1f)
        val v = hsv[2].coerceIn(0f, 1f)
        val i = h.toInt() % 6
        val f = h - kotlin.math.floor(h)
        val p = v * (1 - s)
        val q = v * (1 - s * f)
        val t = v * (1 - s * (1 - f))
        when (i) {
            0 -> { out[0] = v; out[1] = t; out[2] = p }
            1 -> { out[0] = q; out[1] = v; out[2] = p }
            2 -> { out[0] = p; out[1] = v; out[2] = t }
            3 -> { out[0] = p; out[1] = q; out[2] = v }
            4 -> { out[0] = t; out[1] = p; out[2] = v }
            else -> { out[0] = v; out[1] = p; out[2] = q }
        }
    }
}
