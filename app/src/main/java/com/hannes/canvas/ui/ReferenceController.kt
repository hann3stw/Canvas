package com.hannes.canvas.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.hannes.canvas.R
import com.hannes.canvas.reference.RefGeometry
import com.hannes.canvas.reference.RefItem
import com.hannes.canvas.reference.RefOverlay
import com.hannes.canvas.reference.RefState
import com.hannes.canvas.reference.RefWindow
import com.hannes.canvas.reference.ReferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Reference pictures: the floating window (several pictures as tabs, or a live view of the
 * drawing) and one picture placed on the canvas as a template.
 */
class ReferenceController(private val context: Context, private val host: CanvasController) {
    /** Pictures of the open drawing (null while the gallery is shown). */
    private var store: ReferenceStore? = null
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(RefState())
    val state: StateFlow<RefState> = _state.asStateFlow()

    /** Decoded pictures for display, by id (loaded on demand). */
    private val _images = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val images: StateFlow<Map<String, Bitmap>> = _images.asStateFlow()
    private val _thumbs = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())
    val thumbs: StateFlow<Map<String, ImageBitmap>> = _thumbs.asStateFlow()

    /** Latest picture of the drawing for the canvas reference. */
    private val _canvasImage = MutableStateFlow<Bitmap?>(null)
    val canvasImage: StateFlow<Bitmap?> = _canvasImage.asStateFlow()

    /** Pen and fingers move the template on the canvas instead of drawing. */
    private val _adjusting = MutableStateFlow(false)
    val adjusting: StateFlow<Boolean> = _adjusting.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val loading = HashSet<String>()
    private var uploadedId: String? = null

    /** Switches to the references of a drawing (null: none open). */
    fun openStore(dir: File?) {
        store?.let { st ->
            main.removeCallbacks(saveRunnable)
            st.save(_state.value)
        }
        main.removeCallbacks(snapRunnable)
        store = dir?.let { ReferenceStore(it) }
        loading.clear()
        _images.value = emptyMap()
        _thumbs.value = emptyMap()
        _canvasImage.value = null
        _adjusting.value = false
        uploadedId = null
        _state.value = store?.load() ?: RefState()
        _state.value.items.filter { !it.canvas }.forEach { ensureThumb(it.id) }
    }

    private fun update(save: Boolean = true, f: (RefState) -> RefState) {
        _state.value = f(_state.value)
        if (save) scheduleSave()
    }

    private val saveRunnable = Runnable { store?.save(_state.value) }
    private fun scheduleSave() {
        main.removeCallbacks(saveRunnable)
        main.postDelayed(saveRunnable, 300)
    }

    // ------------------------------------------------------------ pictures

    /** Loads the display picture of [id] in the background (once). */
    fun ensureImage(id: String) {
        val st = store ?: return
        if (_images.value.containsKey(id) || !loading.add(id)) return
        scope.launch {
            val b = withContext(Dispatchers.IO) { st.bitmap(id) }
            if (st !== store) return@launch
            loading.remove(id)
            if (b != null) {
                // keep only what is shown: the active picture and the template
                val keep = setOfNotNull(_state.value.activeItem?.id, _state.value.overlay?.id, id)
                _images.value = _images.value.filterKeys { it in keep } + (id to b)
                if (_thumbs.value[id] == null) _thumbs.value = _thumbs.value + (id to thumbOf(b))
                if (_state.value.overlay?.id == id) syncOverlay()
            }
        }
    }

    private fun ensureThumb(id: String) {
        val st = store ?: return
        if (_thumbs.value.containsKey(id)) return
        scope.launch {
            val t = withContext(Dispatchers.IO) { st.decode(id, THUMB)?.asImageBitmap() }
            if (st !== store) return@launch
            if (t != null) _thumbs.value = _thumbs.value + (id to t)
        }
    }

    private fun thumbOf(b: Bitmap): ImageBitmap {
        val s = THUMB.toFloat() / max(b.width, b.height)
        if (s >= 1f) return b.asImageBitmap()
        return Bitmap.createScaledBitmap(b, max(1, (b.width * s).toInt()), max(1, (b.height * s).toInt()), true).asImageBitmap()
    }

    fun importPicture(uri: Uri) {
        val st = store ?: return
        _busy.value = true
        scope.launch {
            val id = withContext(Dispatchers.IO) { st.import(context, uri) }
            if (st !== store) { _busy.value = false; return@launch }
            _busy.value = false
            if (id == null) {
                host.showImportant(R.string.ref_import_failed)
                return@launch
            }
            update { it.copy(items = it.items + RefItem(id), active = id, open = true) }
            ensureImage(id)
        }
    }

    /** A file for the camera app to write the photo into. */
    fun cameraUri(): Uri {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val f = File(dir, "photo.jpg")
        f.delete()
        return androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", f)
    }

    fun addCanvas() {
        val existing = _state.value.items.firstOrNull { it.canvas }
        if (existing != null) {
            select(existing.id)
            return
        }
        val item = RefItem("canvas", canvas = true)
        update { it.copy(items = it.items + item, active = item.id, open = true) }
        requestSnapshot(0)
    }

    fun select(id: String) {
        update { it.copy(active = id) }
        val item = _state.value.activeItem ?: return
        if (item.canvas) requestSnapshot(0) else ensureImage(item.id)
    }

    fun remove(id: String) {
        val s = _state.value
        val item = s.items.firstOrNull { it.id == id } ?: return
        val items = s.items - item
        val overlay = s.overlay?.takeIf { it.id != id }
        update { it.copy(items = items, active = if (s.active == id) items.lastOrNull()?.id else s.active, overlay = overlay) }
        if (s.overlay?.id == id) {
            _adjusting.value = false
            syncOverlay()
        }
        if (!item.canvas) {
            _images.value = _images.value - id
            _thumbs.value = _thumbs.value - id
            val st = store
            scope.launch(Dispatchers.IO) { st?.delete(id) }
        }
        _state.value.activeItem?.let { if (!it.canvas) ensureImage(it.id) }
    }

    fun setOpen(open: Boolean) {
        update { it.copy(open = open) }
        if (open) _state.value.activeItem?.let { if (it.canvas) requestSnapshot(0) else ensureImage(it.id) }
    }

    fun toggleOpen() = setOpen(!_state.value.open)

    fun setWindow(w: RefWindow) = update { it.copy(window = w) }
    fun toggleGray() = update { it.copy(gray = !it.gray) }
    fun toggleFlip() = update { it.copy(flip = !it.flip) }

    /** Color picked with the pen in the window (a tap or the end of a drag). */
    fun pickColor(color: Int) {
        host.setColor(color)
        host.updateLoupe(null)
    }

    // ------------------------------------------------------------ canvas reference

    private val snapRunnable = Runnable {
        host.bridge?.snapshotCanvas(SNAPSHOT_SIDE) { _canvasImage.value = it }
    }

    private fun requestSnapshot(delayMs: Long) {
        main.removeCallbacks(snapRunnable)
        main.postDelayed(snapRunnable, delayMs)
    }

    /** The drawing changed: refresh the canvas reference if it is on screen. */
    fun onCanvasChanged() {
        val s = _state.value
        if (s.open && s.activeItem?.canvas == true) requestSnapshot(SNAPSHOT_DELAY_MS)
    }

    // ------------------------------------------------------------ template on the canvas

    fun placeOnCanvas(id: String) {
        val bmp = _images.value[id]
        val b = host.bridge ?: return
        if (bmp == null) {
            ensureImage(id)
            return
        }
        val m = RefGeometry.fitOnCanvas(bmp.width, bmp.height, b.docWidth, b.docHeight)
        update { it.copy(overlay = RefOverlay(id, m.toList(), opacity = it.overlay?.opacity ?: 0.5f, gray = it.gray)) }
        syncOverlay()
        _adjusting.value = true
        host.show(R.string.feedback_ref_placed)
    }

    fun setOverlayOpacity(v: Float) {
        update { s -> s.copy(overlay = s.overlay?.copy(opacity = v.coerceIn(0.05f, 1f))) }
        syncPlacement()
    }

    fun toggleOverlayVisible() {
        update { s -> s.copy(overlay = s.overlay?.let { it.copy(visible = !it.visible) }) }
        if (_state.value.overlay?.visible == false) _adjusting.value = false
        syncPlacement()
    }

    fun toggleOverlayGray() {
        update { s -> s.copy(overlay = s.overlay?.let { it.copy(gray = !it.gray) }) }
        syncPlacement()
    }

    /** Mirrors the template left-right about its own middle. */
    fun flipOverlay() {
        val o = _state.value.overlay ?: return
        val bmp = _images.value[o.id] ?: return
        // mirrored in image space, so the template keeps its place on the canvas
        val mirror = floatArrayOf(-1f, 0f, bmp.width.toFloat(), 0f, 1f, 0f)
        val n = RefGeometry.then(mirror, o.m.toFloatArray())
        update { s -> s.copy(overlay = o.copy(m = n.toList())) }
        syncPlacement()
    }

    fun setAdjusting(on: Boolean) {
        if (on && _state.value.overlay?.visible != true) return
        if (on && host.tool.value == Tool.TRANSFORM) host.doneTransform()
        _adjusting.value = on
    }

    fun removeOverlay() {
        update { it.copy(overlay = null) }
        _adjusting.value = false
        syncOverlay()
    }

    /** Whether a document point lies on the template. */
    fun overlayContains(x: Float, y: Float): Boolean {
        val o = _state.value.overlay ?: return false
        val bmp = _images.value[o.id] ?: return false
        val p = RefGeometry.invertPoint(o.m.toFloatArray(), x, y) ?: return false
        return p[0] >= 0f && p[1] >= 0f && p[0] <= bmp.width && p[1] <= bmp.height
    }

    /** Applies a document -> document affine (a b c d e f) to the template while adjusting it. */
    fun moveOverlay(a: FloatArray) {
        val o = _state.value.overlay ?: return
        val n = RefGeometry.then(o.m.toFloatArray(), a)
        if (n.any { !it.isFinite() }) return
        // keep it at a usable size
        val scale = kotlin.math.sqrt(kotlin.math.abs(n[0] * n[4] - n[1] * n[3]))
        if (scale < 0.02f || scale > 50f) return
        _state.value = _state.value.copy(overlay = o.copy(m = n.toList()))
        scheduleSave()
        syncPlacement()
    }

    /** Puts the picture on a new layer (one undo step) and switches to Transform to place it. */
    fun importAsLayer(id: String) {
        val b = host.bridge ?: return
        val ls = host.layers.value
        if (ls != null && ls.layers.size >= ls.maxLayers) {
            host.showImportant(R.string.error_max_layers, ls.maxLayers)
            return
        }
        if (host.tool.value == Tool.TRANSFORM) host.doneTransform()
        val st = store ?: return
        _busy.value = true
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { st.decode(id, max(b.docWidth, b.docHeight)) }
            _busy.value = false
            if (bmp == null) {
                host.showImportant(R.string.ref_import_failed)
                return@launch
            }
            b.layers { importImageLayer(bmp) }
            host.show(R.string.feedback_ref_layer)
            // the new layer is not known to the UI yet: skip the lock check of the old one
            host.setTool(Tool.TRANSFORM, checkLock = false)
            host.lockAfterTransform = true
        }
    }

    /** A new canvas view (GL engine) is ready: give it the template again. */
    fun onCanvasReady() {
        uploadedId = null
        syncOverlay()
    }

    private fun syncOverlay() {
        val b = host.bridge ?: return
        val o = _state.value.overlay
        if (o == null) {
            if (uploadedId != null) b.setReferenceImage(null)
            uploadedId = null
            b.setReferencePlacement(null, 0f, false)
            return
        }
        if (uploadedId != o.id) {
            val bmp = _images.value[o.id]
            if (bmp == null) {
                ensureImage(o.id)
                return
            }
            b.setReferenceImage(bmp)
            uploadedId = o.id
        }
        syncPlacement()
    }

    private fun syncPlacement() {
        val b = host.bridge ?: return
        val o = _state.value.overlay
        if (o == null || uploadedId != o.id) {
            b.setReferencePlacement(null, 0f, false)
            return
        }
        b.setReferencePlacement(if (o.visible) o.m.toFloatArray() else null, o.opacity, o.gray)
    }

    companion object {
        private const val THUMB = 160
        private const val SNAPSHOT_SIDE = 1280
        private const val SNAPSHOT_DELAY_MS = 450L
    }
}
