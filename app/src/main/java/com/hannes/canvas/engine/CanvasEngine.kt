package com.hannes.canvas.engine

import android.graphics.Color
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.graphics.lowlatency.BufferInfo
import androidx.graphics.lowlatency.GLFrontBufferedRenderer
import androidx.graphics.opengl.egl.EGLManager
import com.hannes.canvas.brush.Brush
import com.hannes.canvas.brush.BrushTextures
import com.hannes.canvas.brush.DabBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor

/** Visual parameters of one stroke. */
data class StrokeStyle(
    val erase: Boolean,
    val color: Int,
    val opacity: Float,
    val brush: Brush,
    /** Per-stroke grain offset (offset jitter) and depth (depth jitter). */
    val grainOffsetX: Float = 0f,
    val grainOffsetY: Float = 0f,
    val grainDepth: Float = brush.grainDepth,
)

/** A batch of dabs sent from the input thread to the GL thread. */
class StrokeSegment(
    val style: StrokeStyle,
    val dabs: DabBuffer,
    val predicted: DabBuffer?,
    val begin: Boolean,
    val end: Boolean,
    /** Cancel the stroke instead of baking it (e.g. palm / cancelled event). */
    val cancel: Boolean = false,
    /** Redraw the whole stroke from these dabs (end taper) before baking. */
    val replace: DabBuffer? = null,
) {
    @Volatile
    var consumed = false
}

interface EngineListener {
    fun onHistoryChanged(canUndo: Boolean, canRedo: Boolean)
    fun onColorPicked(color: Int)
    fun onDocumentReady(width: Int, height: Int)
}

/**
 * All OpenGL work: document textures, stroke buffer, compositing and display.
 * Every method runs on the GL thread of [GLFrontBufferedRenderer].
 */
class CanvasEngine(
    private val docWidth: Int,
    private val docHeight: Int,
    private val listener: EngineListener,
) : GLFrontBufferedRenderer.Callback<Int> {

    private val main = Handler(Looper.getMainLooper())

    var document: Document? = null
        private set
    val undo = UndoManager()

    /** Document -> view matrix (android.graphics.Matrix values), written by the UI thread. */
    @Volatile
    var viewMatrix: FloatArray = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

    private var initialized = false
    private var eglManager: EGLManager? = null

    /**
     * Runs GL work queued via GLFrontBufferedRenderer.execute: makes sure the EGL context
     * is current (it normally is, but nothing guarantees it outside of render callbacks).
     */
    fun runGl(block: CanvasEngine.() -> Unit) {
        val m = eglManager ?: return
        if (android.opengl.EGL14.eglGetCurrentContext() == android.opengl.EGL14.EGL_NO_CONTEXT) {
            m.makeCurrent(m.defaultSurface)
        }
        ensureInit()
        block()
    }
    private var progSolid = 0
    private var progComposite = 0
    private var progDisplay = 0
    private var progBake = 0
    private var progDab = 0
    private var quadVbo = 0
    private var dabVbo = 0
    private var dabVao = 0
    private var quadVao = 0
    private lateinit var compA: RenderTarget
    private lateinit var compB: RenderTarget
    private lateinit var stroke: RenderTarget
    /** Per-dab stroke color (premultiplied), only allocated once a brush needs it. */
    private var colorBuf: RenderTarget? = null

    private fun colorTarget(): RenderTarget =
        colorBuf ?: RenderTarget(docWidth, docHeight).also {
            it.bind()
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            colorBuf = it
        }

    private val docProj = FloatArray(16)
    private val tmpM = FloatArray(16)
    private val tmpM2 = FloatArray(16)
    private val view4 = FloatArray(16)
    private val screenMvp = FloatArray(16)

    /**
     * Segments produced by the input thread. The renderer gets only one render token per
     * frame; each frame drains everything that arrived since, so input at 240 Hz never
     * queues up behind a 120 Hz display (that backlog was the visible lag).
     */
    private val inbox = java.util.concurrent.ConcurrentLinkedQueue<StrokeSegment>()
    private val frontRequested = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Called on the UI thread. Returns true if the caller must request a front-buffer render. */
    fun submit(seg: StrokeSegment): Boolean {
        inbox.add(seg)
        return frontRequested.compareAndSet(false, true)
    }

    private var strokeActive = false
    private lateinit var pred: RenderTarget
    private val predBounds = IRect()
    private val frameDirty = IRect()
    private var strokeStyle: StrokeStyle? = null
    private val strokeBounds = IRect()
    private val dirtyTmp = IRect()
    private var dabFloats = Gl.floatBuffer(DabBuffer.STRIDE * 1024)

    // ---------------------------------------------------------------- init

    private fun ensureInit() {
        if (initialized) return
        initialized = true
        progSolid = Gl.program(Shaders.RECT_VS, Shaders.SOLID_FS)
        progComposite = Gl.program(Shaders.RECT_VS, Shaders.COMPOSITE_FS)
        progDisplay = Gl.program(Shaders.RECT_VS, Shaders.DISPLAY_FS)
        progBake = Gl.program(Shaders.RECT_VS, Shaders.STROKE_BAKE_FS)
        progDab = Gl.program(Shaders.DAB_VS, Shaders.DAB_FS)

        val bufs = IntArray(2)
        GLES30.glGenBuffers(2, bufs, 0)
        quadVbo = bufs[0]; dabVbo = bufs[1]
        val quad = Gl.floatBuffer(8).apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); position(0) }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 8 * 4, quad, GLES30.GL_STATIC_DRAW)

        val vaos = IntArray(2)
        GLES30.glGenVertexArrays(2, vaos, 0)
        quadVao = vaos[0]; dabVao = vaos[1]
        GLES30.glBindVertexArray(quadVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)

        GLES30.glBindVertexArray(dabVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, dabVbo)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, DabBuffer.STRIDE * 4, 0)
        GLES30.glVertexAttribDivisor(1, 1)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, DabBuffer.STRIDE * 4, 16)
        GLES30.glVertexAttribDivisor(2, 1)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, DabBuffer.STRIDE * 4, 20)
        GLES30.glVertexAttribDivisor(3, 1)
        GLES30.glBindVertexArray(0)

        compA = RenderTarget(docWidth, docHeight)
        compB = RenderTarget(docWidth, docHeight)
        val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        val halfFloat = ext.contains("GL_EXT_color_buffer_half_float") || ext.contains("GL_EXT_color_buffer_float")
        val hdrStroke = if (halfFloat) {
            runCatching {
                RenderTarget(docWidth, docHeight, GLES30.GL_R16F, GLES30.GL_RED, GLES30.GL_HALF_FLOAT)
            }.getOrNull()
        } else {
            null
        }
        stroke = hdrStroke ?: RenderTarget(docWidth, docHeight, GLES30.GL_R8, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE)
        pred = if (hdrStroke != null) {
            RenderTarget(docWidth, docHeight, GLES30.GL_R16F, GLES30.GL_RED, GLES30.GL_HALF_FLOAT)
        } else {
            RenderTarget(docWidth, docHeight, GLES30.GL_R8, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE)
        }
        Log.i(TAG, "GL: ${GLES30.glGetString(GLES30.GL_VERSION)} / ${GLES30.glGetString(GLES30.GL_RENDERER)}")

        Matrix.orthoM(docProj, 0, 0f, docWidth.toFloat(), 0f, docHeight.toFloat(), -1f, 1f)

        val doc = Document(docWidth, docHeight)
        doc.layers.add(Layer(doc.newLayerId(), "Layer 1", RenderTarget(docWidth, docHeight)))
        doc.currentIndex = 0
        document = doc
        compositeRegion(IRect(0, 0, docWidth, docHeight))
        main.post { listener.onDocumentReady(docWidth, docHeight) }
    }

    // ------------------------------------------------------- render callbacks

    override fun onDrawFrontBufferedLayer(
        eglManager: EGLManager,
        width: Int,
        height: Int,
        bufferInfo: BufferInfo,
        transform: FloatArray,
        param: Int,
    ) {
        this.eglManager = eglManager
        val target = Gl.currentFramebuffer()
        ensureInit()
        drainInbox(withPrediction = true)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target)
        GLES30.glViewport(0, 0, bufferInfo.width, bufferInfo.height)
        computeScreenMvp(bufferInfo, transform)
        drawDocument()
    }

    override fun onDrawMultiBufferedLayer(
        eglManager: EGLManager,
        width: Int,
        height: Int,
        bufferInfo: BufferInfo,
        transform: FloatArray,
        params: Collection<Int>,
    ) {
        this.eglManager = eglManager
        val target = Gl.currentFramebuffer()
        ensureInit()
        drainInbox(withPrediction = false)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target)
        GLES30.glViewport(0, 0, bufferInfo.width, bufferInfo.height)
        GLES30.glClearColor(BG_R, BG_G, BG_B, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        computeScreenMvp(bufferInfo, transform)
        drawDocument()
    }

    /** Processes every queued segment, updates the prediction and recomposites once. */
    private fun drainInbox(withPrediction: Boolean) {
        frontRequested.set(false)
        frameDirty.setEmpty()
        var latestPrediction: DabBuffer? = null
        while (true) {
            val seg = inbox.poll() ?: break
            processSegment(seg, frameDirty)
            if (seg.end || seg.cancel) latestPrediction = null
            else if (seg.predicted != null) latestPrediction = seg.predicted
        }
        // Remove last frame's prediction.
        if (!predBounds.isEmpty) {
            clearRegion(pred, predBounds)
            frameDirty.union(predBounds)
            predBounds.setEmpty()
        }
        val style = strokeStyle
        val p = latestPrediction
        if (withPrediction && strokeActive && style != null && p != null && p.count > 0) {
            pred.bind()
            drawDabs(p, docProj, MODE_COVERAGE, style)
            dabBounds(p, predBounds)
            predBounds.clip(docWidth, docHeight)
            frameDirty.union(predBounds)
        }
        if (!frameDirty.isEmpty) compositeRegion(frameDirty)
    }
    private fun computeScreenMvp(bufferInfo: BufferInfo, transform: FloatArray) {
        Matrix.orthoM(tmpM, 0, 0f, bufferInfo.width.toFloat(), 0f, bufferInfo.height.toFloat(), -1f, 1f)
        Matrix.multiplyMM(tmpM2, 0, tmpM, 0, transform, 0)
        val v = viewMatrix
        // android.graphics.Matrix (row-major 3x3 affine) -> column-major 4x4
        view4.fill(0f)
        view4[0] = v[0]; view4[4] = v[1]; view4[12] = v[2]
        view4[1] = v[3]; view4[5] = v[4]; view4[13] = v[5]
        view4[10] = 1f; view4[15] = 1f
        Matrix.multiplyMM(screenMvp, 0, tmpM2, 0, view4, 0)
    }

    private fun drawDocument() {
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(progDisplay)
        bindTex(0, compA.texture, progDisplay, "uTex")
        GLES30.glUniform2f(loc(progDisplay, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
        drawRect(progDisplay, screenMvp, 0f, 0f, docWidth.toFloat(), docHeight.toFloat())
    }

    // ------------------------------------------------------------- strokes

    private fun processSegment(seg: StrokeSegment, dirty: IRect) {
        if (seg.consumed) return
        seg.consumed = true
        val doc = document ?: return
        if (seg.begin) {
            if (strokeActive) bakeStroke() // safety: never lose a previous stroke
            strokeActive = doc.current != null
            strokeStyle = seg.style
            strokeBounds.setEmpty()
        }
        if (!strokeActive) return
        val style = strokeStyle ?: return
        val replace = seg.replace
        if (replace != null) {
            // End taper: redraw the whole stroke with the tapered dabs.
            val old = strokeBounds.copy()
            old.clip(docWidth, docHeight)
            clearStrokeRegion(old)
            dirty.union(old)
            strokeBounds.union(old)
            drawStrokeDabs(replace, style, dirty)
        } else if (seg.dabs.count > 0) {
            drawStrokeDabs(seg.dabs, style, dirty)
        }
        if (seg.cancel) {
            discardStroke()
        } else if (seg.end) {
            bakeStroke()
        }
    }

    private fun drawStrokeDabs(d: DabBuffer, style: StrokeStyle, dirty: IRect) {
        if (d.count == 0) return
        stroke.bind()
        drawDabs(d, docProj, MODE_COVERAGE, style)
        if (style.brush.hasColorDynamics && !style.erase) {
            colorTarget().bind()
            drawDabs(d, docProj, MODE_DAB_COLOR, style)
        }
        dabBounds(d, dirtyTmp)
        dirtyTmp.clip(docWidth, docHeight)
        strokeBounds.union(dirtyTmp)
        dirty.union(dirtyTmp)
    }

    private fun clearRegion(t: RenderTarget, r: IRect) {
        if (r.isEmpty) return
        t.bind()
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(r.left, r.top, r.width, r.height)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private fun dabBounds(d: DabBuffer, out: IRect) {
        out.setEmpty()
        val a = d.data
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until d.count) {
            val o = i * DabBuffer.STRIDE
            val rad = a[o + 2] + 2f
            l = minOf(l, a[o] - rad); r = maxOf(r, a[o] + rad)
            t = minOf(t, a[o + 1] - rad); b = maxOf(b, a[o + 1] + rad)
        }
        if (d.count > 0) out.union(floor(l).toInt(), floor(t).toInt(), ceil(r).toInt(), ceil(b).toInt())
    }

    private fun drawDabs(d: DabBuffer, mvp: FloatArray, mode: Int, style: StrokeStyle) {
        val n = d.count * DabBuffer.STRIDE
        if (dabFloats.capacity() < n) dabFloats = Gl.floatBuffer(n * 2)
        dabFloats.clear()
        dabFloats.put(d.data, 0, n)
        dabFloats.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, dabVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, n * 4, dabFloats, GLES30.GL_STREAM_DRAW)

        val brush = style.brush
        GLES30.glUseProgram(progDab)
        GLES30.glUniformMatrix4fv(loc(progDab, "uMvp"), 1, false, mvp, 0)
        GLES30.glUniform1f(loc(progDab, "uHardness"), brush.hardness)
        GLES30.glUniform1f(loc(progDab, "uRoundness"), brush.roundness.coerceIn(0.05f, 1f))
        val shapeTex = textureFor(brush.shape, repeat = false)
        GLES30.glUniform1i(loc(progDab, "uShapeMode"), if (shapeTex != 0) 1 else 0)
        bindTex(0, shapeTex, progDab, "uShape")
        val grainTex = if (brush.grainDepth > 0f) textureFor(brush.grain, repeat = true) else 0
        GLES30.glUniform1i(loc(progDab, "uGrainMode"), if (grainTex == 0) 0 else if (brush.grainMoving) 2 else 1)
        bindTex(1, grainTex, progDab, "uGrain")
        GLES30.glUniform1f(loc(progDab, "uGrainScale"), BrushTextures.GRAIN_SIZE * brush.grainScale.coerceAtLeast(0.05f))
        GLES30.glUniform1f(loc(progDab, "uGrainDepth"), style.grainDepth.coerceIn(0f, 1f))
        GLES30.glUniform1i(loc(progDab, "uGrainFollow"), if (brush.grainFollowSize) 1 else 0)
        val gr = Math.toRadians(brush.grainRotation.toDouble())
        GLES30.glUniform2f(loc(progDab, "uGrainRot"), kotlin.math.cos(gr).toFloat(), kotlin.math.sin(gr).toFloat())
        GLES30.glUniform2f(loc(progDab, "uGrainOffset"), style.grainOffsetX, style.grainOffsetY)
        GLES30.glUniform1f(loc(progDab, "uBoost"), brush.densityBoost.coerceIn(1f, 64f))
        GLES30.glEnable(GLES30.GL_BLEND)
        if (mode == MODE_DAB_COLOR) {
            GLES30.glUniform1i(loc(progDab, "uOutMode"), 2)
            bindTex(2, document?.current?.target?.texture ?: 0, progDab, "uLayer")
            GLES30.glUniform2f(loc(progDab, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
            GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        } else if (mode == MODE_COLOR) {
            GLES30.glUniform1i(loc(progDab, "uOutMode"), 1)
            setColorUniform(progDab, "uColor", style.color, style.opacity)
            GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        } else {
            GLES30.glUniform1i(loc(progDab, "uOutMode"), 0)
            if (brush.buildUp) {
                GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
                GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            } else {
                GLES30.glBlendEquation(GLES30.GL_MAX)
                GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
            }
        }
        GLES30.glBindVertexArray(dabVao)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, d.count)
        GLES30.glBindVertexArray(0)
        GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
        GLES30.glDisable(GLES30.GL_BLEND)
        for (unit in 2 downTo 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
    }

    private fun bakeStroke() {
        val doc = document
        val style = strokeStyle
        val layer = doc?.current
        strokeActive = false
        val r = strokeBounds.copy()
        r.clip(docWidth, docHeight)
        if (doc == null || style == null || layer == null || r.isEmpty) {
            clearStrokeRegion(r)
            return
        }
        val before = readRegion(layer.target, r)
        undo.push(PixelPatch(layer.id, r, PatchData.of(before)))

        layer.target.bind()
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(r.left, r.top, r.width, r.height)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
        when {
            style.erase -> GLES30.glBlendFunc(GLES30.GL_ZERO, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            layer.alphaLock -> GLES30.glBlendFuncSeparate(
                GLES30.GL_DST_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ZERO, GLES30.GL_ONE
            )
            else -> GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        }
        GLES30.glUseProgram(progBake)
        bindTex(0, stroke.texture, progBake, "uStroke")
        GLES30.glUniform2f(loc(progBake, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
        setColorUniform(progBake, "uStrokeColor", style.color, style.opacity, premultiply = false)
        val dyn = colorBuf != null && style.brush.hasColorDynamics
        bindTex(1, colorBuf?.texture ?: 0, progBake, "uColorBuf")
        GLES30.glUniform1i(loc(progBake, "uColorDyn"), if (dyn) 1 else 0)
        drawRect(progBake, docProj, r.left.toFloat(), r.top.toFloat(), r.width.toFloat(), r.height.toFloat())
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)

        clearStrokeRegion(r)
        compositeRegion(r)
        notifyHistory()
    }

    private fun discardStroke() {
        strokeActive = false
        val r = strokeBounds.copy()
        r.clip(docWidth, docHeight)
        clearStrokeRegion(r)
        compositeRegion(r)
    }

    private fun clearStrokeRegion(r: IRect) {
        if (r.isEmpty) return
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(r.left, r.top, r.width, r.height)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        stroke.bind()
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        colorBuf?.let {
            it.bind()
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        strokeBounds.setEmpty()
    }

    // --------------------------------------------------------- compositing

    fun compositeAll() = compositeRegion(IRect(0, 0, docWidth, docHeight))

    fun compositeRegion(region: IRect) {
        val doc = document ?: return
        val r = region.copy()
        r.clip(docWidth, docHeight)
        if (r.isEmpty) return
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(r.left, r.top, r.width, r.height)

        compA.bind()
        if (doc.backgroundVisible) {
            val c = doc.backgroundColor
            GLES30.glClearColor(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f, 1f)
        } else {
            GLES30.glClearColor(0f, 0f, 0f, 0f)
        }
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        var src = compA
        var dst = compB
        val style = strokeStyle
        GLES30.glUseProgram(progComposite)
        GLES30.glUniform2f(loc(progComposite, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
        for ((index, layer) in doc.layers.withIndex()) {
            if (!layer.visible) continue
            dst.bind()
            bindTex(0, src.texture, progComposite, "uDst")
            bindTex(1, layer.target.texture, progComposite, "uLayer")
            bindTex(2, stroke.texture, progComposite, "uStroke")
            bindTex(3, pred.texture, progComposite, "uPred")
            bindTex(4, colorBuf?.texture ?: 0, progComposite, "uColorBuf")
            GLES30.glUniform1f(loc(progComposite, "uOpacity"), layer.opacity)
            GLES30.glUniform1i(loc(progComposite, "uMode"), layer.blendMode.glId)
            val withStroke = strokeActive && style != null && index == doc.currentIndex
            GLES30.glUniform1i(
                loc(progComposite, "uStrokeMode"),
                if (!withStroke) 0 else if (style!!.erase) 2 else 1
            )
            GLES30.glUniform1i(loc(progComposite, "uAlphaLock"), if (layer.alphaLock) 1 else 0)
            if (withStroke) setColorUniform(progComposite, "uStrokeColor", style!!.color, style.opacity, premultiply = false)
            GLES30.glUniform1i(
                loc(progComposite, "uColorDyn"),
                if (withStroke && colorBuf != null && style!!.brush.hasColorDynamics) 1 else 0
            )
            drawRect(progComposite, docProj, r.left.toFloat(), r.top.toFloat(), r.width.toFloat(), r.height.toFloat())
            val t = src; src = dst; dst = t
        }
        if (src !== compA) {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, src.fbo)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, compA.fbo)
            GLES30.glBlitFramebuffer(
                r.left, r.top, r.right, r.bottom, r.left, r.top, r.right, r.bottom,
                GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST
            )
        }
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        for (unit in 0..4) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    // ------------------------------------------------------------ editing ops

    fun performUndo(): Boolean {
        if (strokeActive) return false
        val e = undo.popUndo() ?: return false
        e.undo(this)
        compositeRegion(e.dirty ?: IRect(0, 0, docWidth, docHeight))
        notifyHistory()
        return true
    }

    fun performRedo(): Boolean {
        if (strokeActive) return false
        val e = undo.popRedo() ?: return false
        e.redo(this)
        compositeRegion(e.dirty ?: IRect(0, 0, docWidth, docHeight))
        notifyHistory()
        return true
    }

    fun clearCurrentLayer() {
        ensureInit()
        val layer = document?.current ?: return
        val r = IRect(0, 0, docWidth, docHeight)
        undo.push(PixelPatch(layer.id, r, PatchData.of(readRegion(layer.target, r))))
        layer.target.bind()
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        compositeAll()
        notifyHistory()
    }

    /** Reads the composite color at a document position (eyedropper). */
    fun pickColor(x: Float, y: Float) {
        ensureInit()
        val ix = x.toInt().coerceIn(0, docWidth - 1)
        val iy = y.toInt().coerceIn(0, docHeight - 1)
        val buf = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, compA.fbo)
        GLES30.glReadPixels(ix, iy, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val r = buf.get(0).toInt() and 0xFF
        val g = buf.get(1).toInt() and 0xFF
        val b = buf.get(2).toInt() and 0xFF
        val a = buf.get(3).toInt() and 0xFF
        val color = if (a == 0) {
            Color.WHITE
        } else {
            Color.rgb((r * 255 / a).coerceAtMost(255), (g * 255 / a).coerceAtMost(255), (b * 255 / a).coerceAtMost(255))
        }
        main.post { listener.onColorPicked(color) }
    }

    fun readRegion(target: RenderTarget, r: IRect): ByteArray {
        val buf = ByteBuffer.allocateDirect(r.width * r.height * 4).order(ByteOrder.nativeOrder())
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(r.left, r.top, r.width, r.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val out = ByteArray(r.width * r.height * 4)
        buf.position(0)
        buf.get(out)
        return out
    }

    fun writeRegion(target: RenderTarget, r: IRect, data: ByteArray) {
        val buf = ByteBuffer.allocateDirect(data.size).order(ByteOrder.nativeOrder())
        buf.put(data).position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target.texture)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, r.left, r.top, r.width, r.height,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun notifyHistory() {
        val u = undo.canUndo
        val r = undo.canRedo
        main.post { listener.onHistoryChanged(u, r) }
    }

    // ------------------------------------------------------- brush textures

    private val brushTextures = HashMap<String, Int>()

    /** GL texture for a shape / grain id (uploaded on first use), 0 if none. */
    private fun textureFor(id: String?, repeat: Boolean): Int {
        if (id == null || id == Brush.SHAPE_ROUND) return 0
        brushTextures[id]?.let { return it }
        val t = BrushTextures.get(id) ?: return 0
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val tex = ids[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        val buf = ByteBuffer.allocateDirect(t.data.size).order(ByteOrder.nativeOrder())
        buf.put(t.data).position(0)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, t.size, t.size, 0,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf
        )
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        val wrap = if (repeat) GLES30.GL_REPEAT else GLES30.GL_CLAMP_TO_EDGE
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, wrap)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, wrap)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        brushTextures[id] = tex
        return tex
    }

    /** Forget a texture (e.g. a deleted import). */
    fun dropTexture(id: String) {
        brushTextures.remove(id)?.let { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
    }

    // --------------------------------------------------------------- helpers

    private val locCache = HashMap<Long, Int>()

    private fun loc(program: Int, name: String): Int {
        val key = (program.toLong() shl 32) or (name.hashCode().toLong() and 0xFFFFFFFFL)
        return locCache.getOrPut(key) { GLES30.glGetUniformLocation(program, name) }
    }

    private fun bindTex(unit: Int, tex: Int, program: Int, name: String) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glUniform1i(loc(program, name), unit)
    }

    private fun setColorUniform(program: Int, name: String, color: Int, alpha: Float, premultiply: Boolean = false) {
        val r = Color.red(color) / 255f
        val g = Color.green(color) / 255f
        val b = Color.blue(color) / 255f
        if (premultiply) GLES30.glUniform4f(loc(program, name), r * alpha, g * alpha, b * alpha, alpha)
        else GLES30.glUniform4f(loc(program, name), r, g, b, alpha)
    }

    private fun drawRect(program: Int, mvp: FloatArray, x: Float, y: Float, w: Float, h: Float) {
        GLES30.glUniformMatrix4fv(loc(program, "uMvp"), 1, false, mvp, 0)
        GLES30.glUniform4f(loc(program, "uRect"), x, y, w, h)
        GLES30.glBindVertexArray(quadVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    companion object {
        private const val TAG = "CanvasEngine"
        private const val MODE_COVERAGE = 0
        private const val MODE_COLOR = 1
        private const val MODE_DAB_COLOR = 2
        const val BG_R = 0.106f
        const val BG_G = 0.106f
        const val BG_B = 0.114f
    }
}
