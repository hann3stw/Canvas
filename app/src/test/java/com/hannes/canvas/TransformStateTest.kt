package com.hannes.canvas

import com.hannes.canvas.engine.TransformDrag
import com.hannes.canvas.engine.TransformMode
import com.hannes.canvas.engine.TransformState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransformStateTest {
    private fun box() = TransformState(0f, 0f, 100f, 50f)
    private fun assertPt(x: Float, y: Float, p: FloatArray, eps: Float = 0.05f) {
        assertEquals(x, p[0], eps); assertEquals(y, p[1], eps)
    }

    @Test
    fun identityMapsSourcePoints() {
        val t = box()
        assertPt(50f, 25f, t.pointAt(0.5f, 0.5f))
        assertPt(100f, 50f, t.pointAt(1f, 1f))
        assertTrue(t.isIdentity)
        val m = t.mesh(4)
        assertPt(25f, 12.5f, floatArrayOf(m[(1 * 5 + 1) * 2], m[(1 * 5 + 1) * 2 + 1]))
    }

    @Test
    fun cornerDragScalesProportionallyFromOppositeCorner() {
        val s = box(); val t = s.copy()
        t.drag(s, TransformDrag.Corner(2), TransformMode.FREE, 100f, 50f, 200f, 100f, uniform = true)
        assertPt(0f, 0f, t.pointAt(0f, 0f))
        assertPt(200f, 100f, t.pointAt(1f, 1f))
    }

    @Test
    fun edgeDragScalesOneAxis() {
        val s = box(); val t = s.copy()
        t.drag(s, TransformDrag.Edge(1), TransformMode.FREE, 100f, 25f, 150f, 40f, uniform = true)
        assertPt(150f, 50f, t.pointAt(1f, 1f))
        assertPt(0f, 50f, t.pointAt(0f, 1f))
    }

    @Test
    fun rotatedBoxScalesAlongItsOwnSides() {
        val t = box()
        t.rotate((Math.PI / 2).toFloat(), 0f, 0f) // width now points down
        val s = t.copy()
        val c = s.pointAt(1f, 0f) // top right is now (0, 100)
        t.drag(s, TransformDrag.Edge(1), TransformMode.FREE, c[0], c[1], c[0], c[1] + 100f, uniform = false)
        assertPt(0f, 200f, t.pointAt(1f, 0f), 0.1f)
        assertPt(-50f, 0f, t.pointAt(0f, 1f), 0.1f) // height unchanged
    }

    @Test
    fun distortMovesOneCornerWithPerspective() {
        val s = box(); val t = s.copy()
        t.drag(s, TransformDrag.Corner(1), TransformMode.DISTORT, 100f, 0f, 120f, -20f, uniform = false)
        assertPt(120f, -20f, t.pointAt(1f, 0f))
        assertPt(0f, 0f, t.pointAt(0f, 0f))
        assertPt(100f, 50f, t.pointAt(1f, 1f))
    }

    @Test
    fun warpPointMovesExactlyWithThePen() {
        val s = box(); val t = s.copy()
        val p = s.warpPoint(1, 2)
        t.drag(s, TransformDrag.Warp(1, 2), TransformMode.WARP, p[0], p[1], p[0] + 10f, p[1] - 5f, uniform = false)
        assertPt(p[0] + 10f, p[1] - 5f, t.warpPoint(1, 2))
        assertPt(0f, 0f, t.pointAt(0f, 0f)) // other grid points stay
        assertPt(100f, 50f, t.pointAt(1f, 1f))
    }

    @Test
    fun flipAndRotate90() {
        val t = box()
        t.flipH()
        assertPt(100f, 0f, t.pointAt(0f, 0f))
        t.flipH()
        assertTrue(t.isIdentity)
        t.rotate90()
        // 100 x 50 box rotated about its center (50, 25): top-left goes to (75, -25)
        assertPt(75f, -25f, t.pointAt(0f, 0f))
    }

    @Test
    fun hitTestFindsHandlesAndInside() {
        val t = box()
        assertEquals(TransformDrag.Corner(2), t.hit(99f, 49f, 6f, TransformMode.FREE, 20f))
        assertEquals(TransformDrag.Edge(0), t.hit(50f, 1f, 6f, TransformMode.FREE, 20f))
        assertEquals(TransformDrag.Rotate, t.hit(50f, -20f, 6f, TransformMode.FREE, 20f))
        assertEquals(TransformDrag.Move, t.hit(30f, 30f, 6f, TransformMode.FREE, 20f))
        assertEquals(TransformDrag.None, t.hit(300f, 300f, 6f, TransformMode.DISTORT, 20f))
        assertEquals(TransformDrag.Warp(1, 1), t.hit(33f, 17f, 6f, TransformMode.WARP, 20f))
    }

    @Test
    fun distortCannotFoldTheBox() {
        val s = box(); val t = s.copy()
        // drag the top-right corner far past the bottom-left one: the quad would turn inside out
        t.drag(s, TransformDrag.Corner(1), TransformMode.DISTORT, 100f, 0f, -200f, 150f, uniform = false)
        assertTrue(t.isValid())
        val p = t.pointAt(1f, 0f)
        assertTrue(p[0] < 100f) // it still followed the pen as far as possible
    }

    @Test
    fun distortEdgeCannotCollapse() {
        val s = box(); val t = s.copy()
        t.drag(s, TransformDrag.Edge(0), TransformMode.DISTORT, 50f, 0f, 50f, 50f, uniform = false)
        assertTrue(t.isValid())
    }

    @Test
    fun warpCannotFoldOverItself() {
        val s = box(); val t = s.copy()
        val p = s.warpPoint(1, 1)
        t.drag(s, TransformDrag.Warp(1, 1), TransformMode.WARP, p[0], p[1], p[0] + 400f, p[1], uniform = false)
        assertTrue(t.isValid())
        // a small warp is untouched
        val u = s.copy()
        u.drag(s, TransformDrag.Warp(1, 1), TransformMode.WARP, p[0], p[1], p[0] + 5f, p[1] + 3f, uniform = false)
        assertPt(p[0] + 5f, p[1] + 3f, u.warpPoint(1, 1))
    }

    @Test
    fun mirroringByScaleIsAllowed() {
        val s = box(); val t = s.copy()
        t.drag(s, TransformDrag.Edge(1), TransformMode.FREE, 100f, 25f, -100f, 25f, uniform = false)
        assertTrue(t.isValid())
        assertPt(-100f, 0f, t.pointAt(1f, 0f))
    }
}
