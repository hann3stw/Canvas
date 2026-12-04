package com.hannes.canvas.ui

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import com.hannes.canvas.R
import com.hannes.canvas.brush.Brush
import com.hannes.canvas.brush.PaperType
import com.hannes.canvas.brush.BrushLibrary
import com.hannes.canvas.brush.BuiltinBrushes
import com.hannes.canvas.brush.procreate.AndroidPngDecoder
import com.hannes.canvas.brush.procreate.ImportException
import com.hannes.canvas.brush.procreate.ProcreateImporter
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.hannes.canvas.settings.PenAction
import com.hannes.canvas.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.hannes.canvas.engine.CanvasEngine
import com.hannes.canvas.engine.LayerProps
import com.hannes.canvas.engine.LayersState
import com.hannes.canvas.engine.SelectOp
import com.hannes.canvas.engine.TransformMode
import com.hannes.canvas.storage.DrawingStore

enum class Tool { BRUSH, ERASER, SMUDGE, FILL, SELECT, TRANSFORM }

enum class TransformAction { FLIP_H, FLIP_V, ROTATE_90, RESET }

/** Transform box as drawn over the canvas (view px). */
data class TransformOverlay(
    val outline: List<androidx.compose.ui.geometry.Offset>,
    val grid: List<List<androidx.compose.ui.geometry.Offset>>,
    val handles: List<androidx.compose.ui.geometry.Offset>,
    val rotate: androidx.compose.ui.geometry.Offset?,
    val rotateFrom: androidx.compose.ui.geometry.Offset?,
)

/** Kinds of the selection tool. */
enum class SelectShape { LASSO, RECT, ELLIPSE, WAND, PAINT, MOVE }

/** Short on-screen message describing the action that was triggered. */
data class Feedback(
    @StringRes val res: Int,
    @StringRes val argRes: Int? = null,
    val arg: String? = null,
    val seq: Long,
    val args: List<Any>? = null,
    val durationMs: Long = 1100,
)

data class Loupe(val x: Float, val y: Float, val color: Int)

/** Operations the controller needs from the canvas view (GL side). */
interface CanvasBridge {
    fun undo()
    fun redo()
    fun clearLayer()
    fun fitToScreen()
    /** Flood fill at a position in view (= window) pixels. */
    fun fillAtView(x: Float, y: Float)
    /** Runs a layer operation on the GL thread and redraws. */
    fun layers(op: CanvasEngine.() -> Unit)
    fun beginTransform()
    fun commitTransform()
    fun cancelTransform()
    fun transformAction(a: TransformAction)
    fun refreshTransformOverlay()
    val docWidth: Int
    val docHeight: Int
    /** Template picture drawn over the canvas (null removes it). */
    fun setReferenceImage(bmp: Bitmap?)
    /** Template placement, image px -> document (a b c d e f); null hides it. */
    fun setReferencePlacement(m: FloatArray?, opacity: Float, gray: Boolean)
    /** Picture of the whole drawing, at most [maxSide] px (delivered on the main thread). */
    fun snapshotCanvas(maxSide: Int, onReady: (Bitmap) -> Unit)
    /** Takes a save point (null: nothing to save right now); answered on the GL thread, also after release(). */
    fun captureSave(force: Boolean, onReady: (com.hannes.canvas.engine.EngineSave?) -> Unit)
    fun saveFailed()
    /** Picture for the timelapse at [w] x [h], delivered on the GL thread (not while painting). */
    fun captureFrame(w: Int, h: Int, onReady: (ByteArray?) -> Unit)
}

/**
 * UI-thread state of the drawing screen: tools, brush, color, sliders and actions.
 */
class CanvasController(
    context: Context,
    val settings: SettingsRepository,
    val library: BrushLibrary,
) {
    var bridge: CanvasBridge? = null

    private val prefs = context.getSharedPreferences("tool_state", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val saveRunnable = Runnable { saveState() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _tool = MutableStateFlow(Tool.BRUSH)
    val tool: StateFlow<Tool> = _tool.asStateFlow()

    private val _brush = MutableStateFlow(library.byId(BuiltinBrushes.DEFAULT_BRUSH) ?: BuiltinBrushes.ink)
    val brush: StateFlow<Brush> = _brush.asStateFlow()
    private val _eraserBrush = MutableStateFlow(library.byId(BuiltinBrushes.DEFAULT_ERASER) ?: BuiltinBrushes.hardEraser)
    val eraserBrush: StateFlow<Brush> = _eraserBrush.asStateFlow()
    private val _smudgeBrush = MutableStateFlow(library.byId(BuiltinBrushes.DEFAULT_SMUDGE) ?: BuiltinBrushes.blender)
    val smudgeBrush: StateFlow<Brush> = _smudgeBrush.asStateFlow()

    /** The brush the given tool paints with. */
    fun brushFor(tool: Tool): Brush = when (tool) {
        Tool.BRUSH, Tool.FILL -> _brush.value
        Tool.SELECT -> BuiltinBrushes.hardEraser
        Tool.TRANSFORM -> _brush.value
        Tool.ERASER -> _eraserBrush.value
        Tool.SMUDGE -> _smudgeBrush.value
    }

    /** Size (px) and opacity per tool+brush, like Procreate remembers them. */
    private val sizes = HashMap<String, Float>()
    private val opacities = HashMap<String, Float>()

    private val _size = MutableStateFlow(BuiltinBrushes.ink.defaultSize)
    val size: StateFlow<Float> = _size.asStateFlow()
    private val _opacity = MutableStateFlow(1f)
    val opacity: StateFlow<Float> = _opacity.asStateFlow()

    private val _smoothingOverride = MutableStateFlow<Float?>(null)
    val smoothingOverride: StateFlow<Float?> = _smoothingOverride.asStateFlow()

    private val _color = MutableStateFlow(Color.rgb(20, 20, 24))
    val color: StateFlow<Int> = _color.asStateFlow()
    private var previousColor = Color.rgb(230, 70, 60)
    /** Secondary color for color dynamics (Procreate style): the previously used color. */
    val secondaryColor: Int get() = previousColor
    private val _recentColors = MutableStateFlow<List<Int>>(emptyList())
    val recentColors: StateFlow<List<Int>> = _recentColors.asStateFlow()

    /** Colors the user saved in the color panel ("My colors"). */
    private val _customColors = MutableStateFlow<List<Int>>(emptyList())
    val customColors: StateFlow<List<Int>> = _customColors.asStateFlow()

    /** Fill: color tolerance 0..1, rim under line edges in px, region from all layers or the current one. */
    var fillTolerance: Float = 0.2f
        set(v) { field = v.coerceIn(0f, 1f); scheduleSave() }
    var fillExpand: Int = 2
        set(v) { field = v.coerceIn(0, 10); scheduleSave() }
    var fillGap: Int = 4
        set(v) { field = v.coerceIn(0, 16); scheduleSave() }
    var fillAllLayers: Boolean = true
        set(v) { field = v; scheduleSave() }

    /** Color drop: position (window px) of the color dragged from the color button, null if none. */
    private val _colorDrop = MutableStateFlow<androidx.compose.ui.geometry.Offset?>(null)
    val colorDrop: StateFlow<androidx.compose.ui.geometry.Offset?> = _colorDrop.asStateFlow()
    fun dragColor(at: androidx.compose.ui.geometry.Offset?) { _colorDrop.value = at }
    fun dropColor() {
        val at = _colorDrop.value ?: return
        _colorDrop.value = null
        bridge?.fillAtView(at.x, at.y)
    }

    // ------------------------------------------------------------ selection

    private val _selectShape = MutableStateFlow(SelectShape.LASSO)
    val selectShape: StateFlow<SelectShape> = _selectShape.asStateFlow()
    fun setSelectShape(v: SelectShape) { _selectShape.value = v; scheduleSave() }

    private val _selectOp = MutableStateFlow(SelectOp.NEW)
    val selectOp: StateFlow<SelectOp> = _selectOp.asStateFlow()
    fun setSelectOp(v: SelectOp) { _selectOp.value = v; scheduleSave() }

    /** Soft edge radius (document px) for the feather action. */
    var featherRadius: Int = 20
        set(v) { field = v.coerceIn(1, 200); scheduleSave() }

    private val _hasSelection = MutableStateFlow(false)
    val hasSelection: StateFlow<Boolean> = _hasSelection.asStateFlow()
    fun onSelectionChanged(active: Boolean) { _hasSelection.value = active }

    /** Outline being drawn with the lasso / rectangle / ellipse (view px, closed), null if none. */
    private val _selectionDraft = MutableStateFlow<List<androidx.compose.ui.geometry.Offset>?>(null)
    val selectionDraft: StateFlow<List<androidx.compose.ui.geometry.Offset>?> = _selectionDraft.asStateFlow()
    fun setSelectionDraft(points: List<androidx.compose.ui.geometry.Offset>?) { _selectionDraft.value = points }

    fun selectAll() = bridge?.layers { selectAll() }
    fun deselect() = bridge?.layers { deselect() }
    fun invertSelection() = bridge?.layers { invertSelection() }
    fun featherSelection() {
        val r = featherRadius
        bridge?.layers { featherSelection(r) }
    }
    fun clearSelection() {
        if (blockIfLocked()) return
        bridge?.layers { clearSelectedPixels() }
        show(R.string.feedback_selection_cleared)
    }
    fun fillSelection() {
        if (blockIfLocked()) return
        val c = _color.value
        bridge?.layers { fillSelection(c) }
    }
    fun selectionToLayer(cut: Boolean) {
        if (cut && blockIfLocked()) return
        val s = _layers.value ?: return
        if (s.layers.size >= s.maxLayers) {
            showImportant(R.string.error_max_layers, s.maxLayers)
            return
        }
        bridge?.layers { selectionToNewLayer(cut) }
        show(if (cut) R.string.feedback_selection_cut else R.string.feedback_selection_copied)
    }

    // transform state (declared before init: restoreState reads it)
    private var toolBeforeTransform = Tool.BRUSH
    private val _transformActive = MutableStateFlow(false)
    val transformActive: StateFlow<Boolean> = _transformActive.asStateFlow()
    private val _transformMode = MutableStateFlow(TransformMode.FREE)
    val transformMode: StateFlow<TransformMode> = _transformMode.asStateFlow()
    /** Corner handles keep the proportions (free mode). */
    private val _transformUniform = MutableStateFlow(true)
    val transformUniform: StateFlow<Boolean> = _transformUniform.asStateFlow()
    private val _transformOverlay = MutableStateFlow<TransformOverlay?>(null)
    val transformOverlay: StateFlow<TransformOverlay?> = _transformOverlay.asStateFlow()

    /** Last used tab of the color panel. */
    var colorTab: Int = 0
        set(v) { field = v; scheduleSave() }

    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private val _feedback = MutableStateFlow<Feedback?>(null)
    val feedback: StateFlow<Feedback?> = _feedback.asStateFlow()
    private var seq = 0L

    /** One-shot eyedropper: the next pen touch picks a color. */
    private val _eyedropper = MutableStateFlow(false)
    val eyedropper: StateFlow<Boolean> = _eyedropper.asStateFlow()
    private val _loupe = MutableStateFlow<Loupe?>(null)
    val loupe: StateFlow<Loupe?> = _loupe.asStateFlow()

    /** Brush size preview while dragging the size slider. */
    private val _sizePreview = MutableStateFlow(false)
    val sizePreview: StateFlow<Boolean> = _sizePreview.asStateFlow()

    /** Current zoom (screen px per document px), for the size preview. */
    private val _viewScale = MutableStateFlow(1f)
    val viewScale: StateFlow<Float> = _viewScale.asStateFlow()
    fun setViewScale(s: Float) { _viewScale.value = s }

    /** Paper of the current canvas. */
    private val _paper = MutableStateFlow(PaperType.DEFAULT)
    val paper: StateFlow<PaperType> = _paper.asStateFlow()
    fun setPaper(p: PaperType) {
        _paper.value = p
        // also the paper of new drawings
        prefs.edit().putString("paper", p.name).apply()
        session.onChanged(force = true)
    }

    /** Paper of a drawing that was opened. */
    fun loadPaper(p: PaperType) { _paper.value = p }

    /** Paper for a new drawing: the one chosen last. */
    val defaultPaper: PaperType get() = PaperType.of(prefs.getString("paper", null))

    val currentBrush: Brush get() = brushFor(_tool.value)

    init {
        restoreState()
        // Follow edits in the brush library (editor, reset, delete).
        scope.launch {
            library.brushes.collect {
                _brush.value = library.byId(_brush.value.id)
                    ?: library.byId(BuiltinBrushes.DEFAULT_BRUSH) ?: BuiltinBrushes.ink
                _eraserBrush.value = library.byId(_eraserBrush.value.id)
                    ?: library.byId(BuiltinBrushes.DEFAULT_ERASER) ?: BuiltinBrushes.hardEraser
                _smudgeBrush.value = library.byId(_smudgeBrush.value.id)
                    ?: library.byId(BuiltinBrushes.DEFAULT_SMUDGE) ?: BuiltinBrushes.blender
                loadSliders()
            }
        }
    }

    private fun key(tool: Tool, b: Brush) = "${tool.name}:${b.id}"

    /** Size the given tool would draw with right now (also for the hold-to-erase shortcut). */
    fun sizeFor(tool: Tool): Float {
        val b = brushFor(tool)
        return (sizes[key(tool, b)] ?: b.defaultSize).coerceIn(b.minSize, b.maxSize)
    }

    fun opacityFor(tool: Tool): Float {
        val b = brushFor(tool)
        return opacities[key(tool, b)] ?: b.defaultOpacity
    }

    private fun loadSliders() {
        _size.value = sizeFor(_tool.value)
        _opacity.value = opacityFor(_tool.value)
    }

    fun setTool(t: Tool, checkLock: Boolean = true) {
        val cur = _tool.value
        if (checkLock && t == Tool.TRANSFORM && cur != Tool.TRANSFORM && blockIfLocked()) return
        if (cur == Tool.TRANSFORM && t != Tool.TRANSFORM) {
            bridge?.commitTransform()
            if (lockAfterTransform) {
                // a picture imported as a layer is placed: lock it and paint on the layer below
                lockAfterTransform = false
                bridge?.layers { lockCurrentLayer() }
                show(R.string.feedback_ref_layer_locked)
            }
        }
        _tool.value = t
        loadSliders()
        scheduleSave()
        if (t == Tool.TRANSFORM && cur != Tool.TRANSFORM) {
            refs.setAdjusting(false)
            toolBeforeTransform = cur
            bridge?.beginTransform()
        }
    }

    // ------------------------------------------------------------ transform


    fun onTransformActive(on: Boolean) { _transformActive.value = on }

    fun onTransformFailed() {
        lockAfterTransform = false
        _tool.value = toolBeforeTransform
        loadSliders()
        show(R.string.feedback_nothing_to_transform)
    }

    fun setTransformMode(m: TransformMode) {
        _transformMode.value = m
        scheduleSave()
        bridge?.refreshTransformOverlay()
    }

    fun setTransformUniform(on: Boolean) { _transformUniform.value = on; scheduleSave() }

    fun setTransformOverlay(o: TransformOverlay?) { _transformOverlay.value = o }

    fun transformAction(a: TransformAction) = bridge?.transformAction(a)

    /** Applies the transform and goes back to the previous tool. */
    fun doneTransform() = setTool(toolBeforeTransform)

    fun cancelTransform() {
        bridge?.cancelTransform()
        setTool(toolBeforeTransform)
    }

    fun selectBrush(b: Brush) {
        when (_tool.value) {
            Tool.BRUSH, Tool.FILL -> _brush.value = b
            Tool.SELECT, Tool.TRANSFORM -> return
            Tool.ERASER -> _eraserBrush.value = b
            Tool.SMUDGE -> _smudgeBrush.value = b
        }
        _smoothingOverride.value = null
        loadSliders()
        scheduleSave()
    }

    fun setSize(px: Float) {
        val b = currentBrush
        val v = px.coerceIn(b.minSize, b.maxSize)
        _size.value = v
        sizes[key(_tool.value, b)] = v
        scheduleSave()
    }

    /** Slider position 0..1 <-> size with a quadratic response for fine control of small sizes. */
    fun sizeFraction(): Float {
        val b = currentBrush
        return sqrt(((_size.value - b.minSize) / (b.maxSize - b.minSize)).coerceIn(0f, 1f))
    }

    fun setSizeFraction(f: Float) {
        val b = currentBrush
        setSize(b.minSize + (b.maxSize - b.minSize) * f * f)
    }

    fun setOpacity(v: Float) {
        _opacity.value = v.coerceIn(0.01f, 1f)
        opacities[key(_tool.value, currentBrush)] = _opacity.value
        scheduleSave()
    }

    fun setSmoothing(v: Float) { _smoothingOverride.value = v }

    fun setSizePreview(on: Boolean) { _sizePreview.value = on }

    fun setColor(c: Int, remember: Boolean = true) {
        val opaque = c or 0xFF000000.toInt()
        if (opaque != _color.value) previousColor = _color.value
        _color.value = opaque
        if (remember) rememberColor(opaque)
        scheduleSave()
    }

    fun addCustomColor(c: Int) {
        if (c in _customColors.value) return
        _customColors.value = (_customColors.value + c).takeLast(60)
        scheduleSave()
    }

    fun removeCustomColor(c: Int) {
        _customColors.value = _customColors.value - c
        scheduleSave()
    }

    private fun rememberColor(c: Int) {
        _recentColors.value = (listOf(c) + _recentColors.value.filter { it != c }).take(12)
        scheduleSave()
    }

    // ------------------------------------------------------- persistence

    private fun scheduleSave() {
        main.removeCallbacks(saveRunnable)
        main.postDelayed(saveRunnable, 600)
    }

    private fun encodeMap(m: Map<String, Float>) = m.entries.joinToString(";") { "${it.key}=${it.value}" }

    private fun decodeMap(s: String?, into: HashMap<String, Float>) {
        s?.split(';')?.forEach { e ->
            val i = e.lastIndexOf('=')
            if (i > 0) e.substring(i + 1).toFloatOrNull()?.let { into[e.substring(0, i)] = it }
        }
    }

    private fun saveState() {
        prefs.edit()
            .putString("tool", _tool.value.name)
            .putString("brush", _brush.value.id)
            .putString("eraser", _eraserBrush.value.id)
            .putString("smudge", _smudgeBrush.value.id)
            .putString("sizes", encodeMap(sizes))
            .putString("opacities", encodeMap(opacities))
            .putInt("color", _color.value)
            .putInt("previous_color", previousColor)
            .putString("recent", _recentColors.value.joinToString(","))
            .putString("custom_colors", _customColors.value.joinToString(","))
            .putInt("color_tab", colorTab)
            .putFloat("fill_tolerance", fillTolerance)
            .putInt("fill_expand", fillExpand)
            .putInt("fill_gap", fillGap)
            .putBoolean("fill_all_layers", fillAllLayers)
            .putString("select_shape", _selectShape.value.name)
            .putString("select_op", _selectOp.value.name)
            .putInt("feather_radius", featherRadius)
            .putString("transform_mode", _transformMode.value.name)
            .putBoolean("transform_uniform", _transformUniform.value)
            .apply()
    }

    private fun restoreState() {
        library.byId(prefs.getString("brush", null))?.let { _brush.value = it }
        library.byId(prefs.getString("eraser", null))?.let { _eraserBrush.value = it }
        library.byId(prefs.getString("smudge", null))?.let { _smudgeBrush.value = it }
        _paper.value = PaperType.of(prefs.getString("paper", null))
        _tool.value = runCatching { Tool.valueOf(prefs.getString("tool", "BRUSH")!!) }.getOrDefault(Tool.BRUSH)
        if (_tool.value == Tool.TRANSFORM) _tool.value = Tool.BRUSH
        _transformMode.value = runCatching { TransformMode.valueOf(prefs.getString("transform_mode", "FREE")!!) }
            .getOrDefault(TransformMode.FREE)
        _transformUniform.value = prefs.getBoolean("transform_uniform", true)
        decodeMap(prefs.getString("sizes", null), sizes)
        decodeMap(prefs.getString("opacities", null), opacities)
        if (prefs.contains("color")) _color.value = prefs.getInt("color", _color.value)
        previousColor = prefs.getInt("previous_color", previousColor)
        _recentColors.value = prefs.getString("recent", "")!!.split(',').mapNotNull { it.toIntOrNull() }
        _customColors.value = prefs.getString("custom_colors", "")!!.split(',').mapNotNull { it.toIntOrNull() }
        colorTab = prefs.getInt("color_tab", 0)
        fillTolerance = prefs.getFloat("fill_tolerance", 0.2f)
        fillExpand = prefs.getInt("fill_expand", 2)
        fillGap = prefs.getInt("fill_gap", 4)
        fillAllLayers = prefs.getBoolean("fill_all_layers", true)
        _selectShape.value = runCatching { SelectShape.valueOf(prefs.getString("select_shape", "LASSO")!!) }
            .getOrDefault(SelectShape.LASSO)
        _selectOp.value = runCatching { SelectOp.valueOf(prefs.getString("select_op", "NEW")!!) }.getOrDefault(SelectOp.NEW)
        featherRadius = prefs.getInt("feather_radius", 20)
        loadSliders()
    }

    // ------------------------------------------------------- library actions

    fun duplicateBrush(b: Brush, newName: String): Brush {
        val copy = library.duplicate(b, newName)
        show(R.string.feedback_brush_duplicated, arg = newName)
        return copy
    }

    fun deleteBrush(id: String) {
        library.delete(id)
        show(R.string.feedback_brush_deleted)
    }

    fun resetBrush(id: String) {
        library.reset(id)
        // Forget the remembered slider values so the defaults apply again.
        sizes.keys.removeAll { it.endsWith(":$id") }
        opacities.keys.removeAll { it.endsWith(":$id") }
        loadSliders()
        scheduleSave()
        show(R.string.feedback_brush_reset)
    }

    // ------------------------------------------------------------ layers

    private val _layers = MutableStateFlow<LayersState?>(null)
    val layers: StateFlow<LayersState?> = _layers.asStateFlow()
    private val _thumbnails = MutableStateFlow<Map<Long, ImageBitmap>>(emptyMap())
    val thumbnails: StateFlow<Map<Long, ImageBitmap>> = _thumbnails.asStateFlow()

    fun onLayersChanged(s: LayersState) {
        _layers.value = s
        refs.onCanvasChanged()
        session.onChanged()
        timelapse.onCanvasChanged()
        val ids = s.layers.map { it.id }.toSet()
        if (_thumbnails.value.keys.any { it !in ids }) _thumbnails.value = _thumbnails.value.filterKeys { it in ids }
    }

    fun onLayerThumbnail(id: Long, bmp: Bitmap) {
        _thumbnails.value = _thumbnails.value + (id to bmp.asImageBitmap())
    }

    fun setLayersPanelOpen(open: Boolean) {
        if (open && _tool.value == Tool.TRANSFORM) doneTransform()
        bridge?.layers { setThumbnailsWanted(open) }
    }

    fun addLayer() {
        val s = _layers.value ?: return
        if (s.layers.size >= s.maxLayers) {
            showImportant(R.string.error_max_layers, s.maxLayers)
            return
        }
        bridge?.layers { addLayer() }
    }

    fun selectLayer(id: Long) = bridge?.layers { selectLayer(id) }
    fun duplicateLayer(id: Long) {
        val s = _layers.value ?: return
        if (s.layers.size >= s.maxLayers) {
            showImportant(R.string.error_max_layers, s.maxLayers)
            return
        }
        bridge?.layers { duplicateLayer(id) }
    }
    fun deleteLayer(id: Long) = bridge?.layers { deleteLayer(id) }
    fun mergeDown(id: Long) {
        val s = _layers.value ?: return
        val i = s.layers.indexOfFirst { it.id == id }
        if (i > 0 && (s.layers[i].props.locked || s.layers[i - 1].props.locked)) {
            showImportant(R.string.feedback_layer_locked)
            return
        }
        bridge?.layers { mergeDown(id) }
    }

    fun toggleLayerLock(id: Long) {
        val l = _layers.value?.layers?.firstOrNull { it.id == id } ?: return
        setLayerProps(id, l.props.copy(locked = !l.props.locked))
    }

    /** The layer being painted on is locked. */
    fun currentLayerLocked(): Boolean {
        val s = _layers.value ?: return false
        return s.layers.firstOrNull { it.id == s.currentId }?.props?.locked == true
    }

    /** Says so and returns true when the current layer is locked. */
    fun blockIfLocked(): Boolean {
        if (!currentLayerLocked()) return false
        showImportant(R.string.feedback_layer_locked)
        return true
    }

    /** Set by "import as layer": lock the new layer once it has been placed. */
    var lockAfterTransform = false

    /** Clears the current layer (or the selected part of it). */
    fun clearCurrentLayer() {
        if (blockIfLocked()) return
        bridge?.clearLayer()
        show(R.string.feedback_layer_cleared)
    }
    fun moveLayer(id: Long, to: Int) = bridge?.layers { moveLayer(id, to) }
    fun setLayerProps(id: Long, p: LayerProps, commit: Boolean = true) = bridge?.layers { setLayerProps(id, p, commit) }
    fun setBackground(visible: Boolean, color: Int) = bridge?.layers { setBackground(visible, color) }

    fun clearLayer(id: Long) {
        if (_layers.value?.layers?.firstOrNull { it.id == id }?.props?.locked == true) {
            showImportant(R.string.feedback_layer_locked)
            return
        }
        bridge?.layers {
            selectLayer(id)
            clearCurrentLayer()
        }
        show(R.string.feedback_layer_cleared)
    }

    /** S Pen action: the next layer up (wraps around to the bottom). */
    private fun nextLayer() {
        val s = _layers.value ?: return
        if (s.layers.size < 2) {
            show(R.string.feedback_layer, arg = s.layers.firstOrNull()?.props?.name ?: "1")
            return
        }
        val i = s.layers.indexOfFirst { it.id == s.currentId }
        val next = s.layers[(i + 1) % s.layers.size]
        selectLayer(next.id)
        show(R.string.feedback_layer_selected, arg = next.props.name)
    }

    fun onHistoryChanged(u: Boolean, r: Boolean) {
        _canUndo.value = u
        _canRedo.value = r
        refs.onCanvasChanged()
        session.onChanged()
        timelapse.onCanvasChanged()
    }

    fun show(@StringRes res: Int, @StringRes argRes: Int? = null, arg: String? = null) {
        if (!settings.current.showFeedback) return
        _feedback.value = Feedback(res, argRes, arg, ++seq)
    }

    /** Messages about imports and errors are always shown, a little longer. */
    fun showImportant(@StringRes res: Int, vararg args: Any) {
        _feedback.value = Feedback(res, seq = ++seq, args = args.toList(), durationMs = 2800)
    }

    // ------------------------------------------------------- brush import

    /** Brush set the library opens with (null = the set of the current brush). */
    private val _librarySet = MutableStateFlow<String?>(null)
    val librarySet: StateFlow<String?> = _librarySet.asStateFlow()
    fun setLibrarySet(id: String?) { _librarySet.value = id }

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    /** Imports a Procreate .brushset / .brush file. */
    fun importBrushes(context: Context, uri: Uri) {
        if (_importing.value) return
        _importing.value = true
        showImportant(R.string.feedback_importing)
        val app = context.applicationContext
        scope.launch {
            val name = displayName(app, uri)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val input = app.contentResolver.openInputStream(uri) ?: error("cannot open")
                    input.use { ProcreateImporter(AndroidPngDecoder).read(it, name ?: "Procreate") }
                }
            }
            _importing.value = false
            result.onSuccess { r ->
                val setId = library.importSet(r.setName, r.brushes)
                _librarySet.value = setId
                showImportant(R.string.feedback_brushes_imported, r.brushes.size, r.setName)
            }.onFailure { e ->
                val res = when ((e as? ImportException)?.reason) {
                    ImportException.Reason.TOO_LARGE -> R.string.error_import_too_large
                    ImportException.Reason.NO_BRUSHES -> R.string.error_import_no_brushes
                    else -> R.string.error_import_not_brushes
                }
                showImportant(res)
            }
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    fun deleteBrushSet(id: String) {
        library.deleteSet(id)
        if (_librarySet.value == id) _librarySet.value = null
        show(R.string.feedback_set_deleted)
    }

    // ------------------------------------------------------------ actions

    fun undo() {
        if (_tool.value == Tool.TRANSFORM && _transformActive.value) {
            cancelTransform()
            show(R.string.feedback_transform_canceled)
            return
        }
        if (_canUndo.value) {
            bridge?.undo(); show(R.string.feedback_undo)
        } else show(R.string.feedback_nothing_to_undo)
    }

    fun redo() {
        if (_canRedo.value) {
            bridge?.redo(); show(R.string.feedback_redo)
        } else show(R.string.feedback_nothing_to_redo)
    }

    fun nextFavoriteBrush() {
        val favs = library.favorites.value.mapNotNull { library.byId(it) }
        if (favs.isEmpty()) {
            show(R.string.error_no_favorites)
            return
        }
        if (_tool.value != Tool.BRUSH) setTool(Tool.BRUSH)
        val i = favs.indexOfFirst { it.id == _brush.value.id }
        selectBrush(favs[(i + 1) % favs.size])
        showBrush(_brush.value)
    }

    private fun showBrush(b: Brush) {
        val res = b.nameRes
        if (b.name.isEmpty() && res != null) show(R.string.feedback_brush, argRes = res)
        else show(R.string.feedback_brush, arg = b.name.ifEmpty { b.id })
    }

    fun swapColor() {
        val p = previousColor
        previousColor = _color.value
        _color.value = p
        rememberColor(p)
        show(R.string.feedback_color_swapped)
    }

    fun startEyedropper() {
        _eyedropper.value = true
        show(R.string.feedback_eyedropper)
    }

    fun cancelEyedropper() { _eyedropper.value = false }

    fun updateLoupe(l: Loupe?) { _loupe.value = l }

    fun finishPick(color: Int?) {
        _eyedropper.value = false
        _loupe.value = null
        if (color != null) setColor(color)
    }

    fun toggleEraser() {
        setTool(if (_tool.value == Tool.ERASER) Tool.BRUSH else Tool.ERASER)
    }

    /** Executes an action bound to a click gesture. HOLD gestures are handled by the canvas. */
    fun perform(action: PenAction) {
        when (action) {
            PenAction.ERASER -> {
                toggleEraser()
                show(if (_tool.value == Tool.ERASER) R.string.feedback_eraser else R.string.feedback_brush_tool)
            }
            PenAction.NEXT_BRUSH -> nextFavoriteBrush()
            PenAction.UNDO -> undo()
            PenAction.REDO -> redo()
            PenAction.EYEDROPPER -> startEyedropper()
            PenAction.SWAP_COLOR -> swapColor()
            PenAction.NEXT_LAYER -> nextLayer()
            PenAction.NONE -> Unit
        }
    }

    /** Reference pictures (floating window and template on the canvas). */
    val refs = ReferenceController(context, this)

    /** The drawings on disk and the one that is open. */
    val drawings = DrawingStore(context)
    val session = DrawingSession(this, drawings)

    /** Timelapse recording and playback of the open drawing. */
    val timelapse = TimelapseController(context, this)
}
