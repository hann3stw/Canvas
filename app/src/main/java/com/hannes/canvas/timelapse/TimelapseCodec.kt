package com.hannes.canvas.timelapse

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32

private const val TAG = "Timelapse"
private const val AVC = MediaFormat.MIMETYPE_VIDEO_AVC
const val TIMELAPSE_FPS = 30
private const val FRAME_US = 1_000_000L / TIMELAPSE_FPS
private const val TIMEOUT_US = 10_000L

/** Copies I420 frames into and out of codec images (any plane layout). */
internal object ImageYuv {
    fun write(img: Image, src: ByteArray, w: Int, h: Int) {
        val p = img.planes
        writePlane(p[0], src, 0, w, h)
        writePlane(p[1], src, w * h, w / 2, h / 2)
        writePlane(p[2], src, w * h + w * h / 4, w / 2, h / 2)
    }

    fun read(img: Image, dst: ByteArray, w: Int, h: Int) {
        val p = img.planes
        val c = img.cropRect
        readPlane(p[0], dst, 0, w, h, c.left, c.top)
        readPlane(p[1], dst, w * h, w / 2, h / 2, c.left / 2, c.top / 2)
        readPlane(p[2], dst, w * h + w * h / 4, w / 2, h / 2, c.left / 2, c.top / 2)
    }

    private fun writePlane(p: Image.Plane, src: ByteArray, off: Int, pw: Int, ph: Int) {
        val buf = p.buffer
        val rs = p.rowStride
        val ps = p.pixelStride
        for (y in 0 until ph) {
            val row = y * rs
            if (ps == 1) {
                buf.position(row)
                buf.put(src, off + y * pw, pw)
            } else {
                var i = row
                var s = off + y * pw
                for (x in 0 until pw) { buf.put(i, src[s]); i += ps; s++ }
            }
        }
    }

    private fun readPlane(p: Image.Plane, dst: ByteArray, off: Int, pw: Int, ph: Int, x0: Int, y0: Int) {
        val buf = p.buffer
        val rs = p.rowStride
        val ps = p.pixelStride
        for (y in 0 until ph) {
            val row = (y0 + y) * rs + x0 * ps
            if (ps == 1) {
                buf.position(row)
                buf.get(dst, off + y * pw, pw)
            } else {
                var i = row
                var d = off + y * pw
                for (x in 0 until pw) { dst[d] = buf.get(i); i += ps; d++ }
            }
        }
    }
}

private fun encoderFormat(w: Int, h: Int, bitrate: Int, keySeconds: Int) =
    MediaFormat.createVideoFormat(AVC, w, h).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        setInteger(MediaFormat.KEY_FRAME_RATE, TIMELAPSE_FPS)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keySeconds)
        setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
    }

/** Video size for a drawing that the device's H.264 encoder accepts. */
fun timelapseVideoSize(docW: Int, docH: Int): Pair<Int, Int> {
    val caps = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .firstOrNull { it.isEncoder && it.supportedTypes.any { t -> t.equals(AVC, true) } }
            ?.getCapabilitiesForType(AVC)?.videoCapabilities
    } catch (e: Exception) {
        null
    }
    return VideoSize.fit(docW, docH) { w, h -> caps?.isSizeSupported(w, h) ?: true }
}

/**
 * Records a drawing: each submitted picture becomes one H.264 frame appended to the
 * recording file. All work runs on its own thread.
 */
class TimelapseRecorder(private val file: File, docW: Int, docH: Int) {
    private val thread = HandlerThread("timelapse").apply { start() }
    private val handler = Handler(thread.looper)
    private val queued = AtomicInteger(0)

    /** Size of the frames to submit (the size of an existing recording wins). */
    val width: Int
    val height: Int

    init {
        val h = TimelapseFile.readHeader(file)
        val size = if (h != null) h.width to h.height else timelapseVideoSize(docW, docH)
        width = size.first
        height = size.second
    }

    private var codec: MediaCodec? = null
    private var writer: TimelapseFile.Writer? = null
    private var configWritten = false
    private var failed = false
    private var frameNo = 0L
    private var lastCrc = -1L
    private val yuv = ByteArray(width * height * 3 / 2)
    private val info = MediaCodec.BufferInfo()

    /** True when nothing has been recorded yet. */
    fun isEmpty(): Boolean = TimelapseFile.readHeader(file) == null

    /** A premultiplied RGBA picture of [width] x [height] (any thread). */
    fun submit(rgba: ByteArray) {
        if (queued.get() > 3) return // far behind: skip this picture
        queued.incrementAndGet()
        handler.post {
            queued.decrementAndGet()
            try {
                encode(rgba)
            } catch (e: Exception) {
                Log.w(TAG, "recording failed", e)
                failed = true
                stopCodec(drain = false)
            }
        }
    }

    /** Writes out everything the encoder still holds; [then] runs on the recorder thread afterwards. */
    fun finishSegment(then: (() -> Unit)? = null) {
        handler.post {
            stopCodec(drain = true)
            then?.invoke()
        }
    }

    /** Deletes the recording; [then] runs on the recorder thread afterwards. */
    fun delete(then: (() -> Unit)? = null) {
        handler.post {
            stopCodec(drain = false)
            file.delete()
            lastCrc = -1L
            frameNo = 0L
            failed = false
            then?.invoke()
        }
    }

    fun close() {
        finishSegment()
        thread.quitSafely()
    }

    private fun encode(rgba: ByteArray) {
        if (failed || rgba.size != width * height * 4) return
        val crc = CRC32().apply { update(rgba) }.value
        if (crc == lastCrc) return // nothing visible changed
        lastCrc = crc
        Yuv.rgbaToI420(rgba, width, height, yuv)
        val c = codec ?: startCodec()
        var idx: Int
        var tries = 0
        while (true) {
            idx = c.dequeueInputBuffer(TIMEOUT_US)
            if (idx >= 0) break
            drain(c, false)
            if (++tries > 300) throw IllegalStateException("encoder stalled")
        }
        val img = c.getInputImage(idx) ?: throw IllegalStateException("no input image")
        ImageYuv.write(img, yuv, width, height)
        c.queueInputBuffer(idx, 0, yuv.size, frameNo * FRAME_US, 0)
        frameNo++
        drain(c, false)
    }

    private fun startCodec(): MediaCodec {
        val (w, h) = TimelapseFile.openForAppend(file, width, height).let { (wr, head) ->
            writer = wr
            head.width to head.height
        }
        val c = MediaCodec.createEncoderByType(AVC)
        try {
            c.configure(encoderFormat(w, h, 6_000_000, 10), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
        } catch (e: Exception) {
            c.release()
            writer?.close(); writer = null
            throw e
        }
        configWritten = false
        codec = c
        return c
    }

    private fun drain(c: MediaCodec, untilEnd: Boolean) {
        var waits = 0
        while (true) {
            val idx = c.dequeueOutputBuffer(info, if (untilEnd) TIMEOUT_US else 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!untilEnd || ++waits > 200) return
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> writeConfig(c.outputFormat)
                idx >= 0 -> {
                    val buf = c.getOutputBuffer(idx)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buf != null && info.size > 0 && config && !configWritten) {
                        // parameter sets only delivered as a buffer: keep them as csd-0
                        val data = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.get(data)
                        writer?.append(TimelapseFile.CONFIG, TimelapseFile.packConfig(data, ByteArray(0)))
                        configWritten = true
                    }
                    if (buf != null && info.size > 0 && !config) {
                        val data = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.get(data)
                        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        writer?.append(if (key) TimelapseFile.KEY_FRAME else TimelapseFile.FRAME, data)
                    }
                    c.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private fun writeConfig(f: MediaFormat) {
        if (configWritten) return
        val a = f.getByteBuffer("csd-0")?.let { bytes(it) } ?: return
        val b = f.getByteBuffer("csd-1")?.let { bytes(it) } ?: ByteArray(0)
        writer?.append(TimelapseFile.CONFIG, TimelapseFile.packConfig(a, b))
        configWritten = true
    }

    private fun stopCodec(drain: Boolean) {
        val c = codec ?: return
        codec = null
        try {
            if (drain) {
                val idx = c.dequeueInputBuffer(TIMEOUT_US * 10)
                if (idx >= 0) {
                    c.queueInputBuffer(idx, 0, 0, frameNo * FRAME_US, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    drain(c, true)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "finishing the recording failed", e)
        } finally {
            try { c.stop() } catch (_: Exception) {}
            c.release()
            try { writer?.close() } catch (_: Exception) {}
            writer = null
        }
    }
}

private fun bytes(b: ByteBuffer): ByteArray {
    val d = b.duplicate()
    d.position(0)
    return ByteArray(d.remaining()).also { d.get(it) }
}

/** Builds an MP4 from a recording (call off the main thread). */
object TimelapseVideo {
    class Cancelled : RuntimeException()

    data class Result(val frames: Int, val durationMs: Long)

    /**
     * @param maxFrames at most this many recorded frames (0: all), evenly picked
     * @param holdFrames how long the last picture stays (in frames)
     * @return null when there is nothing recorded
     */
    fun render(
        src: File,
        out: File,
        maxFrames: Int,
        holdFrames: Int,
        cancelled: () -> Boolean,
        progress: (Float) -> Unit,
    ): Result? {
        val total = TimelapseFile.countFrames(src)
        if (total == 0) return null
        val head = TimelapseFile.readHeader(src) ?: return null
        val w = head.width
        val h = head.height
        val picks = FramePicker.pick(total, maxFrames)
        val frame = ByteArray(w * h * 3 / 2)
        var decoded = 0
        var pickPos = 0
        var haveFrame = false
        out.parentFile?.mkdirs()
        out.delete()
        val enc = Mp4Encoder(out, w, h)
        var dec: MediaCodec? = null
        val info = MediaCodec.BufferInfo()
        var pts = 0L

        fun onDecoded(img: Image?) {
            if (pickPos < picks.size && decoded == picks[pickPos]) {
                if (img != null) {
                    ImageYuv.read(img, frame, w, h)
                    haveFrame = true
                }
                if (haveFrame) enc.add(frame)
                pickPos++
            }
            decoded++
            if (decoded % 8 == 0) progress(decoded.toFloat() / total * 0.95f)
        }

        fun drainDecoder(d: MediaCodec, untilEnd: Boolean) {
            var waits = 0
            while (true) {
                val idx = d.dequeueOutputBuffer(info, if (untilEnd) TIMEOUT_US else 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!untilEnd || ++waits > 300) return
                    idx >= 0 -> {
                        val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (info.size > 0 || !end) {
                            val img = try { d.getOutputImage(idx) } catch (e: Exception) { null }
                            onDecoded(img)
                            img?.close()
                        }
                        d.releaseOutputBuffer(idx, false)
                        if (end) return
                    }
                }
            }
        }

        fun finishDecoder() {
            val d = dec ?: return
            dec = null
            try {
                val idx = d.dequeueInputBuffer(TIMEOUT_US * 10)
                if (idx >= 0) {
                    d.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    drainDecoder(d, true)
                }
            } finally {
                try { d.stop() } catch (_: Exception) {}
                d.release()
            }
        }

        try {
            TimelapseFile.read(src) { type, data ->
                if (cancelled()) throw Cancelled()
                if (type == TimelapseFile.CONFIG) {
                    finishDecoder()
                    val (a, b) = TimelapseFile.unpackConfig(data) ?: return@read
                    val fmt = MediaFormat.createVideoFormat(AVC, w, h).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                        setByteBuffer("csd-0", ByteBuffer.wrap(a))
                        if (b.isNotEmpty()) setByteBuffer("csd-1", ByteBuffer.wrap(b))
                    }
                    val d = MediaCodec.createDecoderByType(AVC)
                    d.configure(fmt, null, null, 0)
                    d.start()
                    dec = d
                } else {
                    val d = dec ?: return@read
                    var idx: Int
                    var tries = 0
                    while (true) {
                        idx = d.dequeueInputBuffer(TIMEOUT_US)
                        if (idx >= 0) break
                        drainDecoder(d, false)
                        if (++tries > 300) throw IllegalStateException("decoder stalled")
                    }
                    val buf = d.getInputBuffer(idx)!!
                    buf.clear()
                    buf.put(data)
                    d.queueInputBuffer(idx, 0, data.size, pts, if (type == TimelapseFile.KEY_FRAME) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    pts += FRAME_US
                    drainDecoder(d, false)
                }
            }
            finishDecoder()
            if (!haveFrame) {
                enc.abort()
                out.delete()
                return null
            }
            repeat(holdFrames) {
                if (cancelled()) throw Cancelled()
                enc.add(frame)
            }
            enc.finish()
            progress(1f)
            return Result(enc.frames, enc.frames * 1000L / TIMELAPSE_FPS)
        } catch (e: Throwable) {
            try { finishDecoder() } catch (_: Exception) {}
            enc.abort()
            out.delete()
            throw e
        }
    }
}

/** H.264 MP4 writer fed with I420 frames at [TIMELAPSE_FPS]. */
private class Mp4Encoder(out: File, private val w: Int, private val h: Int) {
    private val codec = MediaCodec.createEncoderByType(AVC)
    private val muxer: MediaMuxer
    private var track = -1
    private var started = false
    private val info = MediaCodec.BufferInfo()
    var frames = 0
        private set

    init {
        try {
            codec.configure(encoderFormat(w, h, 12_000_000, 1), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: Exception) {
            codec.release()
            throw e
        }
    }

    fun add(i420: ByteArray) {
        var idx: Int
        var tries = 0
        while (true) {
            idx = codec.dequeueInputBuffer(TIMEOUT_US)
            if (idx >= 0) break
            drain(false)
            if (++tries > 300) throw IllegalStateException("encoder stalled")
        }
        val img = codec.getInputImage(idx) ?: throw IllegalStateException("no input image")
        ImageYuv.write(img, i420, w, h)
        codec.queueInputBuffer(idx, 0, i420.size, frames * FRAME_US, 0)
        frames++
        drain(false)
    }

    fun finish() {
        var idx: Int
        var tries = 0
        while (true) {
            idx = codec.dequeueInputBuffer(TIMEOUT_US)
            if (idx >= 0) break
            drain(false)
            if (++tries > 300) throw IllegalStateException("encoder stalled")
        }
        codec.queueInputBuffer(idx, 0, 0, frames * FRAME_US, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(true)
        codec.stop()
        codec.release()
        if (started) muxer.stop()
        muxer.release()
    }

    fun abort() {
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
        try { if (started) muxer.stop() } catch (_: Exception) {}
        try { muxer.release() } catch (_: Exception) {}
    }

    private fun drain(untilEnd: Boolean) {
        var waits = 0
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, if (untilEnd) TIMEOUT_US else 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!untilEnd || ++waits > 300) return
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    started = true
                }
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buf != null && info.size > 0 && !config && started) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }
}
