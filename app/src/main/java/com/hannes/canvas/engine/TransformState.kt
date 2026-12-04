package com.hannes.canvas.engine

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class TransformMode { FREE, DISTORT, WARP }

/** What a pen drag on the transform box changes. */
sealed class TransformDrag {
    object None : TransformDrag()
    object Move : TransformDrag()
    object Rotate : TransformDrag()
    data class Corner(val i: Int) : TransformDrag()
    /** Edge i runs from corner i to corner i + 1 (0 top, 1 right, 2 bottom, 3 left). */
    data class Edge(val i: Int) : TransformDrag()
    data class Warp(val i: Int, val j: Int) : TransformDrag()
}

/**
 * Geometry of a transform: the source rectangle (document px) is mapped onto a quad (four
 * corners, perspective) plus a smooth warp offset field through a 4 x 4 grid of points.
 * Position of source point (u, v) in 0..1: H(u, v) + sum L_i(u) L_j(v) offset_ij (L = cubic
 * Lagrange basis on 0, 1/3, 2/3, 1, so the warp points lie exactly on the surface).
 */
class TransformState(val srcLeft: Float, val srcTop: Float, val srcRight: Float, val srcBottom: Float) {
    /** Corners x0, y0 .. x3, y3: top-left, top-right, bottom-right, bottom-left of the source. */
    val corners = floatArrayOf(srcLeft, srcTop, srcRight, srcTop, srcRight, srcBottom, srcLeft, srcBottom)
    /** Warp offsets (document px), index (j * 4 + i) * 2, i along u, j along v. */
    val offsets = FloatArray(32)

    fun copy(): TransformState = TransformState(srcLeft, srcTop, srcRight, srcBottom).also {
        corners.copyInto(it.corners); offsets.copyInto(it.offsets)
    }

    fun set(o: TransformState) {
        o.corners.copyInto(corners); o.offsets.copyInto(offsets)
    }

    fun reset() {
        floatArrayOf(srcLeft, srcTop, srcRight, srcTop, srcRight, srcBottom, srcLeft, srcBottom).copyInto(corners)
        offsets.fill(0f)
    }

    val isIdentity: Boolean
        get() = corners.contentEquals(floatArrayOf(srcLeft, srcTop, srcRight, srcTop, srcRight, srcBottom, srcLeft, srcBottom)) &&
            offsets.all { it == 0f }

    // ------------------------------------------------------------ mapping

    private val h = DoubleArray(8)

    /** Homography of the unit square onto the corners (a b c d e f g h, x = (a u + b v + c) / w). */
    private fun updateH() {
        val x0 = corners[0].toDouble(); val y0 = corners[1].toDouble()
        val x1 = corners[2].toDouble(); val y1 = corners[3].toDouble()
        val x2 = corners[4].toDouble(); val y2 = corners[5].toDouble()
        val x3 = corners[6].toDouble(); val y3 = corners[7].toDouble()
        val dx3 = x0 - x1 + x2 - x3
        val dy3 = y0 - y1 + y2 - y3
        var g = 0.0
        var hh = 0.0
        if (kotlin.math.abs(dx3) > 1e-9 || kotlin.math.abs(dy3) > 1e-9) {
            val dx1 = x1 - x2; val dx2 = x3 - x2
            val dy1 = y1 - y2; val dy2 = y3 - y2
            val den = dx1 * dy2 - dx2 * dy1
            if (kotlin.math.abs(den) > 1e-12) {
                g = (dx3 * dy2 - dx2 * dy3) / den
                hh = (dx1 * dy3 - dx3 * dy1) / den
            }
        }
        h[0] = x1 - x0 + g * x1; h[1] = x3 - x0 + hh * x3; h[2] = x0
        h[3] = y1 - y0 + g * y1; h[4] = y3 - y0 + hh * y3; h[5] = y0
        h[6] = g; h[7] = hh
    }

    private fun lagrange(t: Float, out: FloatArray) {
        val n0 = 0f; val n1 = 1f / 3f; val n2 = 2f / 3f; val n3 = 1f
        out[0] = (t - n1) * (t - n2) * (t - n3) / ((n0 - n1) * (n0 - n2) * (n0 - n3))
        out[1] = (t - n0) * (t - n2) * (t - n3) / ((n1 - n0) * (n1 - n2) * (n1 - n3))
        out[2] = (t - n0) * (t - n1) * (t - n3) / ((n2 - n0) * (n2 - n1) * (n2 - n3))
        out[3] = (t - n0) * (t - n1) * (t - n2) / ((n3 - n0) * (n3 - n1) * (n3 - n2))
    }

    private val lu = FloatArray(4)
    private val lv = FloatArray(4)

    /** Quad position (no warp) of source point (u, v), into out[0..1]. */
    private fun quadAt(u: Float, v: Float, out: FloatArray, o: Int = 0) {
        val w = h[6] * u + h[7] * v + 1.0
        out[o] = ((h[0] * u + h[1] * v + h[2]) / w).toFloat()
        out[o + 1] = ((h[3] * u + h[4] * v + h[5]) / w).toFloat()
    }

    private fun warpAt(u: Float, v: Float, out: FloatArray, o: Int) {
        lagrange(u, lu); lagrange(v, lv)
        var ox = 0f; var oy = 0f
        for (j in 0 until 4) for (i in 0 until 4) {
            val k = lu[i] * lv[j]
            val idx = (j * 4 + i) * 2
            ox += k * offsets[idx]; oy += k * offsets[idx + 1]
        }
        out[o] += ox; out[o + 1] += oy
    }

    fun pointAt(u: Float, v: Float, out: FloatArray = FloatArray(2), o: Int = 0): FloatArray {
        updateH()
        quadAt(u, v, out, o)
        warpAt(u, v, out, o)
        return out
    }

    /** Vertex positions of an (n + 1) x (n + 1) grid over the source, row by row (v outer). */
    fun mesh(n: Int): FloatArray {
        updateH()
        val out = FloatArray((n + 1) * (n + 1) * 2)
        var k = 0
        for (j in 0..n) for (i in 0..n) {
            val u = i.toFloat() / n; val v = j.toFloat() / n
            quadAt(u, v, out, k)
            warpAt(u, v, out, k)
            k += 2
        }
        return out
    }

    /** The mesh border as a closed polygon (document px), [n] segments per side. */
    fun outline(n: Int = 24): FloatArray {
        val out = FloatArray(n * 4 * 2)
        var k = 0
        for (s in 0 until 4) for (t in 0 until n) {
            val f = t.toFloat() / n
            val (u, v) = when (s) { 0 -> f to 0f; 1 -> 1f to f; 2 -> 1f - f to 1f; else -> 0f to 1f - f }
            pointAt(u, v, out, k)
            k += 2
        }
        return out
    }

    /** A warp grid point (on the surface). */
    fun warpPoint(i: Int, j: Int): FloatArray = pointAt(i / 3f, j / 3f)

    fun center(): FloatArray = pointAt(0.5f, 0.5f)

    /** Rotation handle: beyond the middle of the top edge, [dist] document px from it. */
    fun rotateHandle(dist: Float): FloatArray {
        val top = pointAt(0.5f, 0f)
        val c = center()
        var dx = top[0] - c[0]; var dy = top[1] - c[1]
        val len = hypot(dx, dy)
        if (len < 1e-3f) { dx = 0f; dy = -1f } else { dx /= len; dy /= len }
        return floatArrayOf(top[0] + dx * dist, top[1] + dy * dist)
    }

    // ------------------------------------------------------------ editing

    fun translate(dx: Float, dy: Float) {
        for (i in 0 until 4) { corners[i * 2] += dx; corners[i * 2 + 1] += dy }
    }

    /** X -> A + M (X - A) for corners; offsets (vectors) -> M offset. */
    fun applyLinear(ax: Float, ay: Float, m00: Float, m01: Float, m10: Float, m11: Float) {
        for (i in 0 until 4) {
            val x = corners[i * 2] - ax; val y = corners[i * 2 + 1] - ay
            corners[i * 2] = ax + m00 * x + m01 * y
            corners[i * 2 + 1] = ay + m10 * x + m11 * y
        }
        for (k in 0 until 16) {
            val x = offsets[k * 2]; val y = offsets[k * 2 + 1]
            offsets[k * 2] = m00 * x + m01 * y
            offsets[k * 2 + 1] = m10 * x + m11 * y
        }
    }

    /** Affine map x' = a x + b y + c, y' = d x + e y + f (corners; offsets get the linear part). */
    fun applyAffine(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) {
        applyLinear(0f, 0f, a, b, d, e)
        translate(c, f)
    }

    fun rotate(angle: Float, cx: Float, cy: Float) {
        val c = cos(angle); val s = sin(angle)
        applyLinear(cx, cy, c, -s, s, c)
    }

    /** Uniform scale + rotation about (fx, fy), then a translation (two-finger gesture). */
    fun similarity(fx: Float, fy: Float, scale: Float, angle: Float, tx: Float, ty: Float) {
        val c = cos(angle) * scale; val s = sin(angle) * scale
        applyLinear(fx, fy, c, -s, s, c)
        translate(tx, ty)
    }

    /** Mirror the content left-right (u -> 1 - u) in place. */
    fun flipH() {
        swapCorner(0, 1); swapCorner(3, 2)
        for (j in 0 until 4) for (i in 0 until 2) swapOffset(j * 4 + i, j * 4 + 3 - i)
    }

    fun flipV() {
        swapCorner(0, 3); swapCorner(1, 2)
        for (j in 0 until 2) for (i in 0 until 4) swapOffset(j * 4 + i, (3 - j) * 4 + i)
    }

    fun rotate90() {
        val c = center()
        rotate((Math.PI / 2).toFloat(), c[0], c[1])
    }

    private fun swapCorner(a: Int, b: Int) {
        for (k in 0..1) { val t = corners[a * 2 + k]; corners[a * 2 + k] = corners[b * 2 + k]; corners[b * 2 + k] = t }
    }

    private fun swapOffset(a: Int, b: Int) {
        for (k in 0..1) { val t = offsets[a * 2 + k]; offsets[a * 2 + k] = offsets[b * 2 + k]; offsets[b * 2 + k] = t }
    }

    private fun corner(i: Int) = floatArrayOf(corners[(i % 4) * 2], corners[(i % 4) * 2 + 1])

    // ------------------------------------------------------------ hit test + drag

    /** What a pen at (x, y) grabs; [r] = handle radius, [rotDist] = rotation handle distance (document px). */
    fun hit(x: Float, y: Float, r: Float, mode: TransformMode, rotDist: Float): TransformDrag {
        fun near(p: FloatArray) = hypot(p[0] - x, p[1] - y) <= r
        if (mode == TransformMode.FREE && near(rotateHandle(rotDist))) return TransformDrag.Rotate
        if (mode == TransformMode.WARP) {
            var best: TransformDrag = TransformDrag.None
            var bestD = r
            for (j in 0 until 4) for (i in 0 until 4) {
                val p = warpPoint(i, j)
                val d = hypot(p[0] - x, p[1] - y)
                if (d <= bestD) { bestD = d; best = TransformDrag.Warp(i, j) }
            }
            if (best != TransformDrag.None) return best
        } else {
            val cuv = arrayOf(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f)
            for (i in 0 until 4) if (near(pointAt(cuv[i].first, cuv[i].second))) return TransformDrag.Corner(i)
            val euv = arrayOf(0.5f to 0f, 1f to 0.5f, 0.5f to 1f, 0f to 0.5f)
            for (i in 0 until 4) if (near(pointAt(euv[i].first, euv[i].second))) return TransformDrag.Edge(i)
        }
        if (contains(x, y)) return TransformDrag.Move
        return if (mode == TransformMode.FREE) TransformDrag.Rotate else TransformDrag.None
    }

    fun contains(x: Float, y: Float): Boolean {
        val p = outline(16)
        val n = p.size / 2
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = p[i * 2]; val yi = p[i * 2 + 1]; val xj = p[j * 2]; val yj = p[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /**
     * Sets this state to [start] changed by a drag from (sx, sy) to (x, y). [uniform] keeps the
     * proportions when scaling at a corner.
     */
    fun drag(start: TransformState, kind: TransformDrag, mode: TransformMode, sx: Float, sy: Float, x: Float, y: Float, uniform: Boolean) {
        applyDrag(start, kind, mode, sx, sy, x, y, uniform)
        if (isValid() || !start.isValid()) return
        // the pen went too far (box would fold over or collapse): stop where it was still fine
        var lo = 0f
        var hi = 1f
        repeat(14) {
            val t = (lo + hi) / 2
            applyDrag(start, kind, mode, sx, sy, sx + (x - sx) * t, sy + (y - sy) * t, uniform)
            if (isValid()) lo = t else hi = t
        }
        applyDrag(start, kind, mode, sx, sy, sx + (x - sx) * lo, sy + (y - sy) * lo, uniform)
    }

    /**
     * False when the geometry cannot be drawn sensibly: the corner quad is not convex (perspective
     * would run off to infinity), collapsed, extremely foreshortened, or the warped surface folds
     * over itself.
     */
    fun isValid(): Boolean {
        val srcArea = (srcRight - srcLeft) * (srcBottom - srcTop)
        val minCross = (srcArea * 1e-4f).coerceAtLeast(0.5f)
        var sign = 0
        for (i in 0 until 4) {
            val a = corner(i); val b = corner(i + 1); val c = corner(i + 2)
            val cr = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
            if (kotlin.math.abs(cr) < minCross) return false
            val sg = if (cr > 0) 1 else -1
            if (sign == 0) sign = sg else if (sg != sign) return false
        }
        // perspective strength: homogeneous w at the corners must stay within a sane ratio
        updateH()
        val ws = doubleArrayOf(1.0, 1.0 + h[6], 1.0 + h[6] + h[7], 1.0 + h[7])
        val wMin = ws.min()
        if (wMin <= 0.0 || ws.max() / wMin > 25.0) return false
        if (offsets.all { it == 0f }) return true
        // warp: every cell of a coarse mesh keeps the orientation of the box
        val n = 12
        val m = mesh(n)
        for (j in 0 until n) for (i in 0 until n) {
            val p00 = (j * (n + 1) + i) * 2
            val p10 = p00 + 2
            val p01 = p00 + (n + 1) * 2
            val p11 = p01 + 2
            // twice the signed area of the cell (shoelace over p00 p10 p11 p01)
            val ar = (m[p00] * m[p10 + 1] - m[p10] * m[p00 + 1]) +
                (m[p10] * m[p11 + 1] - m[p11] * m[p10 + 1]) +
                (m[p11] * m[p01 + 1] - m[p01] * m[p11 + 1]) +
                (m[p01] * m[p00 + 1] - m[p00] * m[p01 + 1])
            if (ar * sign <= 0f) return false
        }
        return true
    }

    private fun applyDrag(start: TransformState, kind: TransformDrag, mode: TransformMode, sx: Float, sy: Float, x: Float, y: Float, uniform: Boolean) {
        set(start)
        val dx = x - sx; val dy = y - sy
        when (kind) {
            TransformDrag.None -> Unit
            TransformDrag.Move -> translate(dx, dy)
            TransformDrag.Rotate -> {
                val c = start.center()
                val a0 = atan2(sy - c[1], sx - c[0]); val a1 = atan2(y - c[1], x - c[0])
                rotate(a1 - a0, c[0], c[1])
            }
            is TransformDrag.Corner -> if (mode == TransformMode.FREE) {
                scaleAbout(kind.i, kind.i + 2, x, y, uniform, edge = -1)
            } else {
                corners[kind.i * 2] += dx; corners[kind.i * 2 + 1] += dy
            }
            is TransformDrag.Edge -> if (mode == TransformMode.FREE) {
                scaleAbout(kind.i, kind.i + 2, x, y, uniform = false, edge = kind.i)
            } else {
                val a = kind.i; val b = (kind.i + 1) % 4
                corners[a * 2] += dx; corners[a * 2 + 1] += dy
                corners[b * 2] += dx; corners[b * 2 + 1] += dy
            }
            is TransformDrag.Warp -> {
                val k = (kind.j * 4 + kind.i) * 2
                offsets[k] += dx; offsets[k + 1] += dy
            }
        }
    }

    /**
     * Free scale: the grabbed corner (or edge middle, [edge] >= 0) follows the pen while the
     * opposite one stays. Axes are the box edges, so a rotated box scales along its own sides.
     */
    private fun scaleAbout(grab: Int, opposite: Int, x: Float, y: Float, uniform: Boolean, edge: Int) {
        val p0 = corner(0); val p1 = corner(1); val p3 = corner(3)
        val ex = floatArrayOf(p1[0] - p0[0], p1[1] - p0[1])
        val ey = floatArrayOf(p3[0] - p0[0], p3[1] - p0[1])
        val det = ex[0] * ey[1] - ex[1] * ey[0]
        if (kotlin.math.abs(det) < 1e-3f) return
        val a: FloatArray
        val g: FloatArray
        if (edge < 0) {
            a = corner(opposite); g = corner(grab)
        } else {
            val e0 = corner(edge); val e1 = corner(edge + 1)
            val o0 = corner(edge + 2); val o1 = corner(edge + 3)
            g = floatArrayOf((e0[0] + e1[0]) / 2, (e0[1] + e1[1]) / 2)
            a = floatArrayOf((o0[0] + o1[0]) / 2, (o0[1] + o1[1]) / 2)
        }
        // coordinates in the (ex, ey) basis
        fun coords(vx: Float, vy: Float) = floatArrayOf((vx * ey[1] - vy * ey[0]) / det, (ex[0] * vy - ex[1] * vx) / det)
        val c0 = coords(g[0] - a[0], g[1] - a[1])
        val c1 = coords(x - a[0], y - a[1])
        var fx = if (kotlin.math.abs(c0[0]) > 1e-4f) c1[0] / c0[0] else 1f
        var fy = if (kotlin.math.abs(c0[1]) > 1e-4f) c1[1] / c0[1] else 1f
        if (edge == 0 || edge == 2) fx = 1f
        if (edge == 1 || edge == 3) fy = 1f
        if (uniform && edge < 0) {
            val gx = g[0] - a[0]; val gy = g[1] - a[1]
            val s = ((x - a[0]) * gx + (y - a[1]) * gy) / (gx * gx + gy * gy).coerceAtLeast(1e-6f)
            fx = s; fy = s
        }
        // M = B diag(fx, fy) B^-1 with B = [ex ey]
        val inv00 = ey[1] / det; val inv01 = -ey[0] / det
        val inv10 = -ex[1] / det; val inv11 = ex[0] / det
        val m00 = ex[0] * fx * inv00 + ey[0] * fy * inv10
        val m01 = ex[0] * fx * inv01 + ey[0] * fy * inv11
        val m10 = ex[1] * fx * inv00 + ey[1] * fy * inv10
        val m11 = ex[1] * fx * inv01 + ey[1] * fy * inv11
        applyLinear(a[0], a[1], m00, m01, m10, m11)
    }
}
