package com.hannes.canvas.view

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLExt
import android.view.Choreographer
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.ViewConfiguration
import androidx.graphics.lowlatency.GLFrontBufferedRenderer
import androidx.graphics.opengl.GLRenderer
import androidx.graphics.opengl.egl.EGLConfigAttributes
import androidx.graphics.opengl.egl.EGLSpec
import androidx.input.motionprediction.MotionEventPredictor
import com.hannes.canvas.R
import com.hannes.canvas.brush.DabBuffer
import com.hannes.canvas.brush.InputPoint
import com.hannes.canvas.brush.StrokeBuilder
import com.hannes.canvas.engine.CanvasEngine
import com.hannes.canvas.engine.EngineListener
import com.hannes.canvas.engine.SelectOp
import com.hannes.canvas.engine.SelectionMask
import com.hannes.canvas.ui.SelectShape
import com.hannes.canvas.ui.TransformAction
import com.hannes.canvas.ui.TransformOverlay
import com.hannes.canvas.engine.TransformDrag
import com.hannes.canvas.engine.TransformState
import androidx.compose.ui.geometry.Offset
import com.hannes.canvas.engine.StrokeSegment
import com.hannes.canvas.engine.StrokeStyle
import com.hannes.canvas.input.FingerGestureDetector
import com.hannes.canvas.input.StylusButtonDetector
import com.hannes.canvas.settings.PenAction
import com.hannes.canvas.settings.PenGesture
import com.hannes.canvas.ui.CanvasBridge
import com.hannes.canvas.ui.CanvasController
import com.hannes.canvas.ui.Loupe
import com.hannes.canvas.ui.Tool

/** EGL spec requesting an OpenGL ES 3 context (the default is ES 2). */
private object Es3EglSpec : EGLSpec by EGLSpec.V14 {
    override fun eglCreateContext(config: EGLConfig): EGLContext {
        val ctx = EGL14.eglCreateContext(
            EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY), config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
        )
        return if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) EGLSpec.V14.eglCreateContext(config) else ctx
    }
}

/**
 * The drawing surface: low-latency front-buffered OpenGL rendering, stylus input
 * with motion prediction, finger navigation and S Pen button gestures.
 */
@SuppressLint("ViewConstructor")
class CanvasView(
    context: Context,
    private val controller: CanvasController,
    override val docWidth: Int,
    override val docHeight: Int,
    initial: com.hannes.canvas.engine.InitialDocument? = null,
) : SurfaceView(context), CanvasBridge, EngineListener {

    private val glRenderer = GLRenderer(
        eglSpecFactory = { Es3EglSpec },
        eglConfigFactory = {
            loadConfig(EGLConfigAttributes {
                include(EGLConfigAttributes.RGBA_8888)
                EGL14.EGL_RENDERABLE_TYPE to EGLExt.EGL_OPENGL_ES3_BIT_KHR
            }) ?: loadConfig(EGLConfigAttributes.RGBA_8888)
                ?: throw IllegalStateException("No EGL config")
        },
    ).also { it.start("CanvasGL") }

    private val engine = CanvasEngine(docWidth, docHeight, this, initial).also {
        it.layerNamePrefix = context.getString(R.string.layer_name_prefix)
    }
    private var renderer: GLFrontBufferedRenderer<Int>? =
        GLFrontBufferedRenderer(this, engine, glRenderer)

    private val predictor = MotionEventPredictor.newInstance(this)
    private val strokeBuilder = StrokeBuilder()

    /** Document -> view transform. */
    private val viewMatrix = Matrix()
    private val inverse = Matrix()
    private var fitted = false
    private val pt = FloatArray(2)

    /** Disabled while a full-screen page (settings) covers the canvas. */
    var inputEnabled = true

    // --------------------------------------------------------- stylus state

    private enum class StrokeMode { NONE, DRAW, PICK, FILL, SELECT_SHAPE, SELECT_MOVE, WAND, TRANSFORM, REF_MOVE, IGNORE }

    private var mode = StrokeMode.NONE
    private var stylusPointerId = -1
    private var style: StrokeStyle? = null
    private var lastPoint: InputPoint? = null
    private var pickInFlight = false
    private var pickPending: FloatArray? = null
    private var lastPickedColor: Int? = null
    private var lastStylusTime = 0L
    private var hovering = false

    val buttonDetector = StylusButtonDetector(
        listener = object : StylusButtonDetector.Listener {
            override fun onClicks(count: Int) {
                val gesture = when (count) {
                    1 -> PenGesture.SINGLE
                    2 -> PenGesture.DOUBLE
                    else -> PenGesture.TRIPLE
                }
                controller.perform(controller.settings.current.actionFor(gesture))
            }
        },
        clickWindowMs = { controller.settings.current.clickWindowMs.toLong() },
        maxClickPressMs = { controller.settings.current.maxClickPressMs.toLong() },
        highestBoundClick = {
            val s = controller.settings.current
            when {
                s.actionFor(PenGesture.TRIPLE) != PenAction.NONE -> 3
                s.actionFor(PenGesture.DOUBLE) != PenAction.NONE -> 2
                else -> 1
            }
        },
    )

    private val fingers = FingerGestureDetector(
        ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        object : FingerGestureDetector.Listener {
            override fun onTransform(panX: Float, panY: Float, scale: Float, rotationDeg: Float, focusX: Float, focusY: Float) {
                if (fingersOnContent(focusX, focusY)) {
                    transformByFingers(panX, panY, scale, rotationDeg, focusX, focusY)
                    return
                }
                if (fingersOnReference(focusX, focusY)) {
                    controller.refs.moveOverlay(fingerAffine(panX, panY, scale, rotationDeg, focusX, focusY))
                    return
                }
                viewMatrix.postTranslate(panX, panY)
                val current = currentScale()
                val s = (current * scale).coerceIn(MIN_SCALE, MAX_SCALE) / current
                viewMatrix.postScale(s, s, focusX, focusY)
                if (rotationDeg != 0f) viewMatrix.postRotate(rotationDeg, focusX, focusY)
                onViewChanged()
            }

            override fun onTransformEnd() { fingerTarget = 0 }
            override fun onTwoFingerTap() = controller.undo()
            override fun onThreeFingerTap() = controller.redo()
            override fun oneFingerPanEnabled() = controller.settings.current.oneFingerPan
            override fun tapGesturesEnabled() = controller.settings.current.fingerTapGestures
        },
    )

    init {
        controller.bridge = this
        controller.onHistoryChanged(false, false)
        isFocusable = true
        holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) = Unit
            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                requestRedraw()
            }
            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) = Unit
        })
    }

    // --------------------------------------------------------- view transform

    private fun currentScale(): Float {
        val v = FloatArray(9)
        viewMatrix.getValues(v)
        return kotlin.math.hypot(v[Matrix.MSCALE_X], v[Matrix.MSKEW_Y])
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!fitted) {
            fitToScreen()
            fitted = true
        } else {
            // Keep the content centered when the screen rotates.
            viewMatrix.postTranslate((w - oldw) / 2f, (h - oldh) / 2f)
            onViewChanged()
        }
    }

    override fun fitToScreen() {
        if (width == 0 || height == 0) return
        val s = minOf(width / docWidth.toFloat(), height / docHeight.toFloat()) * 0.94f
        viewMatrix.reset()
        viewMatrix.postScale(s, s)
        viewMatrix.postTranslate((width - docWidth * s) / 2f, (height - docHeight * s) / 2f)
        onViewChanged()
    }

    private var redrawScheduled = false
    private val frameCallback = Choreographer.FrameCallback {
        redrawScheduled = false
        renderer?.renderMultiBufferedLayer(emptyList())
    }

    private fun onViewChanged() {
        val v = FloatArray(9)
        viewMatrix.getValues(v)
        engine.viewMatrix = v
        viewMatrix.invert(inverse)
        controller.setViewScale(kotlin.math.hypot(v[Matrix.MSCALE_X], v[Matrix.MSKEW_Y]))
        viewRotation = kotlin.math.atan2(v[Matrix.MSKEW_Y], v[Matrix.MSCALE_X])
        if (tState != null) publishTransform()
        requestRedraw()
    }

    private fun requestRedraw() {
        if (!redrawScheduled) {
            redrawScheduled = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private fun toDoc(x: Float, y: Float): FloatArray {
        pt[0] = x; pt[1] = y
        inverse.mapPoints(pt)
        return pt
    }

    // ------------------------------------------------------------ input

    /**
     * Called by the activity for every stylus event of the window (touch, hover and
     * button events) so side-button clicks are seen even over UI controls.
     */
    fun observeStylus(e: MotionEvent) {
        val a = e.actionMasked
        val touching = a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE ||
            a == MotionEvent.ACTION_POINTER_DOWN ||
            a == StylusButtonDetector.SAMSUNG_PEN_DOWN || a == StylusButtonDetector.SAMSUNG_PEN_MOVE
        lastStylusTime = e.eventTime
        when (a) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> hovering = true
            MotionEvent.ACTION_HOVER_EXIT -> hovering = false
        }
        if (fingers.isActive) fingers.taint()
        // The pen-down itself is handled in onTouchEvent (decides HOLD vs. normal stroke).
        if (a != MotionEvent.ACTION_DOWN && a != StylusButtonDetector.SAMSUNG_PEN_DOWN) {
            buttonDetector.onStylusEvent(e, touching)
        }
    }

    private fun stylusIndex(e: MotionEvent): Int {
        for (i in 0 until e.pointerCount) {
            val t = e.getToolType(i)
            if (t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER) return i
        }
        return -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!inputEnabled) return false
        val si = stylusIndex(e)
        if (si >= 0 || mode != StrokeMode.NONE) {
            handleStylus(e, si)
            return true
        }
        // Finger: navigation only. Ignore fingers while the pen is near (palm).
        val stylusNear = hovering || e.eventTime - lastStylusTime < PALM_GUARD_MS
        if (stylusNear && e.actionMasked == MotionEvent.ACTION_DOWN) {
            fingers.onTouchEvent(e)
            fingers.taint()
            return true
        }
        fingers.onTouchEvent(e)
        return true
    }

    private fun handleStylus(e: MotionEvent, si: Int) {
        var action = e.actionMasked
        // Map Samsung legacy side-button actions.
        when (action) {
            StylusButtonDetector.SAMSUNG_PEN_DOWN -> action = MotionEvent.ACTION_DOWN
            StylusButtonDetector.SAMSUNG_PEN_UP -> action = MotionEvent.ACTION_UP
            StylusButtonDetector.SAMSUNG_PEN_MOVE -> action = MotionEvent.ACTION_MOVE
        }
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (si < 0 || e.actionIndex != si || mode != StrokeMode.NONE) return
                stylusPointerId = e.getPointerId(si)
                fingers.taint()
                requestUnbufferedDispatch(e)
                val hold = buttonDetector.onPenDown(e)
                beginStroke(e, si, hold)
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = e.findPointerIndex(stylusPointerId)
                if (idx < 0) return
                moveStroke(e, idx)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = e.findPointerIndex(stylusPointerId)
                if (idx < 0 || e.actionIndex != idx) return
                val canceled = e.flags and MotionEvent.FLAG_CANCELED != 0
                endStroke(e, idx, canceled)
            }
            MotionEvent.ACTION_CANCEL -> {
                val idx = e.findPointerIndex(stylusPointerId)
                endStroke(e, idx, true)
            }
        }
    }

    private fun beginStroke(e: MotionEvent, idx: Int, hold: Boolean) {
        if (controller.refs.adjusting.value) {
            // adjusting the template: the pen drags it, nothing is drawn
            mode = StrokeMode.REF_MOVE
            val d = toDoc(e.getX(idx), e.getY(idx))
            refLastX = d[0]; refLastY = d[1]
            return
        }
        val ts = tState
        if (ts != null) {
            // while transforming the pen (also its eraser end) only works the transform box
            mode = StrokeMode.TRANSFORM
            val d = toDoc(e.getX(idx), e.getY(idx))
            tStartX = d[0]; tStartY = d[1]
            tStart = ts.copy()
            val sc = currentScale()
            tDrag = ts.hit(d[0], d[1], HANDLE_PX / sc, controller.transformMode.value, ROTATE_HANDLE_PX / sc)
            return
        }
        val s = controller.settings.current
        var tool = controller.tool.value
        mode = StrokeMode.DRAW
        if (hold) {
            when (val act = s.actionFor(PenGesture.HOLD)) {
                PenAction.ERASER -> tool = Tool.ERASER
                PenAction.EYEDROPPER -> mode = StrokeMode.PICK
                PenAction.NONE -> Unit
                else -> {
                    controller.perform(act)
                    mode = StrokeMode.IGNORE
                }
            }
        }
        if (e.getToolType(idx) == MotionEvent.TOOL_TYPE_ERASER) tool = Tool.ERASER
        if (mode == StrokeMode.DRAW && controller.eyedropper.value) mode = StrokeMode.PICK
        if (mode == StrokeMode.DRAW && tool == Tool.FILL) mode = StrokeMode.FILL
        val selShape = controller.selectShape.value
        if (mode == StrokeMode.DRAW && tool == Tool.SELECT) {
            mode = when (selShape) {
                SelectShape.PAINT -> StrokeMode.DRAW
                SelectShape.WAND -> StrokeMode.WAND
                SelectShape.MOVE -> StrokeMode.SELECT_MOVE
                else -> StrokeMode.SELECT_SHAPE
            }
        }
        // a locked layer takes no paint (the selection tools only change the selection)
        val paints = (mode == StrokeMode.DRAW && tool != Tool.SELECT) || mode == StrokeMode.FILL
        if (paints && controller.blockIfLocked()) mode = StrokeMode.IGNORE

        when (mode) {
            StrokeMode.PICK -> {
                lastPickedColor = null
                pick(e.getX(idx), e.getY(idx))
            }
            StrokeMode.DRAW -> {
                val brush = controller.brushFor(tool)
                val size = if (tool == controller.tool.value) controller.size.value else controller.sizeFor(tool)
                val opacity = if (tool == controller.tool.value) controller.opacity.value else controller.opacityFor(tool)
                if (hold && tool == Tool.ERASER) controller.show(R.string.feedback_eraser)
                val rnd = kotlin.random.Random(e.eventTime)
                val jitteredDepth = brush.grainDepth * (1f - rnd.nextFloat() * brush.grainDepthJitter.coerceIn(0f, 1f))
                style = StrokeStyle(
                    erase = tool == Tool.ERASER,
                    smudge = tool == Tool.SMUDGE,
                    color = controller.color.value,
                    opacity = opacity,
                    brush = brush,
                    grainOffsetX = if (brush.grainOffsetJitter) rnd.nextFloat() * 4096f else 0f,
                    grainOffsetY = if (brush.grainOffsetJitter) rnd.nextFloat() * 4096f else 0f,
                    grainDepth = jitteredDepth,
                    paper = controller.paper.value,
                    sizePx = size,
                    noiseX = rnd.nextFloat() * 4096f,
                    noiseY = rnd.nextFloat() * 4096f,
                    select = if (tool != Tool.SELECT) 0 else if (controller.selectOp.value == SelectOp.SUBTRACT) 2 else 1,
                )
                strokeBuilder.begin(
                    brush, size, controller.smoothingOverride.value,
                    color = controller.color.value,
                    secondaryColor = controller.secondaryColor,
                    seed = rnd.nextInt(1, Int.MAX_VALUE),
                )
                predictor.record(e)
                val dabs = DabBuffer()
                addSamples(e, idx, dabs)
                send(dabs, predicted = null, begin = true, end = false)
            }
            StrokeMode.SELECT_SHAPE, StrokeMode.SELECT_MOVE -> {
                val d = toDoc(e.getX(idx), e.getY(idx))
                selStartX = d[0]; selStartY = d[1]
                selDoc.clear(); selView.clear()
                addSelPoint(e.getX(idx), e.getY(idx))
            }
            else -> Unit
        }
    }

    // ------------------------------------------------------------ selection

    /** Lasso points (document px) and the same in view px for the outline preview. */
    private val selDoc = ArrayList<Float>()
    private val selView = ArrayList<Offset>()
    private var selStartX = 0f
    private var selStartY = 0f
    private var selEndX = 0f
    private var selEndY = 0f

    private fun addSelPoint(vx: Float, vy: Float) {
        val last = selView.lastOrNull()
        if (last != null && kotlin.math.hypot(vx - last.x, vy - last.y) < 2f) return
        val d = toDoc(vx, vy)
        selEndX = d[0]; selEndY = d[1]
        selDoc.add(d[0]); selDoc.add(d[1])
        selView.add(Offset(vx, vy))
    }

    /** The selection shape so far as a closed polygon in document px. */
    private fun selPolygon(): FloatArray = when (controller.selectShape.value) {
        SelectShape.RECT -> SelectionMask.rect(selStartX, selStartY, selEndX, selEndY)
        SelectShape.ELLIPSE -> SelectionMask.ellipse(selStartX, selStartY, selEndX, selEndY)
        else -> selDoc.toFloatArray()
    }

    private fun publishDraft() {
        if (controller.selectShape.value == SelectShape.LASSO) {
            controller.setSelectionDraft(ArrayList(selView))
            return
        }
        val p = selPolygon()
        viewMatrix.mapPoints(p)
        controller.setSelectionDraft(List(p.size / 2) { Offset(p[it * 2], p[it * 2 + 1]) })
    }

    private fun moveSelect(e: MotionEvent, idx: Int) {
        for (h in 0 until e.historySize) addSelPoint(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
        addSelPoint(e.getX(idx), e.getY(idx))
        if (mode == StrokeMode.SELECT_MOVE) {
            engine.selOffsetX = selEndX - selStartX
            engine.selOffsetY = selEndY - selStartY
            requestRedraw()
        } else {
            publishDraft()
        }
    }

    private fun endSelect(e: MotionEvent, idx: Int, canceled: Boolean) {
        if (idx >= 0 && !canceled) addSelPoint(e.getX(idx), e.getY(idx))
        controller.setSelectionDraft(null)
        val op = controller.selectOp.value
        if (mode == StrokeMode.SELECT_MOVE) {
            val dx = if (canceled) 0 else kotlin.math.round(selEndX - selStartX).toInt()
            val dy = if (canceled) 0 else kotlin.math.round(selEndY - selStartY).toInt()
            layers { moveSelection(dx, dy) }
            return
        }
        if (canceled) return
        // a tap (no real shape) with "new" removes the selection, like in other apps
        val first = selView.firstOrNull() ?: return
        var extent = 0f
        for (p in selView) extent = maxOf(extent, kotlin.math.hypot(p.x - first.x, p.y - first.y))
        if (extent < TAP_SLOP_PX) {
            if (op == SelectOp.NEW) layers { deselect() }
            return
        }
        val poly = selPolygon()
        layers { selectPolygon(poly, op) }
    }

    private fun wandAt(vx: Float, vy: Float) {
        val d = toDoc(vx, vy)
        val x = d[0]; val y = d[1]
        val tol = controller.fillTolerance
        val expand = controller.fillExpand
        val gap = controller.fillGap
        val all = controller.fillAllLayers
        val op = controller.selectOp.value
        layers { selectWand(x, y, tol, expand, gap, all, op) }
    }

    // ------------------------------------------------------------ transform

    private var tState: TransformState? = null
    private var tStart: TransformState? = null
    private var tDrag: TransformDrag = TransformDrag.None
    private var tStartX = 0f
    private var tStartY = 0f
    /** Two-finger gesture: 0 undecided, 1 transforms the content, 2 moves the view. */
    private var fingerTarget = 0
    private val pendingMesh = java.util.concurrent.atomic.AtomicReference<FloatArray?>(null)

    override fun beginTransform() {
        if (tState != null) return
        renderer?.execute { engine.runGl { beginTransform() } }
    }

    override fun onTransformStarted(rect: IntArray?) {
        if (rect == null || controller.tool.value != Tool.TRANSFORM) {
            if (rect != null) renderer?.execute { engine.runGl { cancelTransform() } }
            else controller.onTransformFailed()
            requestRedraw()
            return
        }
        tState = TransformState(rect[0].toFloat(), rect[1].toFloat(), rect[2].toFloat(), rect[3].toFloat())
        controller.onTransformActive(true)
        publishTransform()
        requestRedraw()
    }

    override fun commitTransform() {
        val ts = tState ?: return
        endTransformUi()
        if (ts.isIdentity) {
            layers { cancelTransform() }
            return
        }
        val mesh = ts.mesh(CanvasEngine.MESH_N)
        pendingMesh.set(null)
        layers { commitTransform(mesh) }
    }

    override fun cancelTransform() {
        if (tState == null) return
        endTransformUi()
        pendingMesh.set(null)
        layers { cancelTransform() }
    }

    private fun endTransformUi() {
        tState = null
        tStart = null
        controller.onTransformActive(false)
        controller.setTransformOverlay(null)
    }

    override fun transformAction(a: TransformAction) {
        val ts = tState ?: return
        when (a) {
            TransformAction.FLIP_H -> ts.flipH()
            TransformAction.FLIP_V -> ts.flipV()
            TransformAction.ROTATE_90 -> ts.rotate90()
            TransformAction.RESET -> ts.reset()
        }
        transformChanged()
    }

    private fun fingersOnContent(fx: Float, fy: Float): Boolean {
        val ts = tState ?: return false
        if (fingerTarget == 0) {
            val d = toDoc(fx, fy)
            fingerTarget = if (ts.contains(d[0], d[1])) 1 else 2
        }
        return fingerTarget == 1
    }

    /** The document -> document affine (a b c d e f) of a finger gesture, as the view would move. */
    private fun fingerAffine(panX: Float, panY: Float, scale: Float, rotationDeg: Float, fx: Float, fy: Float): FloatArray {
        val sv = Matrix()
        sv.postTranslate(panX, panY)
        sv.postScale(scale, scale, fx, fy)
        if (rotationDeg != 0f) sv.postRotate(rotationDeg, fx, fy)
        val t = Matrix(viewMatrix)
        t.postConcat(sv)
        t.postConcat(inverse)
        val v = FloatArray(9)
        t.getValues(v)
        return floatArrayOf(v[Matrix.MSCALE_X], v[Matrix.MSKEW_X], v[Matrix.MTRANS_X], v[Matrix.MSKEW_Y], v[Matrix.MSCALE_Y], v[Matrix.MTRANS_Y])
    }

    private var refLastX = 0f
    private var refLastY = 0f

    /** While adjusting the template, fingers that start on it move it (elsewhere they move the view). */
    private fun fingersOnReference(fx: Float, fy: Float): Boolean {
        if (!controller.refs.adjusting.value) return false
        if (fingerTarget == 0) {
            val d = toDoc(fx, fy)
            fingerTarget = if (controller.refs.overlayContains(d[0], d[1])) 3 else 2
        }
        return fingerTarget == 3
    }

    /** Two fingers on the content: move, scale and rotate it like the view would move. */
    private fun transformByFingers(panX: Float, panY: Float, scale: Float, rotationDeg: Float, fx: Float, fy: Float) {
        val ts = tState ?: return
        val a = fingerAffine(panX, panY, scale, rotationDeg, fx, fy)
        val before = ts.copy()
        ts.applyAffine(a[0], a[1], a[2], a[3], a[4], a[5])
        if (!ts.isValid() && before.isValid()) ts.set(before)
        transformChanged()
    }

    private fun transformChanged() {
        val ts = tState ?: return
        publishTransform()
        // only the newest geometry is rendered; older ones are skipped if the GL thread is busy
        if (pendingMesh.getAndSet(ts.mesh(CanvasEngine.MESH_N)) == null) {
            renderer?.execute {
                val m = pendingMesh.getAndSet(null)
                if (m != null) engine.runGl {
                    setTransformMesh(m)
                    renderer?.renderMultiBufferedLayer(emptyList())
                }
            }
        }
    }

    private fun toView(p: FloatArray): Offset {
        val q = floatArrayOf(p[0], p[1])
        viewMatrix.mapPoints(q)
        return Offset(q[0], q[1])
    }

    private fun publishTransform() {
        val ts = tState ?: return
        val mode = controller.transformMode.value
        val o = ts.outline(24)
        viewMatrix.mapPoints(o)
        val outline = List(o.size / 2) { Offset(o[it * 2], o[it * 2 + 1]) }
        val grid = ArrayList<List<Offset>>()
        val handles = ArrayList<Offset>()
        var rot: Offset? = null
        var rotFrom: Offset? = null
        if (mode == com.hannes.canvas.engine.TransformMode.WARP) {
            for (k in 1..2) {
                val f = k / 3f
                grid.add(List(25) { toView(ts.pointAt(it / 24f, f)) })
                grid.add(List(25) { toView(ts.pointAt(f, it / 24f)) })
            }
            for (j in 0 until 4) for (i in 0 until 4) handles.add(toView(ts.warpPoint(i, j)))
        } else {
            val uv = listOf(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f, 0.5f to 0f, 1f to 0.5f, 0.5f to 1f, 0f to 0.5f)
            for ((u, v) in uv) handles.add(toView(ts.pointAt(u, v)))
            if (mode == com.hannes.canvas.engine.TransformMode.FREE) {
                rot = toView(ts.rotateHandle(ROTATE_HANDLE_PX / currentScale()))
                rotFrom = toView(ts.pointAt(0.5f, 0f))
            }
        }
        controller.setTransformOverlay(TransformOverlay(outline, grid, handles, rot, rotFrom))
    }

    /** Overlay handles follow a mode change. */
    override fun refreshTransformOverlay() { if (tState != null) publishTransform() }

    /** Marching ants: redraw a few times a second while a selection exists. */
    private var selectionShown = false
    private val antsTick = object : Runnable {
        override fun run() {
            if (!selectionShown) return
            if (mode != StrokeMode.DRAW) requestRedraw()
            postDelayed(this, 140)
        }
    }

    override fun onSelectionChanged(active: Boolean) {
        controller.onSelectionChanged(active)
        if (active == selectionShown) {
            requestRedraw()
            return
        }
        selectionShown = active
        removeCallbacks(antsTick)
        if (active) post(antsTick)
        requestRedraw()
    }

    private fun moveStroke(e: MotionEvent, idx: Int) {
        when (mode) {
            StrokeMode.DRAW -> {
                predictor.record(e)
                val dabs = DabBuffer()
                addSamples(e, idx, dabs)
                var predicted: DabBuffer? = null
                if (controller.settings.current.motionPrediction) {
                    predictor.predict()?.let { pe ->
                        val pts = ArrayList<InputPoint>()
                        val pi = pe.findPointerIndex(stylusPointerId).takeIf { it >= 0 } ?: 0
                        for (h in 0 until pe.historySize) pts.add(historicalPoint(pe, pi, h))
                        pts.add(currentPoint(pe, pi))
                        pe.recycle()
                        predicted = DabBuffer(64).also { strokeBuilder.predict(pts, it) }
                    }
                }
                send(dabs, predicted, begin = false, end = false)
            }
            StrokeMode.PICK -> pick(e.getX(idx), e.getY(idx))
            StrokeMode.REF_MOVE -> {
                val d = toDoc(e.getX(idx), e.getY(idx))
                val dx = d[0] - refLastX
                val dy = d[1] - refLastY
                refLastX = d[0]; refLastY = d[1]
                controller.refs.moveOverlay(floatArrayOf(1f, 0f, dx, 0f, 1f, dy))
            }
            StrokeMode.SELECT_SHAPE, StrokeMode.SELECT_MOVE -> moveSelect(e, idx)
            StrokeMode.TRANSFORM -> {
                val ts = tState ?: return
                val start = tStart ?: return
                val d = toDoc(e.getX(idx), e.getY(idx))
                ts.drag(start, tDrag, controller.transformMode.value, tStartX, tStartY, d[0], d[1], controller.transformUniform.value)
                transformChanged()
            }
            else -> Unit
        }
    }

    private fun endStroke(e: MotionEvent, idx: Int, canceled: Boolean) {
        when (mode) {
            StrokeMode.DRAW -> {
                val dabs = DabBuffer()
                if (idx >= 0 && !canceled) addSamples(e, idx, dabs)
                if (!canceled) strokeBuilder.end(lastPoint, dabs)
                val replace = if (!canceled && strokeBuilder.needsEndTaper) strokeBuilder.finishedStroke() else null
                val seg = StrokeSegment(style!!, dabs, null, begin = false, end = true, cancel = canceled, replace = replace)
                engine.submit(seg)
                // commit() re-renders the multi-buffered layer, which drains the end segment.
                renderer?.commit()
            }
            StrokeMode.PICK -> controller.finishPick(lastPickedColor)
            // fill where the pen lifts (a tap, or after moving to the right spot)
            StrokeMode.FILL -> if (!canceled && idx >= 0) fillAtView(e.getX(idx), e.getY(idx))
            StrokeMode.SELECT_SHAPE, StrokeMode.SELECT_MOVE -> endSelect(e, idx, canceled)
            StrokeMode.WAND -> if (!canceled && idx >= 0) wandAt(e.getX(idx), e.getY(idx))
            else -> Unit
        }
        mode = StrokeMode.NONE
        stylusPointerId = -1
        lastPoint = null
    }

    private fun send(dabs: DabBuffer, predicted: DabBuffer?, begin: Boolean, end: Boolean) {
        val st = style ?: return
        if (engine.submit(StrokeSegment(st, dabs, predicted, begin, end))) {
            renderer?.renderFrontBufferedLayer(FRONT_TOKEN)
        }
    }

    private fun addSamples(e: MotionEvent, idx: Int, out: DabBuffer) {
        for (h in 0 until e.historySize) {
            val p = historicalPoint(e, idx, h)
            strokeBuilder.add(p, out)
            lastPoint = p
        }
        val p = currentPoint(e, idx)
        strokeBuilder.add(p, out)
        lastPoint = p
    }

    /** Direction the pen points to in document space (radians, 0 = +x). */
    private fun docOrientation(o: Float): Float = o - (Math.PI / 2).toFloat() - viewRotation

    private var viewRotation = 0f

    private fun mapPressure(p: Float) = controller.settings.current.pressureCurve.map(p)

    private fun historicalPoint(e: MotionEvent, i: Int, h: Int): InputPoint {
        val d = toDoc(e.getHistoricalX(i, h), e.getHistoricalY(i, h))
        return InputPoint(
            d[0], d[1],
            mapPressure(e.getHistoricalPressure(i, h)),
            e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, i, h),
            docOrientation(e.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, i, h)),
            e.getHistoricalEventTimeNanos(h) / 1_000_000.0,
        )
    }

    private fun currentPoint(e: MotionEvent, i: Int): InputPoint {
        val d = toDoc(e.getX(i), e.getY(i))
        return InputPoint(
            d[0], d[1],
            mapPressure(e.getPressure(i)),
            e.getAxisValue(MotionEvent.AXIS_TILT, i),
            docOrientation(e.getAxisValue(MotionEvent.AXIS_ORIENTATION, i)),
            e.eventTimeNanos / 1_000_000.0,
        )
    }

    // ---------------------------------------------------------- eyedropper

    private var pickViewX = 0f
    private var pickViewY = 0f

    private fun pick(vx: Float, vy: Float) {
        pickViewX = vx; pickViewY = vy
        val d = toDoc(vx, vy)
        if (pickInFlight) {
            pickPending = floatArrayOf(d[0], d[1])
            return
        }
        pickInFlight = true
        val x = d[0]
        val y = d[1]
        renderer?.execute { engine.runGl { pickColor(x, y) } }
    }

    override fun onColorPicked(color: Int) {
        pickInFlight = false
        if (mode == StrokeMode.PICK) {
            lastPickedColor = color
            controller.updateLoupe(Loupe(pickViewX, pickViewY, color))
        }
        pickPending?.let { p ->
            pickPending = null
            pickInFlight = true
            renderer?.execute { engine.runGl { pickColor(p[0], p[1]) } }
        }
    }

    // ------------------------------------------------------ engine callbacks

    override fun onHistoryChanged(canUndo: Boolean, canRedo: Boolean) =
        controller.onHistoryChanged(canUndo, canRedo)

    override fun onDocumentReady(width: Int, height: Int) {
        controller.refs.onCanvasReady()
        controller.timelapse.onCanvasReady()
        requestRedraw()
    }

    override fun onLayersChanged(state: com.hannes.canvas.engine.LayersState) = controller.onLayersChanged(state)

    override fun onLayerThumbnail(id: Long, bitmap: android.graphics.Bitmap) = controller.onLayerThumbnail(id, bitmap)

    override fun fillAtView(x: Float, y: Float) {
        if (controller.blockIfLocked()) return
        val d = toDoc(x, y)
        val dx = d[0]
        val dy = d[1]
        val color = controller.color.value
        val tol = controller.fillTolerance
        val expand = controller.fillExpand
        val gap = controller.fillGap
        val all = controller.fillAllLayers
        renderer?.execute {
            engine.runGl {
                if (fill(dx, dy, color, tol, expand, gap, all)) renderer?.renderMultiBufferedLayer(emptyList())
            }
        }
    }

    override fun layers(op: CanvasEngine.() -> Unit) {
        renderer?.execute {
            engine.runGl {
                op()
                renderer?.renderMultiBufferedLayer(emptyList())
            }
        }
    }

    // ------------------------------------------------------------ bridge

    override fun undo() {
        renderer?.execute {
            engine.runGl { if (performUndo()) renderer?.renderMultiBufferedLayer(emptyList()) }
        }
    }

    override fun redo() {
        renderer?.execute {
            engine.runGl { if (performRedo()) renderer?.renderMultiBufferedLayer(emptyList()) }
        }
    }

    override fun clearLayer() {
        renderer?.execute {
            engine.runGl {
                clearCurrentLayer()
                renderer?.renderMultiBufferedLayer(emptyList())
            }
        }
    }

    fun redraw() = requestRedraw()

    // ------------------------------------------------------- reference template

    private class RefPlacement(val m: FloatArray?, val opacity: Float, val gray: Boolean)
    private val pendingRef = java.util.concurrent.atomic.AtomicReference<RefPlacement?>(null)

    override fun setReferenceImage(bmp: android.graphics.Bitmap?) {
        renderer?.execute { engine.runGl { setReferenceImage(bmp) } }
    }

    override fun setReferencePlacement(m: FloatArray?, opacity: Float, gray: Boolean) {
        // only the newest placement is applied when the GL thread falls behind (finger gestures)
        if (pendingRef.getAndSet(RefPlacement(m, opacity, gray)) == null) {
            renderer?.execute {
                val p = pendingRef.getAndSet(null)
                if (p != null) engine.runGl {
                    setReferencePlacement(p.m, p.opacity, p.gray)
                    renderer?.renderMultiBufferedLayer(emptyList())
                }
            }
        }
    }

    override fun snapshotCanvas(maxSide: Int, onReady: (android.graphics.Bitmap) -> Unit) {
        renderer?.execute { engine.runGl { snapshotComposite(maxSide, onReady) } }
    }

    override fun captureSave(force: Boolean, onReady: (com.hannes.canvas.engine.EngineSave?) -> Unit) {
        val r = renderer
        if (r == null) {
            onReady(null)
            return
        }
        r.execute {
            var save: com.hannes.canvas.engine.EngineSave? = null
            engine.runGl { save = captureSave(force, SAVE_THUMB_PX) }
            onReady(save)
        }
    }

    override fun saveFailed() {
        renderer?.execute { engine.runGl { saveFailed() } }
    }

    override fun captureFrame(w: Int, h: Int, onReady: (ByteArray?) -> Unit) {
        val r = renderer
        if (r == null) {
            onReady(null)
            return
        }
        r.execute {
            var frame: ByteArray? = null
            engine.runGl { frame = captureFrame(w, h) }
            onReady(frame)
        }
    }



    fun release() {
        removeCallbacks(antsTick)
        selectionShown = false
        buttonDetector.reset()
        // pending work (e.g. taking the last save point) still runs
        renderer?.release(false)
        renderer = null
        glRenderer.stop(false)
    }

    companion object {
        const val MIN_SCALE = 0.05f
        const val MAX_SCALE = 64f
        const val PALM_GUARD_MS = 400L
        private const val TAP_SLOP_PX = 12f
        /** Grab radius of transform handles and distance of the rotation handle (view px). */
        private const val HANDLE_PX = 36f
        private const val ROTATE_HANDLE_PX = 56f
        private const val FRONT_TOKEN = 0
        private const val SAVE_THUMB_PX = 720
    }
}
