package com.hannes.canvas.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer

enum class ExportFormat(val ext: String, val mime: String) {
    PNG("png", "image/png"),
    JPG("jpg", "image/jpeg"),
    PSD("psd", "image/vnd.adobe.photoshop"),
    PDF("pdf", "application/pdf"),
    CANVAS("canvas", "application/octet-stream");

    val isImage get() = this == PNG || this == JPG
}

/** Exports drawings from their saved files (call off the main thread). */
class Exporter(private val context: Context, private val store: DrawingStore, private val backgroundName: String) {

    fun write(m: DrawingMeta, format: ExportFormat, out: OutputStream) {
        when (format) {
            ExportFormat.PNG -> flatBitmap(m, opaque = false).let { it.compress(Bitmap.CompressFormat.PNG, 100, out); it.recycle() }
            ExportFormat.JPG -> flatBitmap(m, opaque = true).let { it.compress(Bitmap.CompressFormat.JPEG, 95, out); it.recycle() }
            ExportFormat.PDF -> writePdf(m, out)
            ExportFormat.PSD -> writePsd(m, out)
            ExportFormat.CANVAS -> store.exportArchive(m.id, out)
        }
        out.flush()
    }

    private fun layers(m: DrawingMeta) = m.layers.map { it to store.layerPixels(m, it.id) }

    private fun flatten(m: DrawingMeta, loaded: List<Pair<LayerMeta, LayerPixels>> = layers(m)): ByteArray =
        Compositor.flatten(
            m.width, m.height,
            if (m.backgroundVisible) m.backgroundColor or (0xFF shl 24) else null,
            loaded.map { (l, p) -> FlatLayer(p, l.opacity, l.visible, l.blend, l.clipping) },
        )

    private fun flatBitmap(m: DrawingMeta, opaque: Boolean): Bitmap {
        val px = flatten(m)
        val bmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(px))
        if (!opaque || m.backgroundVisible) return bmp
        // JPEG has no transparency: put the picture on white
        val out = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(bmp, 0f, 0f, null)
        }
        bmp.recycle()
        return out
    }

    private fun writePdf(m: DrawingMeta, out: OutputStream) {
        val bmp = flatBitmap(m, opaque = false)
        // page size for printing at 300 dpi
        val k = 72f / 300f
        val pw = (m.width * k).toInt().coerceAtLeast(1)
        val ph = (m.height * k).toInt().coerceAtLeast(1)
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(pw, ph, 1).create())
            page.canvas.scale(k, k)
            page.canvas.drawBitmap(bmp, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            doc.finishPage(page)
            doc.writeTo(out)
        } finally {
            doc.close()
            bmp.recycle()
        }
    }

    private fun writePsd(m: DrawingMeta, out: OutputStream) {
        val loaded = layers(m)
        val merged = flatten(m, loaded)
        val psdLayers = ArrayList<PsdLayer>()
        if (m.backgroundVisible) {
            val c = m.backgroundColor
            val solid = ByteArray(m.width * m.height * 4)
            var i = 0
            while (i < solid.size) {
                solid[i] = (c shr 16).toByte(); solid[i + 1] = (c shr 8).toByte(); solid[i + 2] = c.toByte(); solid[i + 3] = -1
                i += 4
            }
            psdLayers.add(PsdLayer(backgroundName, LayerPixels(0, 0, m.width, m.height, solid), 1f, true, "NORMAL", false))
        }
        for ((l, p) in loaded) psdLayers.add(PsdLayer(l.name, p, l.opacity, l.visible, l.blend, l.clipping))
        PsdWriter.write(out, m.width, m.height, psdLayers, merged, transparent = !m.backgroundVisible)
    }

    fun fileName(m: DrawingMeta, format: ExportFormat): String {
        val base = m.name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifEmpty { "Canvas" }.take(80)
        return "$base.${format.ext}"
    }

    /** Pictures go to Pictures/Canvas (gallery app), other files to Download/Canvas. */
    fun saveToDevice(m: DrawingMeta, format: ExportFormat): Boolean {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(m, format))
            put(MediaStore.MediaColumns.MIME_TYPE, format.mime)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                (if (format.isImage) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS) + "/Canvas",
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (format.isImage) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val uri = resolver.insert(collection, values) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { write(m, format, it.buffered(1 shl 16)) } ?: throw java.io.IOException("no stream")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        } catch (e: Exception) {
            android.util.Log.w("Exporter", "export failed", e)
            resolver.delete(uri, null, null)
            false
        }
    }

    /** Writes the file for the share sheet; returns its content uri. */
    fun shareFile(m: DrawingMeta, format: ExportFormat): Uri {
        val dir = File(context.cacheDir, "export/${m.id}").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, fileName(m, format))
        f.outputStream().buffered(1 shl 16).use { write(m, format, it) }
        return FileProvider.getUriForFile(context, context.packageName + ".files", f)
    }
}
