package com.hannes.canvas

import com.hannes.canvas.brush.BrushPreview
import com.hannes.canvas.brush.BrushTextures
import com.hannes.canvas.brush.BuiltinBrushes
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BrushRenderTest {
    @Test
    fun everyBuiltinBrushLeavesPaint() {
        val outDir = System.getProperty("brushPreviewDir")?.let { File(it).apply { mkdirs() } }
        for (b in BuiltinBrushes.all) {
            val w = 600
            val h = 160
            val cov = BrushPreview.coverage(b, w, h, 40f)
            val painted = cov.count { it > 0.05f }
            assertTrue("${b.id} painted $painted px", painted > 2000)
            assertTrue("${b.id} coverage in range", cov.all { it in 0f..1.0001f })
            outDir?.let { dir ->
                val bytes = ByteArray(w * h) { (255 - (cov[it] * b.defaultOpacity.coerceAtLeast(0.6f) * 255).toInt().coerceIn(0, 255)).toByte() }
                File(dir, "${b.id}.pgm").outputStream().use {
                    it.write("P5 $w $h 255\n".toByteArray()); it.write(bytes)
                }
            }
        }
        for (id in BrushTextures.builtinShapes + BrushTextures.builtinGrains) {
            if (id == "round") continue
            val t = BrushTextures.get(id)!!
            outDir?.let { dir ->
                File(dir, "tex_${id.replace(':', '_')}.pgm").outputStream().use {
                    it.write("P5 ${t.size} ${t.size} 255\n".toByteArray()); it.write(t.data)
                }
            }
        }
    }
}
