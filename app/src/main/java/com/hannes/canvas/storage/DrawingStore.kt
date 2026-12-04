package com.hannes.canvas.storage

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Everything needed to show a drawing (pixels of the painted parts only). */
class LoadedDrawing(val meta: DrawingMeta, val layers: Map<Long, LayerPixels>)

/** What the engine hands over for saving: layer pixels that changed (full size) and the thumbnail. */
class SaveData(
    val meta: DrawingMeta,
    /** Full-size premultiplied RGBA of the layers that changed since the last save. */
    val changed: Map<Long, ByteArray>,
    val thumb: Bitmap?,
)

/**
 * The drawings on disk: drawings/<id>/meta.json, L<layer id>.bin, thumb.png and refs/ (reference
 * pictures of that drawing). Writes happen one after another on a background thread.
 */
class DrawingStore(context: Context) {
    val root = File(context.filesDir, "drawings").apply { mkdirs() }
    private val legacyRefs = File(context.filesDir, "references")
    private val indexFile = File(root, "gallery.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "drawing-save") }

    fun dir(id: String) = File(root, id)
    fun refsDir(id: String) = File(dir(id), "refs")
    fun thumbFile(id: String) = File(dir(id), "thumb.png")
    private fun metaFile(id: String) = File(dir(id), "meta.json")
    private fun layerFile(id: String, layer: Long) = File(dir(id), "L$layer.bin")

    // ------------------------------------------------------------ gallery

    @Synchronized
    fun index(): GalleryIndex = try {
        if (indexFile.exists()) json.decodeFromString<GalleryIndex>(indexFile.readText()) else GalleryIndex()
    } catch (e: Exception) {
        Log.w(TAG, "gallery index unreadable", e)
        GalleryIndex()
    }

    @Synchronized
    fun saveIndex(i: GalleryIndex) = atomicWrite(indexFile, json.encodeToString(i).toByteArray())

    fun list(): List<DrawingMeta> = root.listFiles()?.filter { it.isDirectory }?.mapNotNull { readMeta(it.name) } ?: emptyList()

    fun readMeta(id: String): DrawingMeta? = try {
        val f = metaFile(id)
        if (f.exists()) json.decodeFromString<DrawingMeta>(f.readText()) else null
    } catch (e: Exception) {
        Log.w(TAG, "meta of $id unreadable", e)
        null
    }

    fun writeMeta(m: DrawingMeta) = atomicWrite(metaFile(m.id), json.encodeToString(m).toByteArray())

    // ------------------------------------------------------------ create / load / save

    fun newId(): String = UUID.randomUUID().toString()

    /**
     * Creates a drawing on disk. [layers] are written as given (e.g. a background picture).
     * The very first drawing takes over the reference pictures of older versions.
     */
    fun create(meta: DrawingMeta, layers: Map<Long, LayerPixels> = emptyMap()) {
        val d = dir(meta.id)
        d.mkdirs()
        for ((lid, p) in layers) writeLayer(meta.id, meta.width, meta.height, lid, p)
        writeMeta(meta)
        if (legacyRefs.exists() && !refsDir(meta.id).exists()) legacyRefs.renameTo(refsDir(meta.id))
    }

    fun load(id: String): LoadedDrawing? {
        val m = readMeta(id) ?: return null
        val layers = HashMap<Long, LayerPixels>()
        for (l in m.layers) {
            val f = layerFile(id, l.id)
            if (!f.exists()) continue
            try {
                layers[l.id] = f.inputStream().buffered(1 shl 16).use { LayerCodec.read(it, m.width, m.height) }
            } catch (e: Exception) {
                Log.w(TAG, "layer ${l.id} of $id unreadable", e)
            }
        }
        return LoadedDrawing(m, layers)
    }

    /** Pixels of one layer (for export from the gallery). */
    fun layerPixels(m: DrawingMeta, layer: Long): LayerPixels {
        val f = layerFile(m.id, layer)
        if (!f.exists()) return LayerPixels.EMPTY
        return try {
            f.inputStream().buffered(1 shl 16).use { LayerCodec.read(it, m.width, m.height) }
        } catch (e: Exception) {
            Log.w(TAG, "layer $layer of ${m.id} unreadable", e)
            LayerPixels.EMPTY
        }
    }

    /** Writes a save in the background: changed layers, then meta, then removes stale layer files. */
    fun save(data: SaveData, onDone: ((Boolean) -> Unit)? = null) {
        writer.execute {
            val ok = try {
                val m = data.meta
                if (!dir(m.id).exists()) throw IOException("drawing ${m.id} was deleted")
                for ((lid, px) in data.changed) writeLayer(m.id, m.width, m.height, lid, LayerCodec.crop(px, m.width, m.height))
                data.thumb?.let { t -> atomicWrite(thumbFile(m.id)) { out -> t.compress(Bitmap.CompressFormat.PNG, 100, out) } }
                writeMeta(m)
                val keep = m.layers.map { "L${it.id}.bin" }.toSet()
                dir(m.id).listFiles()?.forEach { f ->
                    if (f.name.startsWith("L") && f.name.endsWith(".bin") && f.name !in keep) f.delete()
                }
                true
            } catch (e: Exception) {
                Log.w(TAG, "save failed", e)
                false
            }
            onDone?.invoke(ok)
        }
    }

    /** Runs [block] on the writer thread after all queued writes and waits for it (call off the main thread). */
    fun <T> onWriter(block: () -> T): T = writer.submit(java.util.concurrent.Callable { block() }).get()

    private fun writeLayer(id: String, w: Int, h: Int, layer: Long, p: LayerPixels) {
        atomicWrite(layerFile(id, layer)) { out -> LayerCodec.write(out, w, h, p) }
    }

    // ------------------------------------------------------------ gallery operations

    fun delete(id: String) = writer.execute { dir(id).deleteRecursively() }

    fun duplicate(id: String, newName: String): DrawingMeta? {
        val m = readMeta(id) ?: return null
        val nid = newId()
        val now = System.currentTimeMillis()
        val src = dir(id)
        val dst = dir(nid)
        src.copyRecursively(dst, overwrite = true)
        val nm = m.copy(id = nid, name = newName, created = now, modified = now)
        writeMeta(nm)
        return nm
    }

    fun update(id: String, f: (DrawingMeta) -> DrawingMeta) {
        val m = readMeta(id) ?: return
        writeMeta(f(m))
    }

    // ------------------------------------------------------------ .canvas files (zip of the folder)

    fun exportArchive(id: String, out: java.io.OutputStream) {
        val d = dir(id)
        ZipOutputStream(out.buffered(1 shl 16)).use { z ->
            d.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { f ->
                z.putNextEntry(ZipEntry(f.relativeTo(d).invariantSeparatorsPath))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }

    /** Unpacks a .canvas file as a new drawing; returns its meta or null if it is not one. */
    fun importArchive(input: java.io.InputStream, folder: String?): DrawingMeta? {
        val nid = newId()
        val tmp = File(root, "import-$nid")
        try {
            tmp.mkdirs()
            val base = tmp.canonicalPath + File.separator
            ZipInputStream(input.buffered(1 shl 16)).use { z ->
                var e = z.nextEntry
                var total = 0L
                while (e != null) {
                    val f = File(tmp, e.name)
                    if (!f.canonicalPath.startsWith(base)) throw IOException("bad entry ${e.name}")
                    if (e.isDirectory) f.mkdirs() else {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { o -> total += z.copyTo(o) }
                        if (total > 4L * 1024 * 1024 * 1024) throw IOException("archive too large")
                    }
                    e = z.nextEntry
                }
            }
            val m = json.decodeFromString<DrawingMeta>(File(tmp, "meta.json").readText())
            if (!CanvasLimits.valid(m.width, m.height) || m.layers.isEmpty()) throw IOException("not a drawing")
            val now = System.currentTimeMillis()
            val nm = m.copy(id = nid, created = now, modified = now, folder = folder)
            atomicWrite(File(tmp, "meta.json"), json.encodeToString(nm).toByteArray())
            if (!tmp.renameTo(dir(nid))) throw IOException("could not move the drawing")
            return nm
        } catch (e: Exception) {
            Log.w(TAG, "import failed", e)
            tmp.deleteRecursively()
            return null
        }
    }

    // ------------------------------------------------------------ files

    private fun atomicWrite(f: File, bytes: ByteArray) = atomicWrite(f) { it.write(bytes) }

    private fun atomicWrite(f: File, write: (java.io.OutputStream) -> Unit) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.outputStream().buffered(1 shl 16).use { write(it) }
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) throw IOException("could not write ${f.name}")
        }
    }

    companion object {
        private const val TAG = "DrawingStore"
    }
}
