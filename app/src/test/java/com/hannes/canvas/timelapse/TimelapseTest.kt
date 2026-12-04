package com.hannes.canvas.timelapse

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class TimelapseTest {

    private fun tmp() = File.createTempFile("timelapse", ".bin").apply { delete(); deleteOnExit() }

    @Test
    fun recordsRoundTripAndSurviveBrokenTail() {
        val f = tmp()
        val (w, head) = TimelapseFile.openForAppend(f, 1920, 1072)
        assertEquals(TimelapseFile.Header(1920, 1072), head)
        w.append(TimelapseFile.CONFIG, TimelapseFile.packConfig(byteArrayOf(1, 2), byteArrayOf(3)))
        w.append(TimelapseFile.KEY_FRAME, ByteArray(100) { it.toByte() })
        w.append(TimelapseFile.FRAME, ByteArray(10))
        w.close()
        val good = f.length()
        // a crash while writing leaves half a record
        f.appendBytes(byteArrayOf(TimelapseFile.FRAME, 0, 0, 1, 0, 9, 9))
        assertEquals(2, TimelapseFile.countFrames(f))
        assertEquals(good, TimelapseFile.validLength(f))

        // appending again cuts the broken record off and keeps the old size
        val (w2, head2) = TimelapseFile.openForAppend(f, 640, 480)
        assertEquals(TimelapseFile.Header(1920, 1072), head2)
        w2.append(TimelapseFile.FRAME, ByteArray(5))
        w2.close()
        val types = ArrayList<Byte>()
        var config: Pair<ByteArray, ByteArray>? = null
        TimelapseFile.read(f) { t, d ->
            types.add(t)
            if (t == TimelapseFile.CONFIG) config = TimelapseFile.unpackConfig(d)
        }
        assertEquals(listOf(TimelapseFile.CONFIG, TimelapseFile.KEY_FRAME, TimelapseFile.FRAME, TimelapseFile.FRAME), types)
        assertArrayEquals(byteArrayOf(1, 2), config!!.first)
        assertArrayEquals(byteArrayOf(3), config!!.second)
    }

    @Test
    fun badFileIsNoRecording() {
        val f = tmp()
        assertNull(TimelapseFile.readHeader(f))
        assertEquals(0, TimelapseFile.countFrames(f))
        f.writeBytes(ByteArray(20))
        assertNull(TimelapseFile.readHeader(f))
        assertEquals(0L, TimelapseFile.validLength(f))
        RandomAccessFile(f, "rw").use { it.setLength(0) }
        val (w, _) = TimelapseFile.openForAppend(f, 64, 64)
        w.close()
        assertEquals(TimelapseFile.Header(64, 64), TimelapseFile.readHeader(f))
    }

    @Test
    fun pickKeepsEverythingWhenShort() {
        assertArrayEquals(intArrayOf(0, 1, 2), FramePicker.pick(3, 0))
        assertArrayEquals(intArrayOf(0, 1, 2), FramePicker.pick(3, 10))
        assertEquals(0, FramePicker.pick(0, 10).size)
        assertArrayEquals(intArrayOf(4), FramePicker.pick(5, 1))
    }

    @Test
    fun pickSpreadsEvenlyWithFirstAndLast() {
        val p = FramePicker.pick(1000, 450)
        assertEquals(450, p.size)
        assertEquals(0, p.first())
        assertEquals(999, p.last())
        for (i in 1 until p.size) {
            assertTrue(p[i] > p[i - 1])
            assertTrue(p[i] - p[i - 1] in 2..3)
        }
        assertArrayEquals(intArrayOf(0, 2, 5, 7, 9), FramePicker.pick(10, 5))
    }

    @Test
    fun videoSizeFits1080p() {
        assertEquals(1920 to 1072, VideoSize.fit(3840, 2160))
        assertEquals(1072 to 1520, VideoSize.fit(2480, 3508))
        assertEquals(1072 to 1072, VideoSize.fit(4096, 4096))
        // small drawings are not enlarged
        assertEquals(800 to 592, VideoSize.fit(800, 600))
        // the encoder decides
        val (w, h) = VideoSize.fit(3840, 2160) { w, _ -> w <= 1280 }
        assertTrue(w <= 1280 && w % 16 == 0 && h % 16 == 0)
    }

    @Test
    fun colorsBt709() {
        val w = 4
        val h = 2
        val rgba = ByteArray(w * h * 4)
        fun set(x: Int, y: Int, r: Int, g: Int, b: Int, a: Int) {
            val p = (y * w + x) * 4
            rgba[p] = r.toByte(); rgba[p + 1] = g.toByte(); rgba[p + 2] = b.toByte(); rgba[p + 3] = a.toByte()
        }
        // left block black, right block transparent (= white)
        for (y in 0..1) for (x in 0..1) set(x, y, 0, 0, 0, 255)
        val out = ByteArray(w * h * 3 / 2)
        Yuv.rgbaToI420(rgba, w, h, out)
        val u = { i: Int -> out[i].toInt() and 0xFF }
        assertEquals(16, u(0))
        assertEquals(235, u(2))
        assertEquals(128, u(8)); assertEquals(128, u(9))
        assertEquals(128, u(10)); assertEquals(128, u(11))
        // pure red
        for (y in 0..1) for (x in 0..3) set(x, y, 255, 0, 0, 255)
        Yuv.rgbaToI420(rgba, w, h, out)
        assertEquals(63, u(0))
        assertTrue(u(8) < 128 && u(10) > 230)
    }
}
