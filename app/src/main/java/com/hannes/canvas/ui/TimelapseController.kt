package com.hannes.canvas.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import com.hannes.canvas.R
import com.hannes.canvas.storage.DrawingMeta
import com.hannes.canvas.timelapse.TIMELAPSE_FPS
import com.hannes.canvas.timelapse.TimelapseFile
import com.hannes.canvas.timelapse.TimelapseRecorder
import com.hannes.canvas.timelapse.TimelapseVideo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Longest video for the length choice (0: the whole recording). */
enum class TimelapseLength(val seconds: Int) { FULL(0), S60(60), S30(30), S15(15) }

/** State of the timelapse player (null: closed). */
data class TimelapseUi(
    val length: TimelapseLength = TimelapseLength.FULL,
    val hold: Boolean = true,
    val rendering: Boolean = true,
    val progress: Float = 0f,
    val video: File? = null,
    val durationMs: Long = 0,
    val recordedFrames: Int = 0,
    val empty: Boolean = false,
    val failed: Boolean = false,
    val saving: Boolean = false,
)

/**
 * Records the open drawing (one frame after each stroke, undo or layer change) and makes the
 * video for the player, the device and the share sheet.
 */
class TimelapseController(private val context: Context, private val host: CanvasController) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var dir: File? = null
    private var docSize = 0 to 0
    private var recorder: TimelapseRecorder? = null
    private var lastCapture = 0L
    private val delayedCapture = Runnable { capture() }
    private val renderGen = AtomicInteger(0)

    private val _recording = MutableStateFlow(false)
    /** Recording is on for the open drawing. */
    val recording: StateFlow<Boolean> = _recording.asStateFlow()

    private val _ui = MutableStateFlow<TimelapseUi?>(null)
    val ui: StateFlow<TimelapseUi?> = _ui.asStateFlow()

    private val file get() = dir?.let { File(it, TimelapseFile.NAME) }

    fun open(drawingDir: File, m: DrawingMeta) {
        close()
        dir = drawingDir
        docSize = m.width to m.height
        _recording.value = m.timelapse
        if (m.timelapse) startRecorder()
    }

    /** The drawing is closed: the last picture is recorded, then the recording is finished. */
    fun close() {
        main.removeCallbacks(delayedCapture)
        closePlayer()
        stopRecorder()
        dir = null
    }

    /** The app goes to the background: finish what the encoder holds (a new segment starts later). */
    fun pause() {
        main.removeCallbacks(delayedCapture)
        val r = recorder ?: return
        val b = host.bridge
        if (b == null) {
            r.finishSegment()
            return
        }
        b.captureFrame(r.width, r.height) { f ->
            if (f != null) r.submit(f)
            r.finishSegment()
        }
    }

    private fun startRecorder() {
        val f = file ?: return
        if (recorder != null) return
        recorder = try {
            TimelapseRecorder(f, docSize.first, docSize.second)
        } catch (e: Exception) {
            Log.w("Timelapse", "no recorder", e)
            null
        }
    }

    private fun stopRecorder() {
        val r = recorder ?: return
        recorder = null
        val b = host.bridge
        if (b == null) {
            r.close()
            return
        }
        b.captureFrame(r.width, r.height) { f ->
            if (f != null) r.submit(f)
            r.close()
        }
    }

    /** The picture changed: record it (at most a few pictures per second). */
    fun onCanvasChanged() {
        if (recorder == null) return
        main.removeCallbacks(delayedCapture)
        val wait = lastCapture + MIN_GAP_MS - System.currentTimeMillis()
        if (wait <= 0) capture() else main.postDelayed(delayedCapture, wait)
    }

    /** The canvas is shown: a new recording starts with the empty (or imported) picture. */
    fun onCanvasReady() {
        val r = recorder ?: return
        if (r.isEmpty()) capture()
    }

    private fun capture() {
        val r = recorder ?: return
        val b = host.bridge ?: return
        lastCapture = System.currentTimeMillis()
        b.captureFrame(r.width, r.height) { f -> if (f != null) r.submit(f) }
    }

    fun setRecording(enabled: Boolean) {
        if (_recording.value == enabled || dir == null) return
        _recording.value = enabled
        host.session.setTimelapse(enabled)
        if (enabled) {
            startRecorder()
            capture()
        } else {
            stopRecorder()
        }
    }

    // ------------------------------------------------------------- player

    fun openPlayer() {
        if (dir == null) return
        _ui.value = TimelapseUi()
        prepare()
    }

    fun closePlayer() {
        renderGen.incrementAndGet()
        _ui.value = null
    }

    fun setLength(l: TimelapseLength) {
        if (_ui.value?.length == l) return
        _ui.update { it?.copy(length = l) }
        prepare()
    }

    fun setHold(h: Boolean) {
        if (_ui.value?.hold == h) return
        _ui.update { it?.copy(hold = h) }
        prepare()
    }

    /** Makes the video with the chosen length (the recording is brought up to date first). */
    private fun prepare() {
        val opts = _ui.value ?: return
        val src = file ?: return
        val gen = renderGen.incrementAndGet()
        _ui.update { it?.copy(rendering = true, progress = 0f, video = null, empty = false, failed = false) }
        val name = (host.session.meta?.name ?: context.getString(R.string.app_name)) + " " + context.getString(R.string.timelapse)
        val go = { worker.execute { render(gen, src, name, opts.length, opts.hold) } }
        val r = recorder
        val b = host.bridge
        if (r != null && b != null) {
            b.captureFrame(r.width, r.height) { f ->
                if (f != null) r.submit(f)
                r.finishSegment { go() }
            }
        } else if (r != null) {
            r.finishSegment { go() }
        } else {
            go()
        }
    }

    private fun render(gen: Int, src: File, name: String, length: TimelapseLength, hold: Boolean) {
        if (renderGen.get() != gen) return
        val outDir = File(context.cacheDir, "export/timelapse")
        outDir.deleteRecursively()
        val out = File(outDir, safeName(name) + ".mp4")
        var recorded = 0
        val result = try {
            recorded = TimelapseFile.countFrames(src)
            TimelapseVideo.render(
                src, out,
                maxFrames = length.seconds * TIMELAPSE_FPS,
                holdFrames = if (hold) HOLD_SECONDS * TIMELAPSE_FPS else 0,
                cancelled = { renderGen.get() != gen },
                progress = { p -> main.post { if (renderGen.get() == gen) _ui.update { it?.copy(progress = p) } } },
            )
        } catch (e: TimelapseVideo.Cancelled) {
            return
        } catch (e: Throwable) {
            Log.w("Timelapse", "video failed", e)
            main.post {
                if (renderGen.get() == gen) _ui.update { it?.copy(rendering = false, failed = true, recordedFrames = recorded) }
            }
            return
        }
        main.post {
            if (renderGen.get() != gen) return@post
            _ui.update {
                it?.copy(
                    rendering = false,
                    video = if (result != null) out else null,
                    durationMs = result?.durationMs ?: 0,
                    recordedFrames = recorded,
                    empty = result == null,
                )
            }
        }
    }

    /** Puts the video into Movies/Canvas (shown in the gallery app). */
    fun saveVideo() {
        val v = _ui.value?.video ?: return
        _ui.update { it?.copy(saving = true) }
        worker.execute {
            val ok = try {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, v.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Canvas")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                    ?: throw java.io.IOException("no uri")
                try {
                    resolver.openOutputStream(uri)?.use { o -> v.inputStream().use { it.copyTo(o) } }
                        ?: throw java.io.IOException("no stream")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                true
            } catch (e: Exception) {
                Log.w("Timelapse", "save failed", e)
                false
            }
            main.post {
                _ui.update { it?.copy(saving = false) }
                host.showImportant(if (ok) R.string.timelapse_saved else R.string.timelapse_save_failed)
            }
        }
    }

    fun shareVideo() {
        val v = _ui.value?.video ?: return
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", v)
        val send = Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(send, context.getString(R.string.export_share_title))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    /** Throws the recording away; recording (if on) starts again with the current picture. */
    fun deleteRecording() {
        val f = file ?: return
        val r = recorder
        renderGen.incrementAndGet()
        _ui.update { it?.copy(rendering = false, video = null, empty = true, recordedFrames = 0, failed = false) }
        if (r != null) {
            r.delete { main.post { capture() } }
        } else {
            worker.execute { f.delete() }
        }
    }

    private fun safeName(n: String) =
        n.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifEmpty { "Canvas" }.take(80)

    companion object {
        private const val MIN_GAP_MS = 300L
        const val HOLD_SECONDS = 3
    }
}
