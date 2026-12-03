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
}

class UndoManager(
    private val maxBytes: Long = 400L * 1024 * 1024,
    private val maxEntries: Int = 1000,
) {
    private val undoStack = ArrayDeque<UndoEntry>()
    private val redoStack = ArrayDeque<UndoEntry>()

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    fun push(e: UndoEntry) {
        undoStack.addLast(e)
        redoStack.clear()
        trim()
    }

    fun popUndo(): UndoEntry? = undoStack.removeLastOrNull()?.also { redoStack.addLast(it) }
    fun popRedo(): UndoEntry? = redoStack.removeLastOrNull()?.also { undoStack.addLast(it) }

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
