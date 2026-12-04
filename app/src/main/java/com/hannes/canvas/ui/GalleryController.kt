package com.hannes.canvas.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.hannes.canvas.R
import com.hannes.canvas.storage.CanvasLimits
import com.hannes.canvas.storage.DrawingMeta
import com.hannes.canvas.storage.DrawingStore
import com.hannes.canvas.storage.ExportFormat
import com.hannes.canvas.storage.Exporter
import com.hannes.canvas.storage.GalleryFolder
import com.hannes.canvas.storage.GalleryIndex
import com.hannes.canvas.storage.GallerySort
import com.hannes.canvas.storage.LayerMeta
import com.hannes.canvas.storage.LayerPixels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/** Settings of a new canvas. [bgColor] null = transparent; [bgImage] is put on a locked bottom layer. */
data class NewCanvasSpec(
    val name: String,
    val width: Int,
    val height: Int,
    val bgColor: Int?,
    val bgImage: Uri? = null,
)

/** How an export ends: saved on the device or handed to another app. */
enum class ExportTarget { DEVICE, SHARE }

/** The gallery: drawings, folders (stacks), sorting, selection and export. */
class GalleryController(private val context: Context, private val host: CanvasController) {
    private val store: DrawingStore get() = host.drawings
    private val exporter by lazy { Exporter(context, store, context.getString(R.string.layer_background)) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _drawings = MutableStateFlow<List<DrawingMeta>>(emptyList())
    val drawings: StateFlow<List<DrawingMeta>> = _drawings.asStateFlow()
    private val _index = MutableStateFlow(GalleryIndex())
    val index: StateFlow<GalleryIndex> = _index.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    /** Folder that is open (null: top level). */
    private val _folder = MutableStateFlow<String?>(null)
    val folder: StateFlow<String?> = _folder.asStateFlow()

    /** Selected drawings while selecting (null: not selecting). */
    private val _selection = MutableStateFlow<Set<String>?>(null)
    val selection: StateFlow<Set<String>?> = _selection.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** Thumbnails by drawing id (key includes the modification time). */
    private val _thumbs = MutableStateFlow<Map<String, Pair<Long, ImageBitmap>>>(emptyMap())
    val thumbs: StateFlow<Map<String, Pair<Long, ImageBitmap>>> = _thumbs.asStateFlow()

    fun refresh() {
        scope.launch {
            val (list, idx) = withContext(Dispatchers.IO) { store.onWriter { store.list() to store.index() } }
            // empty folders (stacks) dissolve
            val used = list.mapNotNull { it.folder }.toSet()
            val cleaned = idx.copy(folders = idx.folders.filter { it.id in used })
            if (cleaned != idx) withContext(Dispatchers.IO) { store.saveIndex(cleaned) }
            _drawings.value = list
            _index.value = cleaned
            if (_folder.value != null && cleaned.folders.none { it.id == _folder.value }) _folder.value = null
            _loaded.value = true
            loadThumbs(list)
        }
    }

    private fun loadThumbs(list: List<DrawingMeta>) {
        scope.launch {
            for (m in list) {
                if (_thumbs.value[m.id]?.first == m.modified) continue
                val t = withContext(Dispatchers.IO) {
                    val f = store.thumbFile(m.id)
                    if (f.exists()) runCatching { android.graphics.BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull() else null
                } ?: continue
                _thumbs.value = _thumbs.value + (m.id to (m.modified to t))
            }
        }
    }

    fun setSort(s: GallerySort) = updateIndex { it.copy(sort = s) }

    private fun updateIndex(f: (GalleryIndex) -> GalleryIndex) {
        val n = f(_index.value)
        _index.value = n
        scope.launch(Dispatchers.IO) { store.saveIndex(n) }
    }

    fun openFolder(id: String?) {
        _folder.value = id
        _selection.value = null
    }

    // ------------------------------------------------------------ selection

    fun startSelecting() { _selection.value = emptySet() }
    fun stopSelecting() { _selection.value = null }
    fun toggleSelected(id: String) {
        val s = _selection.value ?: return
        _selection.value = if (id in s) s - id else s + id
    }

    // ------------------------------------------------------------ create

    /** Creates the drawing and opens it via [onCreated]. */
    fun create(spec: NewCanvasSpec, onCreated: (String) -> Unit) {
        if (!CanvasLimits.valid(spec.width, spec.height)) return
        _busy.value = true
        scope.launch {
            val id = withContext(Dispatchers.IO) {
                val id = store.newId()
                val now = System.currentTimeMillis()
                val layers = ArrayList<LayerMeta>()
                val pixels = HashMap<Long, LayerPixels>()
                var nextId = 1L
                spec.bgImage?.let { uri ->
                    val px = coverImage(uri, spec.width, spec.height)
                    if (px != null) {
                        val lid = nextId++
                        layers.add(LayerMeta(lid, context.getString(R.string.layer_background_image), locked = true))
                        pixels[lid] = px
                    }
                }
                layers.add(LayerMeta(nextId, context.getString(R.string.layer_name_prefix) + " 1"))
                val meta = DrawingMeta(
                    id = id, name = spec.name, width = spec.width, height = spec.height,
                    created = now, modified = now, folder = _folder.value,
                    backgroundColor = spec.bgColor ?: -1, backgroundVisible = spec.bgColor != null,
                    paper = host.defaultPaper.name, currentIndex = layers.size - 1, layers = layers,
                )
                store.onWriter { store.create(meta, pixels) }
                id
            }
            _busy.value = false
            refresh()
            onCreated(id)
        }
    }

    /** The picture scaled to cover the canvas (cut off at the sides), premultiplied RGBA. */
    private fun coverImage(uri: Uri, w: Int, h: Int): LayerPixels? = try {
        val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val s = max(w.toFloat() / info.size.width, h.toFloat() / info.size.height)
            if (s < 1f) d.setTargetSize(max(1, (info.size.width * s).roundToInt()), max(1, (info.size.height * s).roundToInt()))
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val s = max(w.toFloat() / src.width, h.toFloat() / src.height)
        val dw = src.width * s
        val dh = src.height * s
        android.graphics.Canvas(out).drawBitmap(
            src, null,
            android.graphics.RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG),
        )
        src.recycle()
        val data = ByteArray(w * h * 4)
        out.copyPixelsToBuffer(ByteBuffer.wrap(data))
        out.recycle()
        LayerPixels(0, 0, w, h, data)
    } catch (e: Exception) {
        android.util.Log.w("Gallery", "background picture unreadable", e)
        null
    }

    // ------------------------------------------------------------ edit

    fun rename(id: String, name: String) = io { store.onWriter { store.update(id) { it.copy(name = name) } } }

    fun duplicate(id: String) {
        val m = _drawings.value.firstOrNull { it.id == id } ?: return
        io { store.onWriter { store.duplicate(id, context.getString(R.string.gallery_copy_name, m.name)) } }
    }

    fun delete(ids: Collection<String>) {
        _selection.value = null
        io { store.onWriter { ids.forEach { store.dir(it).deleteRecursively() } } }
    }

    fun moveTo(ids: Collection<String>, folder: String?) {
        _selection.value = null
        io { store.onWriter { ids.forEach { id -> store.update(id) { it.copy(folder = folder) } } } }
    }

    /** New folder with the given drawings. */
    fun newFolder(name: String, ids: Collection<String>) {
        val f = GalleryFolder(store.newId(), name, System.currentTimeMillis())
        _index.value = _index.value.copy(folders = _index.value.folders + f)
        _selection.value = null
        io {
            store.saveIndex(_index.value)
            store.onWriter { ids.forEach { id -> store.update(id) { it.copy(folder = f.id) } } }
        }
    }

    fun renameFolder(id: String, name: String) = updateIndex { i -> i.copy(folders = i.folders.map { if (it.id == id) it.copy(name = name) else it }) }

    /** Takes all drawings out of a folder; the folder goes away. */
    fun dissolveFolder(id: String) {
        if (_folder.value == id) _folder.value = null
        moveTo(_drawings.value.filter { it.folder == id }.map { it.id }, null)
    }

    /** Drag and drop: a drawing dropped on a drawing makes a stack, dropped on a folder goes into it. */
    fun dropOnDrawing(dragged: String, target: String) {
        if (dragged == target) return
        newFolder(context.getString(R.string.gallery_stack_name), listOf(target, dragged))
    }

    fun dropOnFolder(dragged: String, folder: String) = moveTo(listOf(dragged), folder)

    // ------------------------------------------------------------ import / export

    fun importArchive(uri: Uri) {
        _busy.value = true
        scope.launch {
            val m = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { input -> store.onWriter { store.importArchive(input, _folder.value) } }
            }
            _busy.value = false
            if (m == null) host.showImportant(R.string.gallery_import_failed) else host.show(R.string.gallery_imported)
            refresh()
        }
    }

    /** Exports drawings; the open one is saved first. */
    fun export(ids: List<String>, format: ExportFormat, target: ExportTarget) {
        if (ids.isEmpty()) return
        _selection.value = null
        _busy.value = true
        host.session.save {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    // wait for pending writes of the open drawing
                    store.onWriter { }
                    val metas = ids.mapNotNull { store.readMeta(it) }
                    try {
                        when (target) {
                            ExportTarget.DEVICE -> metas.count { exporter.saveToDevice(it, format) } == metas.size && metas.isNotEmpty()
                            ExportTarget.SHARE -> {
                                val uris = ArrayList(metas.map { exporter.shareFile(it, format) })
                                withContext(Dispatchers.Main) { share(uris, format) }
                                true
                            }
                        }
                    } catch (e: Throwable) {
                        android.util.Log.w("Gallery", "export failed", e)
                        false
                    }
                }
                _busy.value = false
                when {
                    !result -> host.showImportant(R.string.export_failed)
                    target == ExportTarget.DEVICE -> host.showImportant(
                        if (format.isImage) R.string.export_saved_pictures else R.string.export_saved_downloads,
                    )
                }
            }
        }
    }

    private fun share(uris: ArrayList<Uri>, format: ExportFormat) {
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.type = format.mime
        send.clipData = android.content.ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(send, context.getString(R.string.export_share_title))
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    private fun io(block: () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { block() }
            refresh()
        }
    }
}
