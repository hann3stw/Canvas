package com.hannes.canvas.ui

import android.os.Handler
import android.os.Looper
import com.hannes.canvas.brush.PaperType
import com.hannes.canvas.engine.BlendMode
import com.hannes.canvas.engine.InitialDocument
import com.hannes.canvas.engine.LayerProps
import com.hannes.canvas.storage.DrawingMeta
import com.hannes.canvas.storage.DrawingStore
import com.hannes.canvas.storage.LayerMeta
import com.hannes.canvas.storage.LoadedDrawing
import com.hannes.canvas.storage.SaveData

fun LayerMeta.toProps() = LayerProps(
    name = name, opacity = opacity, visible = visible,
    blendMode = BlendMode.entries.firstOrNull { it.name == blend } ?: BlendMode.NORMAL,
    alphaLock = alphaLock, clipping = clipping, locked = locked,
)

fun LayerProps.toMeta(id: Long) = LayerMeta(id, name, opacity, visible, blendMode.name, alphaLock, clipping, locked)

fun LoadedDrawing.toInitial() = InitialDocument(
    layers = meta.layers.map { it.id to it.toProps() },
    pixels = layers,
    currentIndex = meta.currentIndex,
    backgroundColor = meta.backgroundColor,
    backgroundVisible = meta.backgroundVisible,
)

/**
 * The drawing that is open on the canvas: saves it automatically a moment after each change,
 * and when the app goes to the background or back to the gallery.
 */
class DrawingSession(private val host: CanvasController, val store: DrawingStore) {
    private val main = Handler(Looper.getMainLooper())

    /** The open drawing (null: gallery). */
    @Volatile
    var meta: DrawingMeta? = null
        private set

    @Volatile
    private var forceNext = false
    private val autosave = Runnable { save(null) }

    fun opened(m: DrawingMeta) {
        meta = m
        forceNext = false
        host.loadPaper(PaperType.of(m.paper))
        host.refs.openStore(store.refsDir(m.id))
        host.timelapse.open(store.dir(m.id), m)
    }

    /** Turns the timelapse recording of the open drawing on or off. */
    fun setTimelapse(enabled: Boolean) {
        val m = meta ?: return
        meta = m.copy(timelapse = enabled)
        onChanged(force = true)
    }

    fun closed() {
        main.removeCallbacks(autosave)
        meta = null
        host.refs.openStore(null)
        host.timelapse.close()
    }

    /** Something changed; [force] also saves when the picture itself did not change (e.g. the paper). */
    fun onChanged(force: Boolean = false) {
        if (meta == null) return
        if (force) forceNext = true
        main.removeCallbacks(autosave)
        main.postDelayed(autosave, AUTOSAVE_DELAY_MS)
    }

    /**
     * Saves now (if anything changed). [onCaptured] runs once the picture has been taken from the
     * canvas; writing the files continues in the background.
     */
    fun save(onCaptured: (() -> Unit)?) {
        main.removeCallbacks(autosave)
        val m = meta
        val b = host.bridge
        if (m == null || b == null) {
            onCaptured?.invoke()
            return
        }
        val force = forceNext
        val paper = host.paper.value.name
        b.captureSave(force) { es ->
            // GL thread: hand the pixels to the writer right away (works while the app closes)
            if (es != null) {
                forceNext = false
                val now = System.currentTimeMillis()
                val nm = (meta?.takeIf { it.id == m.id } ?: m).copy(
                    modified = now,
                    backgroundColor = es.backgroundColor,
                    backgroundVisible = es.backgroundVisible,
                    paper = paper,
                    currentIndex = es.currentIndex,
                    layers = es.layers.map { (id, p) -> p.toMeta(id) },
                )
                if (meta?.id == m.id) meta = nm
                store.save(SaveData(nm, es.changed, es.thumb)) { ok ->
                    if (!ok) main.post { if (meta?.id == nm.id) host.bridge?.saveFailed() }
                }
            }
            if (onCaptured != null) main.post(onCaptured)
        }
    }

    companion object {
        private const val AUTOSAVE_DELAY_MS = 2000L
    }
}
