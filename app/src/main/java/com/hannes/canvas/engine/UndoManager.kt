package com.hannes.canvas.engine

import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.zip.Deflater
import java.util.zip.Inflater

/** One undoable step. Executed on the GL thread. */
interface UndoEntry {
    val sizeBytes: Long
    /** Region that changed (for partial recomposition) or null for everything. */
    val dirty: IRect?
    fun undo(engine: CanvasEngine)
    fun redo(engine: CanvasEngine)
    /** Layers whose pixels this entry changes (for saving only what changed). */
    fun pixelLayers(): List<Long> = emptyList()
}

/**
 * Pixel data that is compressed in the background to keep the history large.
 */
class PatchData(raw: ByteArray) {
    private var raw: ByteArray? = raw
    private var compressed: ByteArray? = null

    @get:Synchronized
    val size: Long get() = (compressed?.size ?: raw?.size ?: 0).toLong()

    @Synchronized
    fun get(expectedSize: Int): ByteArray {
        raw?.let { return it }
        val inf = Inflater()
        inf.setInput(compressed!!)
        val outBuf = ByteArray(expectedSize)
        var off = 0
        while (off < expectedSize && !inf.finished()) {
            val n = inf.inflate(outBuf, off, expectedSize - off)
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
            off += n
        }
        inf.end()
        return outBuf
    }

    @Synchronized
    fun compress() {
        val r = raw ?: return
        val def = Deflater(1)
        def.setInput(r)
        def.finish()
        val bos = ByteArrayOutputStream(r.size / 8 + 64)
        val buf = ByteArray(64 * 1024)
        while (!def.finished()) {
            val n = def.deflate(buf)
            bos.write(buf, 0, n)
        }
        def.end()
        compressed = bos.toByteArray()
        raw = null
    }

    companion object {
        private val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "undo-compress").apply { priority = Thread.MIN_PRIORITY }
        }

        fun of(raw: ByteArray): PatchData = PatchData(raw).also { p -> executor.execute { p.compress() } }
    }
}

/** Swaps a rectangular region of a layer with stored pixels (undo and redo are the same op). */
class PixelPatch(
    private val layerId: Long,
    private val rect: IRect,
    private var data: PatchData,
) : UndoEntry {
    override val sizeBytes: Long get() = data.size + 64
    override val dirty: IRect get() = rect

    private fun swap(engine: CanvasEngine) {
        val layer = engine.document?.layerById(layerId) ?: return
        val current = engine.readRegion(layer.target, rect)
        engine.writeRegion(layer.target, rect, data.get(rect.width * rect.height * 4))
        data = PatchData.of(current)
    }

    override fun undo(engine: CanvasEngine) = swap(engine)
    override fun redo(engine: CanvasEngine) = swap(engine)
    override fun pixelLayers() = listOf(layerId)
}

/** Pixels and properties of a layer that was taken out of the document. */
class LayerSnapshot(val id: Long, val props: LayerProps, val pixels: PatchData)

/**
 * A layer that exists after the operation ([presentAfter], add / duplicate) or not (delete).
 * The removed layer is kept as compressed pixels.
 */
class LayerPresence(
    private val id: Long,
    private val index: Int,
    private var snapshot: LayerSnapshot?,
    private val presentAfter: Boolean,
) : UndoEntry {
    override val sizeBytes: Long get() = (snapshot?.pixels?.size ?: 0L) + 64
    override val dirty: IRect? get() = null

    private fun remove(engine: CanvasEngine) { snapshot = engine.takeLayer(id) }
    private fun insert(engine: CanvasEngine) {
        snapshot?.let { engine.putLayer(it, index) }
        snapshot = null
    }

    override fun undo(engine: CanvasEngine) = if (presentAfter) remove(engine) else insert(engine)
    override fun redo(engine: CanvasEngine) = if (presentAfter) insert(engine) else remove(engine)
    override fun pixelLayers() = listOf(id)
}

class LayerMove(private val id: Long, private val from: Int, private val to: Int) : UndoEntry {
    override val sizeBytes: Long get() = 32
    override val dirty: IRect? get() = null
    override fun undo(engine: CanvasEngine) = engine.moveLayerTo(id, from)
    override fun redo(engine: CanvasEngine) = engine.moveLayerTo(id, to)
}

class LayerPropsChange(private val id: Long, private val before: LayerProps, private val after: LayerProps) : UndoEntry {
    override val sizeBytes: Long get() = 128
    override val dirty: IRect? get() = null
    override fun undo(engine: CanvasEngine) { engine.document?.layerById(id)?.setProps(before) }
    override fun redo(engine: CanvasEngine) { engine.document?.layerById(id)?.setProps(after) }
}

/** A change of the selection: swaps a region of the mask (and whether a selection exists). */
class SelectionPatch(
    private val rect: IRect,
    private var data: PatchData,
    private var otherActive: Boolean,
) : UndoEntry {
    override val sizeBytes: Long get() = data.size + 64
    /** Nothing to recomposite, the outline is drawn on the display. */
    override val dirty: IRect get() = IRect()

    private fun swap(engine: CanvasEngine) {
        val (cur, was) = engine.swapSelection(rect, data.get(rect.width * rect.height), otherActive)
        data = PatchData.of(cur)
        otherActive = was
    }

    override fun undo(engine: CanvasEngine) = swap(engine)
    override fun redo(engine: CanvasEngine) = swap(engine)
}

/** Several entries that are undone / redone together (in reverse order on undo). */
class CompoundEntry(private val entries: List<UndoEntry>) : UndoEntry {
    override val sizeBytes: Long get() = entries.sumOf { it.sizeBytes }
    override val dirty: IRect? get() = null
    override fun undo(engine: CanvasEngine) { for (e in entries.asReversed()) e.undo(engine) }
    override fun redo(engine: CanvasEngine) { for (e in entries) e.redo(engine) }
    override fun pixelLayers() = entries.flatMap { it.pixelLayers() }
}

class UndoManager(
    private val maxBytes: Long = 400L * 1024 * 1024,
    private val maxEntries: Int = 1000,
) {
    private val undoStack = ArrayDeque<UndoEntry>()
    private val redoStack = ArrayDeque<UndoEntry>()

    /** Called for every entry that is pushed, undone or redone. */
    var onChange: ((UndoEntry) -> Unit)? = null

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    fun push(e: UndoEntry) {
        undoStack.addLast(e)
        redoStack.clear()
        trim()
        onChange?.invoke(e)
    }

    fun popUndo(): UndoEntry? = undoStack.removeLastOrNull()?.also { redoStack.addLast(it); onChange?.invoke(it) }
    fun popRedo(): UndoEntry? = redoStack.removeLastOrNull()?.also { undoStack.addLast(it); onChange?.invoke(it) }

    fun clear() {
        undoStack.clear(); redoStack.clear()
    }

    private fun trim() {
        while (undoStack.size > maxEntries) undoStack.removeFirst()
        var total = undoStack.sumOf { it.sizeBytes }
        while (total > maxBytes && undoStack.size > 20) {
            total -= undoStack.removeFirst().sizeBytes
        }
    }
}
