package com.hannes.canvas

import com.hannes.canvas.brush.BrushPreview
import com.hannes.canvas.brush.GrayImage
import com.hannes.canvas.brush.procreate.Bplist
import com.hannes.canvas.brush.procreate.ImportException
import com.hannes.canvas.brush.procreate.KeyedArchive
import com.hannes.canvas.brush.procreate.PngDecoder
import com.hannes.canvas.brush.procreate.ProcreateImporter
import com.hannes.canvas.brush.procreate.Uid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ProcreateImportTest {
    private val decoder = PngDecoder { MiniPng.decodeGray(it) }

    /** Builds a tiny binary plist by hand: {"a": 1, "b": [true, "x"], "c": 2.5, "u": UID(3)}. */
    private fun sampleBplist(): ByteArray {
        val objs = ArrayList<ByteArray>()
        fun str(s: String) = byteArrayOf((0x50 or s.length).toByte()) + s.toByteArray()
        // 0 dict, 1..4 keys, 5 int, 6 array, 7 true, 8 "x", 9 real, 10 uid
        objs.add(byteArrayOf(0xD4.toByte(), 1, 2, 3, 4, 5, 6, 9, 10))
        objs.add(str("a")); objs.add(str("b")); objs.add(str("c")); objs.add(str("u"))
        objs.add(byteArrayOf(0x10, 1))
        objs.add(byteArrayOf(0xA2.toByte(), 7, 8))
        objs.add(byteArrayOf(0x09))
        objs.add(str("x"))
        objs.add(byteArrayOf(0x23) + java.nio.ByteBuffer.allocate(8).putDouble(2.5).array())
        objs.add(byteArrayOf(0x80.toByte(), 3))
        val out = ByteArrayOutputStream()
        out.write("bplist00".toByteArray())
        val offsets = ArrayList<Int>()
        for (o in objs) { offsets.add(out.size()); out.write(o) }
        val table = out.size()
        for (o in offsets) out.write(o)
        val trailer = java.nio.ByteBuffer.allocate(32)
        trailer.position(6); trailer.put(1); trailer.put(1)
        trailer.putLong(objs.size.toLong()); trailer.putLong(0); trailer.putLong(table.toLong())
        out.write(trailer.array())
        return out.toByteArray()
    }

    @Test
    fun parsesBinaryPlist() {
        val m = Bplist.parse(sampleBplist()) as Map<*, *>
        assertEquals(1L, m["a"])
        assertEquals(listOf(true, "x"), m["b"])
        assertEquals(2.5, m["c"])
        assertEquals(Uid(3), m["u"])
    }

    @Test
    fun rejectsNonBrushZip() {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { it.putNextEntry(ZipEntry("hello.txt")); it.write("hi".toByteArray()); it.closeEntry() }
        try {
            ProcreateImporter(decoder).read(ByteArrayInputStream(bos.toByteArray()), "x.brushset")
            fail("expected exception")
        } catch (e: ImportException) {
            assertEquals(ImportException.Reason.NOT_A_BRUSH_FILE, e.reason)
        }
    }

    /** Imports a real .brushset if BRUSHSET_PATH is set (not committed: third-party content). */
    @Test
    fun importsRealBrushset() {
        val path = System.getProperty("brushsetPath") ?: return
        val f = File(path)
        if (!f.exists()) return
        val result = f.inputStream().use { ProcreateImporter(decoder).read(it, f.name) }
        assertTrue(result.brushes.isNotEmpty())
        val outDir = System.getProperty("brushPreviewDir")?.let { File(it, "procreate").apply { mkdirs() } }
        for ((i, b) in result.brushes.withIndex()) {
            val w = 530
            val h = 162
            val cov = BrushPreview.coverage(b, w, h, (h * 0.3f).coerceAtMost(b.maxSize))
            assertTrue("${b.name} paints", cov.count { it > 0.05f } > 500)
            outDir?.let { dir ->
                val bytes = ByteArray(w * h) { (cov[it] * b.defaultOpacity * 255).toInt().coerceIn(0, 255).toByte() }
                File(dir, "%02d.pgm".format(i)).outputStream().use {
                    it.write("P5 $w $h 255\n".toByteArray()); it.write(bytes)
                }
                File(dir, "%02d.txt".format(i)).writeText(b.toString())
            }
        }
        println("Imported '${result.setName}': ${result.brushes.size} brushes, skipped ${result.skipped}")
    }

    @Test
    fun keyedArchiveCurve() {
        // curve stored as root -> {points -> {NS.objects -> ["{0, 0}", "{1, 0.5}"]}}
        val root = KeyedArchiveFixture.build()
        val a = KeyedArchive(root)
        assertEquals(listOf(0f, 0f, 1f, 0.5f), a.curve("curve"))
        assertEquals(0.25f, a.num("size", 0f), 1e-6f)
        assertEquals("Test", a.string("name"))
    }
}
