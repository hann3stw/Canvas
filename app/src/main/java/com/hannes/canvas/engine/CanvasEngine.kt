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
import com.hannes.canvas.brush.PaperType
import com.hannes.canvas.brush.BrushTextures
import com.hannes.canvas.brush.DabBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.floor

/** Visual parameters of one stroke. */
data class StrokeStyle(
    val erase: Boolean,
    /** Smudge tool: the dabs drag the existing paint along instead of adding color. */
    val smudge: Boolean = false,
    val color: Int,
    val opacity: Float,
    val brush: Brush,
    /** Per-stroke grain offset (offset jitter) and depth (depth jitter). */
    val grainOffsetX: Float = 0f,
    val grainOffsetY: Float = 0f,
    val grainDepth: Float = brush.grainDepth,
    val paper: PaperType = PaperType.DEFAULT,
    /** Brush size in document px (wet edge radius). */
    val sizePx: Float = 20f,
    /** Per-stroke offset into the pigment cloud texture. */
    val noiseX: Float = 0f,
    val noiseY: Float = 0f,
    /** Painting a selection instead of pixels: 0 no, 1 adding, 2 subtracting. */
    val select: Int = 0,
) {
    /** Color mixing paint: every dab goes straight onto the layer and mixes with what is there. */
    val paint: Boolean get() = !erase && !smudge && select == 0 && brush.colorPickup > 0f
    /** Dabs are applied to the layer one by one (smudge, color mixing) instead of via the stroke buffer. */
    val direct: Boolean get() = smudge || paint

    /** Neighbourhood radius for wet edges, 0 if the brush has none. */
    val edgeRadius: Float get() = if (brush.wetEdges > 0f && !erase && !smudge && select == 0) (sizePx * 0.16f).coerceIn(2f, 36f) else 0f
}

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
    fun onLayersChanged(state: LayersState)
    fun onLayerThumbnail(id: Long, bitmap: android.graphics.Bitmap)
    fun onSelectionChanged(active: Boolean)
    /** A transform started on the given source rect (left, top, right, bottom), or null if there is nothing to transform. */
    fun onTransformStarted(rect: IntArray?)
}

/**
 * All OpenGL work: document textures, stroke buffer, compositing and display.
 * Every method runs on the GL thread of [GLFrontBufferedRenderer].
 */
/** A drawing to start with (loaded from disk or newly created). */
class InitialDocument(
    /** Bottom -> top, with the painted part of each layer (empty if nothing). */
    val layers: List<Pair<Long, LayerProps>>,
    val pixels: Map<Long, com.hannes.canvas.storage.LayerPixels>,
    val currentIndex: Int,
    val backgroundColor: Int,
    val backgroundVisible: Boolean,
)

/** A save point of the drawing, taken on the GL thread. */
class EngineSave(
    val layers: List<Pair<Long, LayerProps>>,
    val currentIndex: Int,
    val backgroundColor: Int,
    val backgroundVisible: Boolean,
    /** Full-size pixels of the layers that changed since the last save point. */
    val changed: Map<Long, ByteArray>,
    val thumb: android.graphics.Bitmap,
)

class CanvasEngine(
    private val docWidth: Int,
    private val docHeight: Int,
    private val listener: EngineListener,
    private val initial: InitialDocument? = null,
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
    private var progMix = 0
    private var progSelBake = 0
    private var progTransform = 0
    private var progRef = 0
    /** Reference overlay (template on the canvas, never painted into the layers). */
    private var refTex = 0
    private var refW = 0
    private var refH = 0
    private var refMatrix: FloatArray? = null
    private var refOpacity = 0.5f
    private var refGray = false
    private val refMvp = FloatArray(16)
    private val refM4 = FloatArray(16)
    /** Float render targets available (stroke coverage, paint reservoir). */
    private var floatTargets = false
    /** Paint reservoir of color mixing brushes: even / odd dab texels (ping-pong). */
    private var mixRes: Array<RenderTarget>? = null
    private val mixProj = FloatArray(16)
    /** Reservoir texel of the latest dab of the current stroke, -1 = none yet. */
    private var mixIndex = -1
    private var mixLastX = 0f
    private var mixLastY = 0f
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
        progMix = Gl.program(Shaders.RECT_VS, Shaders.MIX_FS)
        progSelBake = Gl.program(Shaders.RECT_VS, Shaders.SEL_BAKE_FS)
        progTransform = Gl.program(Shaders.TRANSFORM_VS, Shaders.TRANSFORM_FS)
        progRef = Gl.program(Shaders.RECT_VS, Shaders.REF_FS)
        Matrix.orthoM(mixProj, 0, 0f, MIX_RES_SIZE.toFloat(), 0f, 1f, -1f, 1f)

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
        GLES30.glEnableVertexAttribArray(4)
        GLES30.glVertexAttribPointer(4, 1, GLES30.GL_FLOAT, false, DabBuffer.STRIDE * 4, 36)
        GLES30.glVertexAttribDivisor(4, 1)
        GLES30.glBindVertexArray(0)

        compA = RenderTarget(docWidth, docHeight)
        compB = RenderTarget(docWidth, docHeight)
        val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        val halfFloat = ext.contains("GL_EXT_color_buffer_half_float") || ext.contains("GL_EXT_color_buffer_float")
        floatTargets = halfFloat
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
        val init = initial
        if (init != null && init.layers.isNotEmpty()) {
            for ((id, props) in init.layers) {
                val layer = Layer(id, props.name, RenderTarget(docWidth, docHeight))
                layer.setProps(props)
                val px = init.pixels[id]
                if (px != null && !px.isEmpty) {
                    writeRegion(layer.target, IRect(px.left, px.top, px.left + px.width, px.top + px.height), px.data)
                }
                doc.layers.add(layer)
                doc.reserveIds(id)
                savedLayers.add(id)
            }
            doc.currentIndex = init.currentIndex.coerceIn(0, doc.layers.size - 1)
            doc.backgroundColor = init.backgroundColor or 0xFF000000.toInt()
            doc.backgroundVisible = init.backgroundVisible
        } else {
            doc.layers.add(Layer(doc.newLayerId(), "$layerNamePrefix 1", RenderTarget(docWidth, docHeight)))
            doc.currentIndex = 0
        }
        document = doc
        undo.onChange = { e ->
            dirtyLayers.addAll(e.pixelLayers())
            unsaved = true
        }
        compositeRegion(IRect(0, 0, docWidth, docHeight))
        publishLayers()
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
        // (no prediction for color mixing: the predicted tip would flash in the unmixed paint color)
        if (withPrediction && strokeActive && style != null && !style.direct &&
            p != null && p.count > 0
        ) {
            pred.bind()
            drawDabs(p, docProj, MODE_COVERAGE, style)
            dabBounds(p, predBounds)
            inflate(predBounds, style.edgeRadius)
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
        val st = strokeStyle
        val selStroke = if (strokeActive && st != null) st.select else 0
        GLES30.glUniform1i(loc(progDisplay, "uSelStroke"), selStroke)
        bindTex(2, stroke.texture, progDisplay, "uSelCov")
        bindTex(3, pred.texture, progDisplay, "uSelPred")
        val showSel = selActive && selTarget != null && transform == null
        GLES30.glUniform1i(loc(progDisplay, "uHasSel"), if (showSel) 1 else 0)
        bindTex(1, selTarget?.texture ?: 0, progDisplay, "uSel")
        GLES30.glUniform2f(loc(progDisplay, "uSelOffset"), selOffsetX, selOffsetY)
        GLES30.glUniform1f(loc(progDisplay, "uAntPhase"), ((android.os.SystemClock.uptimeMillis() / 140L) % 1000L).toFloat())
        drawRect(progDisplay, screenMvp, 0f, 0f, docWidth.toFloat(), docHeight.toFloat())
        unbindTextures(4)
        drawReferenceOverlay()
    }

    private fun drawReferenceOverlay() {
        val m = refMatrix ?: return
        if (refTex == 0 || refOpacity <= 0f) return
        // image px -> document (affine a b c / d e f) -> screen
        refM4.fill(0f)
        refM4[0] = m[0]; refM4[4] = m[1]; refM4[12] = m[2]
        refM4[1] = m[3]; refM4[5] = m[4]; refM4[13] = m[5]
        refM4[10] = 1f; refM4[15] = 1f
        Matrix.multiplyMM(refMvp, 0, screenMvp, 0, refM4, 0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(progRef)
        bindTex(0, refTex, progRef, "uTex")
        GLES30.glUniform2f(loc(progRef, "uSize"), refW.toFloat(), refH.toFloat())
        GLES30.glUniform1f(loc(progRef, "uOpacity"), refOpacity)
        GLES30.glUniform1i(loc(progRef, "uGray"), if (refGray) 1 else 0)
        drawRect(progRef, refMvp, 0f, 0f, refW.toFloat(), refH.toFloat())
        unbindTextures(1)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** New template image for the overlay (null removes it). */
    fun setReferenceImage(bmp: android.graphics.Bitmap?) {
        if (refTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(refTex), 0)
            refTex = 0
        }
        if (bmp == null) return
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        refTex = t[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, refTex)
        android.opengl.GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        refW = bmp.width
        refH = bmp.height
    }

    /** Placement (image px -> document: a b c d e f; null hides), opacity and gray view of the overlay. */
    fun setReferencePlacement(m: FloatArray?, opacity: Float, gray: Boolean) {
        refMatrix = m?.copyOf()
        refOpacity = opacity
        refGray = gray
    }

    private var snapMid: RenderTarget? = null
    private var snapSmall: RenderTarget? = null

    /** The whole picture (all layers + background), at most [maxSide] px, for the canvas reference. */
    fun snapshotComposite(maxSide: Int, onReady: (android.graphics.Bitmap) -> Unit) {
        if (document == null) return
        val bmp = readComposite(maxSide)
        main.post { onReady(bmp) }
    }

    // ------------------------------------------------------------- saving

    /** Layers whose pixels changed since the last save point. */
    private val dirtyLayers = HashSet<Long>()
    /** Layers that are on disk. */
    private val savedLayers = HashSet<Long>()
    /** Anything changed since the last save point (pixels, layers, properties, background). */
    private var unsaved = false

    /**
     * Takes a save point: properties of all layers, pixels of the changed ones and a thumbnail.
     * Null while painting or transforming, or when nothing changed (unless [force]).
     */
    fun captureSave(force: Boolean, thumbSide: Int): EngineSave? {
        val doc = document ?: return null
        if (strokeActive || transform != null) return null
        if (!unsaved && !force) return null
        val changed = HashMap<Long, ByteArray>()
        for (l in doc.layers) {
            if (l.id in dirtyLayers || l.id !in savedLayers) changed[l.id] = readRegion(l.target, fullRect)
        }
        dirtyLayers.clear()
        savedLayers.clear()
        doc.layers.forEach { savedLayers.add(it.id) }
        unsaved = false
        return EngineSave(
            layers = doc.layers.map { it.id to it.props() },
            currentIndex = doc.currentIndex,
            backgroundColor = doc.backgroundColor,
            backgroundVisible = doc.backgroundVisible,
            changed = changed,
            thumb = readComposite(thumbSide),
        )
    }

    /** A save could not be written: write everything again next time. */
    fun saveFailed() {
        savedLayers.clear()
        unsaved = true
    }

    private fun readComposite(maxSide: Int): android.graphics.Bitmap {
        val f = maxSide.toFloat() / maxOf(docWidth, docHeight)
        val tw = (docWidth * f).toInt().coerceAtLeast(1)
        val th = (docHeight * f).toInt().coerceAtLeast(1)
        val mid = snapMid?.takeIf { it.width == tw * 2 } ?: RenderTarget(tw * 2, th * 2).also { snapMid?.release(); snapMid = it }
        val small = snapSmall?.takeIf { it.width == tw } ?: RenderTarget(tw, th).also { snapSmall?.release(); snapSmall = it }
        val buf = ByteBuffer.allocateDirect(tw * th * 4).order(ByteOrder.nativeOrder())
        readCompositeInto(mid, small, buf)
        val bmp = android.graphics.Bitmap.createBitmap(tw, th, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)
        return bmp
    }

    /** Scales the composite down into [small] (via [mid], twice its size) and reads it into [buf]. */
    private fun readCompositeInto(mid: RenderTarget, small: RenderTarget, buf: ByteBuffer) {
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, compA.fbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, mid.fbo)
        GLES30.glBlitFramebuffer(0, 0, docWidth, docHeight, 0, 0, mid.width, mid.height, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, mid.fbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, small.fbo)
        GLES30.glBlitFramebuffer(0, 0, mid.width, mid.height, 0, 0, small.width, small.height, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR)
        buf.position(0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, small.fbo)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, small.width, small.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        buf.position(0)
    }

    private var frameMid: RenderTarget? = null
    private var frameSmall: RenderTarget? = null
    private var frameBuf: ByteBuffer? = null

    /**
     * The whole picture at exactly [w] x [h] (premultiplied RGBA, top row first) for the
     * timelapse; null while painting or transforming.
     */
    fun captureFrame(w: Int, h: Int): ByteArray? {
        if (document == null || strokeActive || transform != null) return null
        val small = frameSmall?.takeIf { it.width == w && it.height == h }
            ?: RenderTarget(w, h).also { frameSmall?.release(); frameSmall = it }
        // a middle step at twice the size keeps the downscale smooth (never larger than the drawing)
        val mw = minOf(w * 2, maxOf(w, docWidth))
        val mh = minOf(h * 2, maxOf(h, docHeight))
        val mid = frameMid?.takeIf { it.width == mw && it.height == mh }
            ?: RenderTarget(mw, mh).also { frameMid?.release(); frameMid = it }
        val buf = frameBuf?.takeIf { it.capacity() == w * h * 4 }
            ?: ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()).also { frameBuf = it }
        readCompositeInto(mid, small, buf)
        val out = ByteArray(w * h * 4)
        buf.get(out)
        return out
    }

    /**
     * Puts an image on a new layer above the current one: at its own size in the middle of the
     * canvas, scaled down to fit when it is larger. One undo step.
     * @return false when no layer could be added.
     */
    fun importImageLayer(src: android.graphics.Bitmap): Boolean {
        val doc = document ?: return false
        if (strokeActive || transform != null || doc.layers.size >= maxLayers) return false
        val f = minOf(1f, docWidth.toFloat() / src.width, docHeight.toFloat() / src.height)
        val w = (src.width * f).toInt().coerceIn(1, docWidth)
        val h = (src.height * f).toInt().coerceIn(1, docHeight)
        val scaled = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(scaled).drawBitmap(
            src, null, android.graphics.Rect(0, 0, w, h),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG),
        )
        val data = ByteArray(w * h * 4)
        scaled.copyPixelsToBuffer(ByteBuffer.wrap(data))
        scaled.recycle()
        val index = doc.currentIndex + 1
        val layer = Layer(doc.newLayerId(), nextLayerName(doc), RenderTarget(docWidth, docHeight))
        val r = IRect((docWidth - w) / 2, (docHeight - h) / 2, (docWidth - w) / 2 + w, (docHeight - h) / 2 + h)
        writeRegion(layer.target, r, data)
        doc.layers.add(index, layer)
        doc.currentIndex = index
        undo.push(LayerPresence(layer.id, index, null, presentAfter = true))
        afterLayerChange()
        refreshThumbnail(layer)
        return true
    }

    // ------------------------------------------------------------- strokes

    private fun processSegment(seg: StrokeSegment, dirty: IRect) {
        if (seg.consumed) return
        seg.consumed = true
        val doc = document ?: return
        if (seg.begin) {
            if (strokeActive) bakeStroke() // safety: never lose a previous stroke
            strokeActive = doc.current != null && transform == null
            pullDir[0] = 0f; pullDir[1] = 0f
            mixIndex = -1
            strokeStyle = seg.style
            strokeBounds.setEmpty()
            if (strokeActive && seg.style.direct) beginSmudge()
        }
        if (!strokeActive) return
        val style = strokeStyle ?: return
        val replace = if (style.direct) null else seg.replace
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
        if (style.direct) {
            smudgeDabs(d, style, dirty)
            return
        }
        stroke.bind()
        drawDabs(d, docProj, MODE_COVERAGE, style)
        if (style.brush.hasColorDynamics && !style.erase && style.select == 0) {
            colorTarget().bind()
            drawDabs(d, docProj, MODE_DAB_COLOR, style)
        }
        dabBounds(d, dirtyTmp)
        inflate(dirtyTmp, style.edgeRadius)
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

    private fun inflate(r: IRect, by: Float) {
        if (by <= 0f || r.isEmpty) return
        val n = ceil(by).toInt() + 2
        r.left -= n; r.top -= n; r.right += n; r.bottom += n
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

    /** Stroke direction of the latest dabs (unit vector), for picking up paint behind the brush. */
    private val pullDir = floatArrayOf(0f, 0f)

    private fun updatePullDir(d: DabBuffer) {
        if (d.count < 2) return
        val a = d.data
        val last = (d.count - 1) * DabBuffer.STRIDE
        val dx = a[last] - a[0]
        val dy = a[last + 1] - a[1]
        val len = kotlin.math.sqrt(dx * dx + dy * dy)
        if (len < 0.5f) return
        pullDir[0] = dx / len
        pullDir[1] = dy / len
    }

    private fun mixTargets(): Array<RenderTarget> = mixRes ?: Array(2) {
        if (floatTargets) {
            RenderTarget(MIX_RES_SIZE, 1, GLES30.GL_RGBA16F, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT)
        } else {
            RenderTarget(MIX_RES_SIZE, 1)
        }
    }.also { mixRes = it }

    /**
     * Updates the paint reservoir for one dab: it picks up the color at the leading edge of
     * the dab and refills with fresh paint, at rates per brush radius traveled ([travel]).
     * Returns the reservoir texel of the dab.
     */
    private fun mixDab(style: StrokeStyle, layerTex: Int, x: Float, y: Float, r: Float, dirX: Float, dirY: Float, travel: Float): Int {
        val res = mixTargets()
        val b = style.brush
        val pick = b.colorPickup.coerceIn(0f, 1f) * 0.9f
        val reload = b.colorReload.coerceIn(0f, 1f) * 0.9f
        val prev = mixIndex
        val idx = (prev + 1).mod(MIX_RES_SIZE)
        val pk = if (prev < 0) pick * 0.25f else 1f - (1f - pick).pow(travel)
        val rl = if (prev < 0) 0f else 1f - (1f - reload).pow(travel)
        GLES30.glUseProgram(progMix)
        GLES30.glDisable(GLES30.GL_BLEND)
        res[idx % 2].bind()
        bindTex(0, layerTex, progMix, "uLayerSrc")
        bindTex(1, res[(idx + 1) % 2].texture, progMix, "uRes")
        GLES30.glUniform3f(
            loc(progMix, "uPaint"),
            Color.red(style.color) / 255f, Color.green(style.color) / 255f, Color.blue(style.color) / 255f,
        )
        GLES30.glUniform2f(loc(progMix, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
        GLES30.glUniform1i(loc(progMix, "uPrev"), prev)
        GLES30.glUniform2f(loc(progMix, "uSample"), x + dirX * r * 0.5f, y + dirY * r * 0.5f)
        GLES30.glUniform1f(loc(progMix, "uSampleR"), r * 0.45f)
        GLES30.glUniform1f(loc(progMix, "uPick"), pk)
        GLES30.glUniform1f(loc(progMix, "uReload"), rl)
        drawRect(progMix, mixProj, idx.toFloat(), 0f, 1f, 1f)
        unbindTextures(2)
        mixIndex = idx
        return idx
    }

    private fun drawDabs(
        d: DabBuffer, mvp: FloatArray, mode: Int, style: StrokeStyle,
        first: Int = 0, count: Int = d.count, mixBase: Int = -1,
    ) {
        GLES30.glUseProgram(progDab)
        GLES30.glUniform1i(loc(progDab, "uMixMode"), 0)
        val n = count * DabBuffer.STRIDE
        if (dabFloats.capacity() < n) dabFloats = Gl.floatBuffer(n * 2)
        dabFloats.clear()
        dabFloats.put(d.data, first * DabBuffer.STRIDE, n)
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
        if (mode == MODE_PAINT) {
            GLES30.glUniform1i(loc(progDab, "uOutMode"), 4)
            bindTex(2, compB.texture, progDab, "uLayer")
            GLES30.glUniform2f(loc(progDab, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
            GLES30.glUniform2f(loc(progDab, "uDelta"), smudgeDelta[0], smudgeDelta[1])
            setColorUniform(progDab, "uColor", style.color, style.opacity)
            GLES30.glUniform1f(loc(progDab, "uStretch"), brush.colorStretch.coerceIn(0f, 1f))
            GLES30.glUniform1f(loc(progDab, "uStreak"), brush.colorPickup.coerceIn(0f, 1f) * 0.6f)
            GLES30.glUniform1f(loc(progDab, "uDensityExp"), paintDensityExp)
            GLES30.glUniform1f(loc(progDab, "uTooth"), (brush.paperTooth * style.paper.tooth).coerceIn(0f, 1f))
            GLES30.glUniform1f(loc(progDab, "uToothFine"), brush.toothFineness.coerceIn(0f, 1f))
            bindTex(3, textureFor(style.paper.texture, repeat = true), progDab, "uPaper")
            GLES30.glUniform1f(loc(progDab, "uPaperScale"), style.paper.scale * BrushTextures.PAPER_SIZE)
            bindTex(4, textureFor(PaperType.FINE, repeat = true), progDab, "uFine")
            GLES30.glUniform1f(loc(progDab, "uFineScale"), PaperType.FINE_SIZE.toFloat())
            val res = mixTargets()
            GLES30.glUniform1i(loc(progDab, "uMixMode"), 1)
            GLES30.glUniform1i(loc(progDab, "uMixBase"), mixBase.coerceAtLeast(0))
            bindTex(5, res[0].texture, progDab, "uRes0")
            bindTex(6, res[1].texture, progDab, "uRes1")
            setSelUniforms(progDab, 7)
            GLES30.glDisable(GLES30.GL_BLEND)
        } else if (mode == MODE_SMUDGE) {
            GLES30.glUniform1i(loc(progDab, "uOutMode"), 3)
            bindTex(2, compB.texture, progDab, "uLayer")
            GLES30.glUniform2f(loc(progDab, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
            GLES30.glUniform2f(loc(progDab, "uDelta"), smudgeDelta[0], smudgeDelta[1])
            setColorUniform(progDab, "uColor", style.color, style.opacity)
            setSelUniforms(progDab, 7)
            GLES30.glDisable(GLES30.GL_BLEND)
        } else if (mode == MODE_DAB_COLOR) {
            GLES30.glUniform1i(loc(progDab, "uOutMode"), 2)
            bindTex(2, document?.current?.target?.texture ?: 0, progDab, "uLayer")
            GLES30.glUniform2f(loc(progDab, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
            updatePullDir(d)
            val pull = brush.wetPull.coerceIn(0f, 1f) * 1.5f
            GLES30.glUniform2f(loc(progDab, "uPull"), pullDir[0] * pull, pullDir[1] * pull)
            GLES30.glUniform1f(loc(progDab, "uStreak"), 0f)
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
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, count)
        GLES30.glBindVertexArray(0)
        GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUniform1i(loc(progDab, "uUseSel"), 0)
        for (unit in 7 downTo 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
    }

    private fun bakeStroke() {
        if (strokeStyle?.direct == true) {
            finishSmudge(cancel = false)
            return
        }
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
        if (style.select != 0) {
            bakeSelectionStroke(r, style)
            return
        }
        val before = readRegion(layer.target, r)
        undo.push(PixelPatch(layer.id, r, PatchData.of(before)))

        // copy the layer region, then write layer = applyStroke(copy) without blending
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, layer.target.fbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, compB.fbo)
        GLES30.glBlitFramebuffer(
            r.left, r.top, r.right, r.bottom, r.left, r.top, r.right, r.bottom,
            GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST
        )
        layer.target.bind()
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(r.left, r.top, r.width, r.height)
        GLES30.glUseProgram(progBake)
        bindTex(0, compB.texture, progBake, "uLayerCopy")
        setStrokeUniforms(progBake, style, layer.alphaLock, usePred = false)
        drawRect(progBake, docProj, r.left.toFloat(), r.top.toFloat(), r.width.toFloat(), r.height.toFloat())
        unbindTextures(10)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)

        clearStrokeRegion(r)
        compositeRegion(r)
        notifyHistory()
        refreshThumbnail(layer)
    }

    private fun discardStroke() {
        if (strokeStyle?.direct == true) {
            finishSmudge(cancel = true)
            return
        }
        strokeActive = false
        val r = strokeBounds.copy()
        r.clip(docWidth, docHeight)
        clearStrokeRegion(r)
        compositeRegion(r)
    }

    // ------------------------------------------------------------- smudge

    /** Layer state before the smudge stroke (undo / cancel). */
    private var smudgeBackup: RenderTarget? = null
    private val smudgeOne = DabBuffer(1)
    private var smudgeHasLast = false
    private var smudgeLastX = 0f
    private var smudgeLastY = 0f

    private fun beginSmudge() {
        val layer = document?.current ?: return
        val backup = smudgeBackup ?: RenderTarget(docWidth, docHeight).also { smudgeBackup = it }
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, layer.target.fbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, backup.fbo)
        GLES30.glBlitFramebuffer(
            0, 0, docWidth, docHeight, 0, 0, docWidth, docHeight,
            GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST
        )
        smudgeHasLast = false
    }

    /**
     * Each dab pulls the paint from the previous dab position, one after the other.
     * Color mixing paint additionally lays down the reservoir color (see [mixDab]).
     */
    private fun smudgeDabs(d: DabBuffer, style: StrokeStyle, dirty: IRect) {
        val layer = document?.current ?: return
        val paint = style.paint
        val a = d.data
        for (i in 0 until d.count) {
            val o = i * DabBuffer.STRIDE
            val x = a[o]; val y = a[o + 1]; val r = a[o + 2]
            val first = !smudgeHasLast
            if (first) {
                smudgeHasLast = true
                smudgeLastX = x; smudgeLastY = y
                if (!paint) continue
            }
            val dx = x - smudgeLastX
            val dy = y - smudgeLastY
            smudgeLastX = x; smudgeLastY = y
            var mixBase = -1
            if (paint) {
                val step = kotlin.math.sqrt(dx * dx + dy * dy)
                val rr = r.coerceAtLeast(1f)
                val travel = if (first) 0.5f else (step / rr).coerceIn(0.02f, 2f)
                val dirX = if (step > 0.01f) dx / step else 0f
                val dirY = if (step > 0.01f) dy / step else 0f
                mixBase = mixDab(style, layer.target.texture, x, y, rr, dirX, dirY, travel)
                paintDensityExp = travel
            }
            val ext = r + 3f
            val box = IRect()
            val read = r * 1.15f + 3f // the smudge also reads a small neighbourhood (softening)
            box.union(floor(x - ext).toInt(), floor(y - ext).toInt(), ceil(x + ext).toInt(), ceil(y + ext).toInt())
            val dst = box.copy()
            box.union(floor(x - dx - read).toInt(), floor(y - dy - read).toInt(), ceil(x - dx + read).toInt(), ceil(y - dy + read).toInt())
            box.clip(docWidth, docHeight)
            dst.clip(docWidth, docHeight)
            if (dst.isEmpty || box.isEmpty) continue
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, layer.target.fbo)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, compB.fbo)
            GLES30.glBlitFramebuffer(
                box.left, box.top, box.right, box.bottom, box.left, box.top, box.right, box.bottom,
                GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST
            )
            smudgeOne.clear()
            smudgeOne.add(x, y, r, a[o + 3], a[o + 4], a[o + 5], a[o + 6], a[o + 7], a[o + 8], a[o + 9])
            layer.target.bind()
            smudgeDelta[0] = dx; smudgeDelta[1] = dy
            if (paint) drawDabs(smudgeOne, docProj, MODE_PAINT, style, mixBase = mixBase)
            else drawDabs(smudgeOne, docProj, MODE_SMUDGE, style)
            strokeBounds.union(dst)
            dirty.union(dst)
        }
    }

    private val smudgeDelta = FloatArray(2)
    /** Paint: distance of the current dab from the previous one, in radii. */
    private var paintDensityExp = 1f

    private fun finishSmudge(cancel: Boolean) {
        strokeActive = false
        val layer = document?.current
        val backup = smudgeBackup
        val r = strokeBounds.copy()
        r.clip(docWidth, docHeight)
        strokeBounds.setEmpty()
        if (layer == null || backup == null || r.isEmpty) return
        if (cancel) {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, backup.fbo)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, layer.target.fbo)
            GLES30.glBlitFramebuffer(
                r.left, r.top, r.right, r.bottom, r.left, r.top, r.right, r.bottom,
                GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST
            )
        } else {
            undo.push(PixelPatch(layer.id, r, PatchData.of(readRegion(backup, r))))
            notifyHistory()
        }
        compositeRegion(r)
        if (!cancel) refreshThumbnail(layer)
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
        var base: Layer? = null
        for ((index, layer) in doc.layers.withIndex()) {
            // clipping mask: clipped to the alpha of the nearest normal layer below
            val clipBase = if (layer.clipping) base else null
            if (!layer.clipping) base = layer
            if (!layer.visible) continue
            if (clipBase != null && !clipBase.visible) continue
            dst.bind()
            bindTex(8, clipBase?.let { texOf(it) } ?: 0, progComposite, "uClipBase")
            GLES30.glUniform1i(loc(progComposite, "uClip"), if (clipBase != null) 1 else 0)
            bindTex(0, src.texture, progComposite, "uDst")
            bindTex(1, texOf(layer), progComposite, "uLayer")
            GLES30.glUniform1f(loc(progComposite, "uOpacity"), layer.opacity)
            GLES30.glUniform1i(loc(progComposite, "uMode"), layer.blendMode.glId)
            val withStroke = strokeActive && style != null && !style.direct && style.select == 0 &&
                index == doc.currentIndex
            if (withStroke) {
                setStrokeUniforms(progComposite, style!!, layer.alphaLock, usePred = true)
            } else {
                GLES30.glUniform1i(loc(progComposite, "uStrokeMode"), 0)
            }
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
        unbindTextures(10)
    }

    /**
     * Stroke uniforms of [Shaders.STROKE_LIB]. Texture units: 2 stroke, 3 prediction,
     * 4 per-dab color, 5 paper, 6 pigment clouds, 7 fine grain, 9 selection (0 and 1 belong to the
     * calling shader, 8 to the composite).
     */
    private fun setStrokeUniforms(prog: Int, style: StrokeStyle, alphaLock: Boolean, usePred: Boolean) {
        val b = style.brush
        val wet = !style.erase
        bindTex(2, stroke.texture, prog, "uStroke")
        bindTex(3, pred.texture, prog, "uPred")
        GLES30.glUniform1i(loc(prog, "uUsePred"), if (usePred) 1 else 0)
        GLES30.glUniform2f(loc(prog, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
        GLES30.glUniform1i(loc(prog, "uStrokeMode"), if (style.erase) 2 else 1)
        setColorUniform(prog, "uStrokeColor", style.color, style.opacity, premultiply = false)
        GLES30.glUniform1i(loc(prog, "uAlphaLock"), if (alphaLock) 1 else 0)
        val dyn = colorBuf != null && b.hasColorDynamics && wet
        bindTex(4, colorBuf?.texture ?: 0, prog, "uColorBuf")
        GLES30.glUniform1i(loc(prog, "uColorDyn"), if (dyn) 1 else 0)
        GLES30.glUniform1i(
            loc(prog, "uMultiply"),
            if (!wet) 0 else if (b.transparentPigment) 1 else if (b.pigmentLayering) 2 else 0,
        )
        GLES30.glUniform1f(loc(prog, "uWetEdges"), if (wet) b.wetEdges.coerceIn(0f, 1f) else 0f)
        GLES30.glUniform1f(loc(prog, "uEdgeRadius"), style.edgeRadius)
        GLES30.glUniform1f(loc(prog, "uGranulation"), if (wet) b.granulation.coerceIn(0f, 1f) * style.paper.tooth else 0f)
        GLES30.glUniform1f(loc(prog, "uPigmentVar"), if (wet) b.pigmentVariation.coerceIn(0f, 1f) else 0f)
        GLES30.glUniform1f(loc(prog, "uTooth"), if (wet) (b.paperTooth * style.paper.tooth).coerceIn(0f, 1f) else 0f)
        bindTex(5, textureFor(style.paper.texture, repeat = true), prog, "uPaper")
        GLES30.glUniform1f(loc(prog, "uPaperScale"), style.paper.scale * BrushTextures.PAPER_SIZE)
        bindTex(6, textureFor(PaperType.CLOUDS, repeat = true), prog, "uClouds")
        GLES30.glUniform1f(loc(prog, "uCloudScale"), PaperType.CLOUDS_SCALE * 256f)
        GLES30.glUniform2f(loc(prog, "uNoiseOffset"), style.noiseX, style.noiseY)
        GLES30.glUniform1f(loc(prog, "uToothFine"), b.toothFineness.coerceIn(0f, 1f))
        GLES30.glUniform1f(loc(prog, "uBurnish"), if (b.pigmentLayering) 1f else 0f)
        bindTex(7, textureFor(PaperType.FINE, repeat = true), prog, "uFine")
        GLES30.glUniform1f(loc(prog, "uFineScale"), PaperType.FINE_SIZE.toFloat())
        setSelUniforms(prog, 9)
    }

    /** Paint only inside the selection (if there is one). */
    private fun setSelUniforms(prog: Int, unit: Int) {
        val on = selActive && selTarget != null
        GLES30.glUniform1i(loc(prog, "uUseSel"), if (on) 1 else 0)
        bindTex(unit, if (on) selTarget!!.texture else 0, prog, "uSel")
    }

    private fun unbindTextures(count: Int) {
        for (unit in 0 until count) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    // ------------------------------------------------------------ editing ops

    fun performUndo(): Boolean {
        if (strokeActive || transform != null) return false
        val e = undo.popUndo() ?: return false
        e.undo(this)
        compositeRegion(e.dirty ?: IRect(0, 0, docWidth, docHeight))
        notifyHistory()
        afterHistoryStep(e)
        return true
    }

    fun performRedo(): Boolean {
        if (strokeActive || transform != null) return false
        val e = undo.popRedo() ?: return false
        e.redo(this)
        compositeRegion(e.dirty ?: IRect(0, 0, docWidth, docHeight))
        notifyHistory()
        afterHistoryStep(e)
        return true
    }

    fun clearCurrentLayer() {
        ensureInit()
        if (selActive) {
            clearSelectedPixels()
            return
        }
        val layer = document?.current ?: return
        if (layer.locked) return
        val r = IRect(0, 0, docWidth, docHeight)
        undo.push(PixelPatch(layer.id, r, PatchData.of(readRegion(layer.target, r))))
        layer.target.bind()
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        compositeAll()
        notifyHistory()
        refreshThumbnail(layer)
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

    // ------------------------------------------------------------ layers

    /** Name prefix for new layers ("Layer" / "Ebene"), set by the view from resources. */
    @Volatile var layerNamePrefix = "Layer"

    /** Layers that fit into memory (each one is a full-size RGBA texture). */
    val maxLayers: Int = (1_000_000_000L / (docWidth.toLong() * docHeight * 4)).toInt().coerceIn(4, 50)

    private val fullRect get() = IRect(0, 0, docWidth, docHeight)

    private fun nextLayerName(doc: Document): String {
        val used = doc.layers.mapNotNull { it.name.removePrefix("$layerNamePrefix ").toIntOrNull() }
        return "$layerNamePrefix ${(used.maxOrNull() ?: 0) + 1}"
    }

    private fun afterLayerChange() {
        compositeAll()
        publishLayers()
        notifyHistory()
    }

    private fun afterHistoryStep(e: UndoEntry) {
        if (e is SelectionPatch) return
        if (e !is PixelPatch) publishLayers()
        document?.layers?.forEach { refreshThumbnail(it) }
    }

    fun publishLayers() {
        val doc = document ?: return
        val state = LayersState(
            layers = doc.layers.map { LayerInfo(it.id, it.props()) },
            currentId = doc.current?.id ?: 0L,
            backgroundVisible = doc.backgroundVisible,
            backgroundColor = doc.backgroundColor,
            maxLayers = maxLayers,
        )
        main.post { listener.onLayersChanged(state) }
    }

    /** New empty layer above the current one; it becomes the current layer. */
    fun addLayer() {
        val doc = document ?: return
        if (strokeActive || doc.layers.size >= maxLayers) return
        val index = doc.currentIndex + 1
        val layer = Layer(doc.newLayerId(), nextLayerName(doc), RenderTarget(docWidth, docHeight))
        doc.layers.add(index, layer)
        doc.currentIndex = index
        undo.push(LayerPresence(layer.id, index, null, presentAfter = true))
        afterLayerChange()
        refreshThumbnail(layer)
    }

    fun duplicateLayer(id: Long) {
        val doc = document ?: return
        if (strokeActive || doc.layers.size >= maxLayers) return
        val src = doc.layerById(id) ?: return
        val index = doc.layers.indexOf(src) + 1
        val layer = Layer(doc.newLayerId(), src.name, RenderTarget(docWidth, docHeight))
        layer.setProps(src.props())
        blit(src.target, layer.target, fullRect)
        doc.layers.add(index, layer)
        doc.currentIndex = index
        undo.push(LayerPresence(layer.id, index, null, presentAfter = true))
        afterLayerChange()
        refreshThumbnail(layer)
    }

    fun deleteLayer(id: Long) {
        val doc = document ?: return
        if (strokeActive || doc.layers.size <= 1) return
        val index = doc.layers.indexOfFirst { it.id == id }
        if (index < 0) return
        val snap = takeLayer(id) ?: return
        undo.push(LayerPresence(id, index, snap, presentAfter = false))
        afterLayerChange()
    }

    fun selectLayer(id: Long) {
        val doc = document ?: return
        if (strokeActive) return
        val index = doc.layers.indexOfFirst { it.id == id }
        if (index < 0 || index == doc.currentIndex) return
        doc.currentIndex = index
        publishLayers()
    }

    /** Moves a layer to [to] (bottom = 0). */
    fun moveLayer(id: Long, to: Int) {
        val doc = document ?: return
        if (strokeActive) return
        val from = doc.layers.indexOfFirst { it.id == id }
        val target = to.coerceIn(0, doc.layers.size - 1)
        if (from < 0 || from == target) return
        moveLayerTo(id, target)
        undo.push(LayerMove(id, from, target))
        afterLayerChange()
    }

    /** Property edits; live edits (slider drags) are recorded as one undo step on [commit]. */
    private val liveProps = HashMap<Long, LayerProps>()

    fun setLayerProps(id: Long, props: LayerProps, commit: Boolean = true) {
        val layer = document?.layerById(id) ?: return
        val before = liveProps.getOrPut(id) { layer.props() }
        layer.setProps(props)
        unsaved = true
        if (commit) {
            liveProps.remove(id)
            if (before != props) undo.push(LayerPropsChange(id, before, props))
            notifyHistory()
        }
        compositeAll()
        publishLayers()
    }

    /** Locks the current layer (one undo step) and moves on to the layer below it (else above). */
    fun lockCurrentLayer() {
        val doc = document ?: return
        if (strokeActive) return
        val layer = doc.current ?: return
        if (!layer.locked) setLayerProps(layer.id, layer.props().copy(locked = true))
        val i = doc.currentIndex
        if (doc.layers.size > 1) selectLayer(doc.layers[if (i > 0) i - 1 else i + 1].id)
    }

    /** Paints the layer onto the one below (with its opacity and blend mode) and removes it. */
    fun mergeDown(id: Long) {
        val doc = document ?: return
        if (strokeActive) return
        val index = doc.layers.indexOfFirst { it.id == id }
        if (index <= 0) return
        val upper = doc.layers[index]
        val lower = doc.layers[index - 1]
        if (upper.locked || lower.locked) return
        val full = fullRect
        val before = PatchData.of(readRegion(lower.target, full))
        var clipBase: Layer? = null
        if (upper.clipping) {
            for (i in index - 1 downTo 0) if (!doc.layers[i].clipping) { clipBase = doc.layers[i]; break }
        }
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        compB.bind()
        GLES30.glUseProgram(progComposite)
        GLES30.glUniform2f(loc(progComposite, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
        bindTex(0, lower.target.texture, progComposite, "uDst")
        bindTex(1, upper.target.texture, progComposite, "uLayer")
        bindTex(8, clipBase?.target?.texture ?: 0, progComposite, "uClipBase")
        GLES30.glUniform1i(loc(progComposite, "uClip"), if (clipBase != null) 1 else 0)
        GLES30.glUniform1f(loc(progComposite, "uOpacity"), upper.opacity)
        GLES30.glUniform1i(loc(progComposite, "uMode"), upper.blendMode.glId)
        GLES30.glUniform1i(loc(progComposite, "uStrokeMode"), 0)
        drawRect(progComposite, docProj, 0f, 0f, docWidth.toFloat(), docHeight.toFloat())
        unbindTextures(9)
        blit(compB, lower.target, full)
        val snap = takeLayer(upper.id) ?: return
        doc.currentIndex = doc.layers.indexOf(lower)
        undo.push(
            CompoundEntry(
                listOf(PixelPatch(lower.id, full, before), LayerPresence(upper.id, index, snap, presentAfter = false))
            )
        )
        afterLayerChange()
        refreshThumbnail(lower)
    }

    fun setBackground(visible: Boolean, color: Int) {
        val doc = document ?: return
        unsaved = true
        doc.backgroundVisible = visible
        doc.backgroundColor = color or 0xFF000000.toInt()
        compositeAll()
        publishLayers()
    }

    /** Removes a layer and returns its contents (undo). The selection moves to the layer below. */
    internal fun takeLayer(id: Long): LayerSnapshot? {
        val doc = document ?: return null
        val index = doc.layers.indexOfFirst { it.id == id }
        if (index < 0) return null
        val currentId = doc.current?.id
        val layer = doc.layers[index]
        val snap = LayerSnapshot(id, layer.props(), PatchData.of(readRegion(layer.target, fullRect)))
        layer.target.release()
        doc.layers.removeAt(index)
        doc.currentIndex = if (currentId == id) (index - 1).coerceAtLeast(0)
        else doc.layers.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
        return snap
    }

    /** Puts a removed layer back at [index]; it becomes the current layer. */
    internal fun putLayer(s: LayerSnapshot, index: Int) {
        val doc = document ?: return
        val layer = Layer(s.id, s.props.name, RenderTarget(docWidth, docHeight))
        layer.setProps(s.props)
        writeRegion(layer.target, fullRect, s.pixels.get(docWidth * docHeight * 4))
        val i = index.coerceIn(0, doc.layers.size)
        doc.layers.add(i, layer)
        doc.currentIndex = i
    }

    internal fun moveLayerTo(id: Long, to: Int) {
        val doc = document ?: return
        val from = doc.layers.indexOfFirst { it.id == id }
        if (from < 0) return
        val currentId = doc.current?.id
        val layer = doc.layers.removeAt(from)
        doc.layers.add(to.coerceIn(0, doc.layers.size), layer)
        doc.currentIndex = doc.layers.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
    }

    private fun blit(src: RenderTarget, dst: RenderTarget, r: IRect) {
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, src.fbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, dst.fbo)
        GLES30.glBlitFramebuffer(
            r.left, r.top, r.right, r.bottom, r.left, r.top, r.right, r.bottom,
            GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST
        )
    }

    // ------------------------------------------------------------ fill

    /**
     * Flood fill at a document position on the current layer. The region is found on the current
     * layer or on the visible picture ([allLayers]); see [FloodFill].
     * @return false if nothing was filled.
     */
    fun fill(x: Float, y: Float, color: Int, tolerance: Float, expand: Int, gap: Int, allLayers: Boolean): Boolean {
        val doc = document ?: return false
        val layer = doc.current ?: return false
        if (strokeActive || transform != null || !layer.visible || layer.locked) return false
        val ix = x.toInt()
        val iy = y.toInt()
        if (ix !in 0 until docWidth || iy !in 0 until docHeight) return false
        val ref = readRegion(if (allLayers) compA else layer.target, fullRect)
        val res = FloodFill.run(ref, docWidth, docHeight, ix, iy, (tolerance * 255f).toInt(), expand, gap) ?: return false
        val r = res.rect
        val before = readRegion(layer.target, r)
        val after = before.copyOf()
        FloodFill.apply(after, res.mask, color, layer.alphaLock)
        if (selActive) SelectionMask.limit(before, after, maskArray(), docWidth, r)
        if (after.contentEquals(before)) return false
        undo.push(PixelPatch(layer.id, r, PatchData.of(before)))
        writeRegion(layer.target, r, after)
        compositeRegion(r)
        notifyHistory()
        refreshThumbnail(layer)
        return true
    }

    // ------------------------------------------------------------ selection

    /** Selection mask (one byte per document pixel); all zero while there is no selection. */
    private var selMask: ByteArray? = null
    private var selActive = false
    /** The mask on the GPU (R8), for painting inside the selection and the outline. */
    private var selTarget: RenderTarget? = null
    /** Offset of the selection outline while it is dragged (document px), set by the UI thread. */
    @Volatile var selOffsetX = 0f
    @Volatile var selOffsetY = 0f

    val hasSelection: Boolean get() = selActive

    private fun maskArray(): ByteArray = selMask ?: ByteArray(docWidth * docHeight).also { selMask = it }

    private fun uploadSel(area: IRect) {
        val m = selMask ?: return
        val r = area.copy()
        r.clip(docWidth, docHeight)
        if (r.isEmpty) return
        val t = selTarget ?: RenderTarget(docWidth, docHeight, GLES30.GL_R8, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE)
            .also { selTarget = it }
        val buf = ByteBuffer.allocateDirect(r.width * r.height).order(ByteOrder.nativeOrder())
        for (y in r.top until r.bottom) buf.put(m, y * docWidth + r.left, r.width)
        buf.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t.texture)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, r.left, r.top, r.width, r.height,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun readSel(r: IRect): ByteArray {
        val m = maskArray()
        val out = ByteArray(r.width * r.height)
        for (y in 0 until r.height) System.arraycopy(m, (r.top + y) * docWidth + r.left, out, y * r.width, r.width)
        return out
    }

    private fun writeSel(r: IRect, data: ByteArray) {
        val m = maskArray()
        for (y in 0 until r.height) System.arraycopy(data, y * r.width, m, (r.top + y) * docWidth + r.left, r.width)
    }

    private fun publishSelection() {
        val a = selActive
        main.post { listener.onSelectionChanged(a) }
    }

    /** Undo / redo of a selection change: swaps the stored region and active state with the current ones. */
    internal fun swapSelection(r: IRect, data: ByteArray, active: Boolean): Pair<ByteArray, Boolean> {
        val cur = readSel(r)
        writeSel(r, data)
        val was = selActive
        selActive = active
        uploadSel(r)
        publishSelection()
        return cur to was
    }

    /** Changes the selection as one undo step; [area] is the region [change] may modify. */
    private fun editSelection(area: IRect, change: (ByteArray) -> Unit) {
        if (strokeActive || transform != null) return
        val r = area.copy()
        r.clip(docWidth, docHeight)
        if (r.isEmpty) return
        val m = maskArray()
        val before = readSel(r)
        val wasActive = selActive
        change(m)
        selActive = SelectionMask.bounds(m, docWidth, docHeight) != null
        if (!wasActive && !selActive) return
        undo.push(SelectionPatch(r, PatchData.of(before), wasActive))
        uploadSel(r)
        notifyHistory()
        publishSelection()
    }

    /** Lasso, rectangle and ellipse: [pts] is a closed polygon in document px. */
    fun selectPolygon(pts: FloatArray, op: SelectOp) {
        val res = SelectionMask.rasterPolygon(pts, docWidth, docHeight)
        if (res == null) {
            if (op == SelectOp.NEW) deselect()
            return
        }
        applyShape(res.first, res.second, op)
    }

    /** Magic wand: the connected area at a document position (see [FloodFill]). */
    fun selectWand(x: Float, y: Float, tolerance: Float, expand: Int, gap: Int, allLayers: Boolean, op: SelectOp) {
        val doc = document ?: return
        val layer = doc.current ?: return
        val ix = x.toInt()
        val iy = y.toInt()
        if (ix !in 0 until docWidth || iy !in 0 until docHeight) return
        val ref = readRegion(if (allLayers) compA else layer.target, fullRect)
        val res = FloodFill.run(ref, docWidth, docHeight, ix, iy, (tolerance * 255f).toInt(), expand, gap, rimIntoBarrier = false,
            emptyColor = if (allLayers && doc.backgroundVisible) doc.backgroundColor or (0xFF shl 24) else 0) ?: return
        val shape = ByteArray(res.mask.size) { if (res.mask[it] != 0.toByte()) -1 else 0 }
        applyShape(res.rect, shape, op)
    }

    private fun applyShape(r: IRect, shape: ByteArray, op: SelectOp) {
        val area = if (op == SelectOp.NEW && selActive) fullRect else r
        editSelection(area) { m ->
            if (op == SelectOp.NEW) java.util.Arrays.fill(m, 0.toByte())
            SelectionMask.combine(m, docWidth, r, shape, op)
        }
    }

    /** Selection painting: adds the stroke coverage to the selection or removes it. */
    private fun bakeSelectionStroke(r: IRect, style: StrokeStyle) {
        GLES30.glDisable(GLES30.GL_BLEND)
        compB.bind()
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(r.left, r.top, r.width, r.height)
        GLES30.glUseProgram(progSelBake)
        bindTex(0, stroke.texture, progSelBake, "uStroke")
        GLES30.glUniform2f(loc(progSelBake, "uDocSize"), docWidth.toFloat(), docHeight.toFloat())
        GLES30.glUniform1f(loc(progSelBake, "uOpacity"), style.opacity)
        drawRect(progSelBake, docProj, r.left.toFloat(), r.top.toFloat(), r.width.toFloat(), r.height.toFloat())
        unbindTextures(1)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        val px = readRegion(compB, r)
        val cov = ByteArray(r.width * r.height) { px[it * 4] }
        clearStrokeRegion(r)
        editSelection(r) { m ->
            SelectionMask.combine(m, docWidth, r, cov, if (style.select == 2) SelectOp.SUBTRACT else SelectOp.ADD)
        }
    }

    fun selectAll() = editSelection(fullRect) { java.util.Arrays.fill(it, (-1).toByte()) }

    fun deselect() {
        selOffsetX = 0f; selOffsetY = 0f
        if (selActive) editSelection(fullRect) { java.util.Arrays.fill(it, 0.toByte()) }
    }

    fun invertSelection() = editSelection(fullRect) { SelectionMask.invert(it) }

    /** Soft edge of [radius] document px. */
    fun featherSelection(radius: Int) {
        if (!selActive || radius <= 0) return
        val b = SelectionMask.bounds(maskArray(), docWidth, docHeight) ?: return
        val area = IRect(b.left - radius * 2, b.top - radius * 2, b.right + radius * 2, b.bottom + radius * 2)
        area.clip(docWidth, docHeight)
        editSelection(area) { SelectionMask.feather(it, docWidth, docHeight, area, radius) }
    }

    /** Moves the selection outline (not the pixels) by whole document px. */
    fun moveSelection(dx: Int, dy: Int) {
        selOffsetX = 0f; selOffsetY = 0f
        if (!selActive || (dx == 0 && dy == 0)) return
        editSelection(fullRect) { SelectionMask.shift(it, docWidth, docHeight, dx, dy) }
    }

    private fun selectionBounds(): IRect? = if (selActive) SelectionMask.bounds(maskArray(), docWidth, docHeight) else null

    /** Deletes the selected pixels of the current layer. */
    fun clearSelectedPixels() {
        val layer = document?.current ?: return
        if (strokeActive) return
        val r = selectionBounds() ?: return
        if (layer.alphaLock || layer.locked) return
        val before = readRegion(layer.target, r)
        val after = ByteArray(before.size)
        SelectionMask.limit(before, after, maskArray(), docWidth, r)
        commitPixels(layer, r, before, after)
    }

    /** Fills the selection on the current layer with [color]. */
    fun fillSelection(color: Int) {
        val layer = document?.current ?: return
        if (strokeActive || layer.locked) return
        val r = selectionBounds() ?: return
        val before = readRegion(layer.target, r)
        val after = before.copyOf()
        FloodFill.apply(after, ByteArray(r.width * r.height) { FloodFill.CORE }, color, layer.alphaLock)
        SelectionMask.limit(before, after, maskArray(), docWidth, r)
        commitPixels(layer, r, before, after)
    }

    private fun commitPixels(layer: Layer, r: IRect, before: ByteArray, after: ByteArray) {
        if (after.contentEquals(before)) return
        undo.push(PixelPatch(layer.id, r, PatchData.of(before)))
        writeRegion(layer.target, r, after)
        compositeRegion(r)
        notifyHistory()
        refreshThumbnail(layer)
    }

    /** Copies (or cuts, [cut]) the selected pixels of the current layer onto a new layer above it. */
    fun selectionToNewLayer(cut: Boolean): Boolean {
        val doc = document ?: return false
        val layer = doc.current ?: return false
        if (strokeActive || doc.layers.size >= maxLayers) return false
        val r = selectionBounds() ?: return false
        val px = readRegion(layer.target, r)
        val copy = px.copyOf()
        SelectionMask.limit(ByteArray(px.size), copy, maskArray(), docWidth, r)
        val entries = ArrayList<UndoEntry>()
        if (cut && !layer.alphaLock && !layer.locked) {
            val rest = ByteArray(px.size)
            SelectionMask.limit(px, rest, maskArray(), docWidth, r)
            entries.add(PixelPatch(layer.id, r, PatchData.of(px)))
            writeRegion(layer.target, r, rest)
            refreshThumbnail(layer)
        }
        val index = doc.currentIndex + 1
        val nl = Layer(doc.newLayerId(), nextLayerName(doc), RenderTarget(docWidth, docHeight))
        writeRegion(nl.target, r, copy)
        doc.layers.add(index, nl)
        doc.currentIndex = index
        entries.add(LayerPresence(nl.id, index, null, presentAfter = true))
        undo.push(CompoundEntry(entries))
        afterLayerChange()
        refreshThumbnail(nl)
        return true
    }

    // ------------------------------------------------------------ transform

    /** A transform in progress: the content floats above the rest of the layer until it is committed. */
    private class TransformSession(
        val layerId: Long,
        val src: IRect,
        /** The floating content (src size, mipmapped). */
        val content: RenderTarget,
        /** The layer as it is shown: rest + transformed content. */
        val preview: RenderTarget,
        /** The whole layer before the transform (undo / cancel). */
        val before: PatchData,
        val hadSelection: Boolean,
    ) {
        val shown = IRect()
    }

    private var transform: TransformSession? = null
    private var meshVbo = 0
    private var meshIbo = 0
    private var meshVao = 0
    private var meshVerts = Gl.floatBuffer(0)

    val transforming: Boolean get() = transform != null

    private fun texOf(layer: Layer): Int {
        val t = transform
        return if (t != null && t.layerId == layer.id) t.preview.texture else layer.target.texture
    }

    /**
     * Lifts the selected pixels (or the whole layer) of the current layer off into a floating
     * texture. Reports the source rect via [EngineListener.onTransformStarted].
     */
    fun beginTransform() {
        val doc = document ?: return
        val layer = doc.current
        if (layer == null || layer.locked || strokeActive || transform != null) {
            main.post { listener.onTransformStarted(null) }
            return
        }
        val full = readRegion(layer.target, fullRect)
        // only what is painted and selected: an inverted or "select all" selection would
        // otherwise put the box around the whole canvas
        val b = alphaBounds(full, if (selActive) maskArray() else null)
        if (b == null) {
            main.post { listener.onTransformStarted(null) }
            return
        }
        // a transparent border keeps the edges smooth when the content is rotated
        b.left -= 2; b.top -= 2; b.right += 2; b.bottom += 2
        b.clip(docWidth, docHeight)
        val px = ByteArray(b.width * b.height * 4)
        for (y in 0 until b.height) {
            System.arraycopy(full, ((b.top + y) * docWidth + b.left) * 4, px, y * b.width * 4, b.width * 4)
        }
        val float = px.copyOf()
        val rest = ByteArray(px.size)
        if (selActive) {
            SelectionMask.limit(ByteArray(px.size), float, maskArray(), docWidth, b)
            SelectionMask.limit(px, rest, maskArray(), docWidth, b)
        }
        val content = RenderTarget(b.width, b.height)
        writeRegion(content, IRect(0, 0, b.width, b.height), float)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, content.texture)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        writeRegion(layer.target, b, rest)
        val preview = RenderTarget(docWidth, docHeight)
        blit(layer.target, preview, fullRect)
        val s = TransformSession(layer.id, b, content, preview, PatchData.of(full), selActive)
        transform = s
        drawTransformed(s, identityMesh(b))
        compositeRegion(b)
        val r = intArrayOf(b.left, b.top, b.right, b.bottom)
        main.post { listener.onTransformStarted(r) }
    }

    private fun identityMesh(b: IRect): FloatArray {
        val t = TransformState(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        return t.mesh(MESH_N)
    }

    /** New geometry: [mesh] = (MESH_N + 1)^2 vertex positions (document px), see [TransformState.mesh]. */
    fun setTransformMesh(mesh: FloatArray) {
        val s = transform ?: return
        val old = s.shown.copy()
        drawTransformed(s, mesh)
        old.union(s.shown)
        compositeRegion(old)
    }

    private fun meshBounds(mesh: FloatArray): IRect {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until mesh.size / 2) {
            val x = mesh[i * 2]; val y = mesh[i * 2 + 1]
            if (x < l) l = x
            if (x > r) r = x
            if (y < t) t = y
            if (y > b) b = y
        }
        val out = IRect(floor(l).toInt() - 2, floor(t).toInt() - 2, ceil(r).toInt() + 2, ceil(b).toInt() + 2)
        out.clip(docWidth, docHeight)
        return out
    }

    /** Preview = rest of the layer + content drawn on the mesh (only the changed area is redrawn). */
    private fun drawTransformed(s: TransformSession, mesh: FloatArray) {
        val layer = document?.layerById(s.layerId) ?: return
        val nb = meshBounds(mesh)
        val dirty = s.shown.copy()
        dirty.union(nb)
        if (!dirty.isEmpty) blit(layer.target, s.preview, dirty)
        s.preview.bind()
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawMesh(s.content.texture, mesh, maskMode = false)
        GLES30.glDisable(GLES30.GL_BLEND)
        s.shown.left = nb.left; s.shown.top = nb.top; s.shown.right = nb.right; s.shown.bottom = nb.bottom
    }

    private fun drawMesh(tex: Int, mesh: FloatArray, maskMode: Boolean) {
        val n = MESH_N
        if (meshVao == 0) {
            val bufs = IntArray(2)
            GLES30.glGenBuffers(2, bufs, 0)
            meshVbo = bufs[0]; meshIbo = bufs[1]
            val idx = java.nio.ShortBuffer.allocate(n * n * 6)
            for (j in 0 until n) for (i in 0 until n) {
                val a = (j * (n + 1) + i).toShort()
                val b = (a + 1).toShort()
                val c = (a + n + 1).toShort()
                val d = (c + 1).toShort()
                idx.put(a); idx.put(b); idx.put(c); idx.put(b); idx.put(d); idx.put(c)
            }
            val ib = ByteBuffer.allocateDirect(n * n * 6 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
            idx.position(0); ib.put(idx); ib.position(0)
            val vaos = IntArray(1)
            GLES30.glGenVertexArrays(1, vaos, 0)
            meshVao = vaos[0]
            GLES30.glBindVertexArray(meshVao)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, meshIbo)
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, n * n * 6 * 2, ib, GLES30.GL_STATIC_DRAW)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, meshVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
            GLES30.glBindVertexArray(0)
            meshVerts = Gl.floatBuffer((n + 1) * (n + 1) * 4)
        }
        meshVerts.clear()
        for (j in 0..n) for (i in 0..n) {
            val k = (j * (n + 1) + i) * 2
            meshVerts.put(mesh[k]); meshVerts.put(mesh[k + 1])
            meshVerts.put(i.toFloat() / n); meshVerts.put(j.toFloat() / n)
        }
        meshVerts.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, meshVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, (n + 1) * (n + 1) * 16, meshVerts, GLES30.GL_STREAM_DRAW)
        GLES30.glUseProgram(progTransform)
        GLES30.glUniformMatrix4fv(loc(progTransform, "uMvp"), 1, false, docProj, 0)
        GLES30.glUniform1i(loc(progTransform, "uMaskMode"), if (maskMode) 1 else 0)
        bindTex(0, tex, progTransform, "uSrc")
        GLES30.glBindVertexArray(meshVao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, n * n * 6, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glBindVertexArray(0)
        unbindTextures(1)
    }

    /** Applies the transform to the layer (and the selection) as one undo step. */
    fun commitTransform(mesh: FloatArray?) {
        val s = transform ?: return
        val doc = document ?: return
        val layer = doc.layerById(s.layerId)
        if (layer == null) {
            endTransform(s)
            return
        }
        if (mesh != null) drawTransformed(s, mesh)
        blit(s.preview, layer.target, fullRect)
        val entries = ArrayList<UndoEntry>()
        entries.add(PixelPatch(layer.id, fullRect, s.before))
        if (s.hadSelection && mesh != null) {
            val m = maskArray()
            val oldMask = m.copyOf()
            // the selection follows the content: draw the mask on the same mesh
            val b = s.src
            val maskTex = RenderTarget(b.width, b.height, GLES30.GL_R8, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE)
            val buf = ByteBuffer.allocateDirect(b.width * b.height).order(ByteOrder.nativeOrder())
            for (y in b.top until b.bottom) buf.put(m, y * docWidth + b.left, b.width)
            buf.position(0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex.texture)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, b.width, b.height, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            compB.bind()
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            GLES30.glDisable(GLES30.GL_BLEND)
            drawMesh(maskTex.texture, mesh, maskMode = true)
            maskTex.release()
            val px = readRegion(compB, fullRect)
            for (i in m.indices) m[i] = px[i * 4]
            SelectionMask.solidifyEdges(m, docWidth, docHeight)
            val was = selActive
            selActive = SelectionMask.bounds(m, docWidth, docHeight) != null
            entries.add(SelectionPatch(IRect(0, 0, docWidth, docHeight), PatchData.of(oldMask), was))
            uploadSel(fullRect)
            publishSelection()
        }
        undo.push(if (entries.size == 1) entries[0] else CompoundEntry(entries))
        endTransform(s)
        notifyHistory()
        refreshThumbnail(layer)
    }

    /** Puts the layer back as it was. */
    fun cancelTransform() {
        val s = transform ?: return
        document?.layerById(s.layerId)?.let { writeRegion(it.target, fullRect, s.before.get(docWidth * docHeight * 4)) }
        endTransform(s)
    }

    private fun endTransform(s: TransformSession) {
        transform = null
        s.content.release()
        s.preview.release()
        compositeAll()
    }

    /** Bounds of the painted pixels (alpha > 0), limited to [mask] != 0 when given. */
    private fun alphaBounds(px: ByteArray, mask: ByteArray? = null): IRect? {
        var minX = docWidth; var minY = docHeight; var maxX = -1; var maxY = -1
        fun on(i: Int) = px[i * 4 + 3] != 0.toByte() && (mask == null || mask[i] != 0.toByte())
        for (y in 0 until docHeight) {
            val row = y * docWidth
            var first = -1
            for (x in 0 until docWidth) if (on(row + x)) { first = x; break }
            if (first < 0) continue
            var last = first
            for (x in docWidth - 1 downTo first) if (on(row + x)) { last = x; break }
            if (first < minX) minX = first
            if (last > maxX) maxX = last
            if (y < minY) minY = y
            maxY = y
        }
        return if (maxX < 0) null else IRect(minX, minY, maxX + 1, maxY + 1)
    }

    // ------------------------------------------------------- thumbnails

    /** Thumbnails are only rendered while the layers panel is open (readPixels stalls the GPU). */
    private var thumbnailsWanted = false
    private var thumbMid: RenderTarget? = null
    private var thumbSmall: RenderTarget? = null

    fun setThumbnailsWanted(on: Boolean) {
        thumbnailsWanted = on
        if (on) document?.layers?.forEach { refreshThumbnail(it) }
    }

    private fun refreshThumbnail(layer: Layer) {
        if (!thumbnailsWanted) return
        val tw = THUMB_SIZE
        val th = (THUMB_SIZE * docHeight / docWidth).coerceAtLeast(1)
        val mid = thumbMid ?: RenderTarget(tw * 4, th * 4).also { thumbMid = it }
        val small = thumbSmall ?: RenderTarget(tw, th).also { thumbSmall = it }
        // two linear steps keep the downscale from aliasing too much
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, layer.target.fbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, mid.fbo)
        GLES30.glBlitFramebuffer(0, 0, docWidth, docHeight, 0, 0, mid.width, mid.height, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, mid.fbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, small.fbo)
        GLES30.glBlitFramebuffer(0, 0, mid.width, mid.height, 0, 0, tw, th, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR)
        val buf = ByteBuffer.allocateDirect(tw * th * 4).order(ByteOrder.nativeOrder())
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, small.fbo)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, tw, th, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        buf.position(0)
        val bmp = android.graphics.Bitmap.createBitmap(tw, th, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)
        val id = layer.id
        main.post { listener.onLayerThumbnail(id, bmp) }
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
        private const val THUMB_SIZE = 160
        /** Cells per side of the transform mesh. */
        const val MESH_N = 32
        private const val MODE_COVERAGE = 0
        private const val MODE_COLOR = 1
        private const val MODE_DAB_COLOR = 2
        /** Texels of the paint reservoir; must match RES_SIZE in Shaders.DAB_VS. */
        private const val MIX_RES_SIZE = 256
        private const val MODE_PAINT = 4
        private const val MODE_SMUDGE = 3
        const val BG_R = 0.106f
        const val BG_G = 0.106f
        const val BG_B = 0.114f
    }
}
