package com.hannes.canvas.ui

import android.graphics.Color
import androidx.annotation.StringRes
import com.hannes.canvas.R
import com.hannes.canvas.brush.Brush
import com.hannes.canvas.brush.BrushPresets
import com.hannes.canvas.settings.PenAction
import com.hannes.canvas.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

enum class Tool { BRUSH, ERASER }

/** Short on-screen message describing the action that was triggered. */
data class Feedback(
    @StringRes val res: Int,
    @StringRes val argRes: Int? = null,
    val arg: String? = null,
    val seq: Long,
)

data class Loupe(val x: Float, val y: Float, val color: Int)

/** Operations the controller needs from the canvas view (GL side). */
interface CanvasBridge {
    fun undo()
    fun redo()
    fun clearLayer()
    fun fitToScreen()
}

/**
 * UI-thread state of the drawing screen: tools, brush, color, sliders and actions.
 */
class CanvasController(val settings: SettingsRepository) {
    var bridge: CanvasBridge? = null

    private val _tool = MutableStateFlow(Tool.BRUSH)
    val tool: StateFlow<Tool> = _tool.asStateFlow()

    private val _brush = MutableStateFlow(BrushPresets.pen)
    val brush: StateFlow<Brush> = _brush.asStateFlow()
    private val _eraserBrush = MutableStateFlow(BrushPresets.hardEraser)
    val eraserBrush: StateFlow<Brush> = _eraserBrush.asStateFlow()

    /** Size (px) and opacity per tool+brush, like Procreate remembers them. */
    private val sizes = HashMap<String, Float>()
    private val opacities = HashMap<String, Float>()

    private val _size = MutableStateFlow(BrushPresets.pen.defaultSize)
    val size: StateFlow<Float> = _size.asStateFlow()
    private val _opacity = MutableStateFlow(1f)
    val opacity: StateFlow<Float> = _opacity.asStateFlow()

    private val _smoothingOverride = MutableStateFlow<Float?>(null)
    val smoothingOverride: StateFlow<Float?> = _smoothingOverride.asStateFlow()

    private val _color = MutableStateFlow(Color.rgb(20, 20, 24))
    val color: StateFlow<Int> = _color.asStateFlow()
    private var previousColor = Color.rgb(230, 70, 60)
    private val _recentColors = MutableStateFlow<List<Int>>(emptyList())
    val recentColors: StateFlow<List<Int>> = _recentColors.asStateFlow()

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

    var favorites: List<String> = BrushPresets.paintBrushes.map { it.id }

    val currentBrush: Brush get() = if (_tool.value == Tool.ERASER) _eraserBrush.value else _brush.value

    private fun key(tool: Tool, b: Brush) = "${tool.name}:${b.id}"

    private fun loadSliders() {
        val b = currentBrush
        val k = key(_tool.value, b)
        _size.value = sizes[k] ?: b.defaultSize
        _opacity.value = opacities[k] ?: b.defaultOpacity
    }

    fun setTool(t: Tool) {
        _tool.value = t
        loadSliders()
    }

    fun selectBrush(b: Brush) {
        if (_tool.value == Tool.ERASER) _eraserBrush.value = b else _brush.value = b
        _smoothingOverride.value = null
        loadSliders()
    }

    fun setSize(px: Float) {
        val b = currentBrush
        val v = px.coerceIn(b.minSize, b.maxSize)
        _size.value = v
        sizes[key(_tool.value, b)] = v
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
    }

    fun setSmoothing(v: Float) { _smoothingOverride.value = v }

    fun setSizePreview(on: Boolean) { _sizePreview.value = on }

    fun setColor(c: Int, remember: Boolean = true) {
        val opaque = c or 0xFF000000.toInt()
        if (opaque != _color.value) previousColor = _color.value
        _color.value = opaque
        if (remember) rememberColor(opaque)
    }

    private fun rememberColor(c: Int) {
        _recentColors.value = (listOf(c) + _recentColors.value.filter { it != c }).take(12)
    }

    fun onHistoryChanged(u: Boolean, r: Boolean) {
        _canUndo.value = u
        _canRedo.value = r
    }

    fun show(@StringRes res: Int, @StringRes argRes: Int? = null, arg: String? = null) {
        if (!settings.current.showFeedback) return
        _feedback.value = Feedback(res, argRes, arg, ++seq)
    }

    // ------------------------------------------------------------ actions

    fun undo() {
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
        val favs = favorites.mapNotNull { BrushPresets.byId(it) }
        if (favs.isEmpty()) return
        if (_tool.value == Tool.ERASER) {
            setTool(Tool.BRUSH)
        } else {
            val i = favs.indexOfFirst { it.id == _brush.value.id }
            selectBrush(favs[(i + 1) % favs.size])
        }
        val b = _brush.value
        b.nameRes?.let { show(R.string.feedback_brush, argRes = it) }
            ?: show(R.string.feedback_brush, arg = b.name)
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
            PenAction.NEXT_LAYER -> show(R.string.feedback_layer, arg = "1")
            PenAction.NONE -> Unit
        }
    }
}
