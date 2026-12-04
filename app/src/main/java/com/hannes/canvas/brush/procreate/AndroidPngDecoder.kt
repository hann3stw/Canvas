package com.hannes.canvas.brush.procreate

import android.graphics.BitmapFactory
import com.hannes.canvas.brush.GrayImage

/** PNG -> "white = paint" grayscale (luminance times alpha), downsampled if huge. */
object AndroidPngDecoder : PngDecoder {
    override fun decode(bytes: ByteArray): GrayImage? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        return GrayImage(w, h, ByteArray(w * h) { i ->
            val p = px[i]
            val l = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
            (l * (p ushr 24) / 255).toByte()
        })
    }
}
