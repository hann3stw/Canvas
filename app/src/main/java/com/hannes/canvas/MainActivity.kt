package com.hannes.canvas

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.hannes.canvas.input.PenEventHub
import com.hannes.canvas.ui.BrushEditorScreen
import com.hannes.canvas.ui.ButtonTestScreen
import com.hannes.canvas.ui.CanvasScreen
import com.hannes.canvas.ui.GalleryScreen
import com.hannes.canvas.ui.toInitial
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancel
import com.hannes.canvas.ui.SettingsScreen
import com.hannes.canvas.ui.theme.CanvasTheme
import com.hannes.canvas.view.CanvasView

class MainActivity : ComponentActivity() {
    private var canvasView: CanvasView? = null
    private val hub = PenEventHub()
    private lateinit var root: FrameLayout
    private val scope = MainScope()
    private val prefs by lazy { getSharedPreferences("app_state", MODE_PRIVATE) }

    private enum class Screen { GALLERY, CANVAS, SETTINGS, BUTTON_TEST, BRUSH_EDITOR }

    private var screen by mutableStateOf(Screen.GALLERY)
    /** Where "back" from the settings goes. */
    private var settingsReturn = Screen.GALLERY
    private var opening by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as CanvasApp

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val compose = ComposeView(this).apply {
            setContent { CanvasTheme { AppRoot(app) } }
        }
        root = FrameLayout(this)
        root.addView(compose, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        // continue with the drawing that was open
        prefs.getString(KEY_OPEN, null)?.let { openDrawing(it) }
        if (savedInstanceState == null) handleImportIntent(intent)
    }

    /** Default canvas: 1.5x the screen resolution (landscape) so it stays sharp when zoomed in. */
    private fun screenCanvasSize(): Pair<Int, Int> {
        val bounds = windowManager.maximumWindowMetrics.bounds
        return (maxOf(bounds.width(), bounds.height()) * 3) / 2 to (minOf(bounds.width(), bounds.height()) * 3) / 2
    }

    private fun openDrawing(id: String) {
        if (opening || canvasView != null) return
        val app = application as CanvasApp
        opening = true
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { app.drawings.onWriter { app.drawings.load(id) } }
            opening = false
            if (loaded == null) {
                prefs.edit().remove(KEY_OPEN).apply()
                app.controller.showImportant(R.string.gallery_open_failed)
                screen = Screen.GALLERY
                return@launch
            }
            val m = loaded.meta
            val view = CanvasView(this@MainActivity, app.controller, m.width, m.height, loaded.toInitial())
            root.addView(view, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            canvasView = view
            app.controller.session.opened(m)
            prefs.edit().putString(KEY_OPEN, m.id).apply()
            screen = Screen.CANVAS
        }
    }

    /** Saves the drawing, closes the canvas and shows the gallery. */
    private fun closeDrawing() {
        val app = application as CanvasApp
        val view = canvasView ?: run { screen = Screen.GALLERY; return }
        val c = app.controller
        if (c.tool.value == com.hannes.canvas.ui.Tool.TRANSFORM) c.doneTransform()
        c.session.save {
            c.session.closed()
            hub.stylusSink = null
            if (c.bridge === view) c.bridge = null
            view.release()
            root.removeView(view)
            canvasView = null
            prefs.edit().remove(KEY_OPEN).apply()
            app.gallery.refresh()
            screen = Screen.GALLERY
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleImportIntent(intent)
    }

    /** "Open with Canvas" / "Share to Canvas" for Procreate brush files. */
    private fun handleImportIntent(intent: Intent?) {
        val uri: Uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND ->
                if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        } ?: return
        val app = application as CanvasApp
        val name = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: ""
        if (name.endsWith(".canvas", ignoreCase = true)) app.gallery.importArchive(uri)
        else app.controller.importBrushes(this, uri)
        // don't import the same file again after a configuration change
        intent?.action = Intent.ACTION_MAIN
    }

    @Composable
    private fun AppRoot(app: CanvasApp) {
        var editBrushId by rememberSaveable { mutableStateOf("") }
        val galleryBusy by app.gallery.busy.collectAsState()
        val folder by app.gallery.folder.collectAsState()
        // back: from the canvas to the gallery, out of a folder
        androidx.activity.compose.BackHandler(enabled = screen == Screen.CANVAS) { closeDrawing() }
        androidx.activity.compose.BackHandler(enabled = screen == Screen.GALLERY && folder != null) { app.gallery.openFolder(null) }
        val s = screen
        LaunchedEffect(s, canvasView) {
            val v = canvasView
            v?.inputEnabled = s == Screen.CANVAS
            if (s == Screen.CANVAS && v != null) {
                hub.stylusSink = v::observeStylus
                v.redraw()
            } else if (s != Screen.BUTTON_TEST) {
                hub.stylusSink = null
            }
        }
        when (s) {
            Screen.GALLERY -> GalleryScreen(
                app.controller,
                app.gallery,
                screenCanvas = screenCanvasSize(),
                opening = opening,
                onOpen = { openDrawing(it) },
                onOpenSettings = { settingsReturn = Screen.GALLERY; screen = Screen.SETTINGS },
            )
            Screen.CANVAS -> CanvasScreen(
                app.controller,
                onOpenSettings = { settingsReturn = Screen.CANVAS; screen = Screen.SETTINGS },
                onEditBrush = { editBrushId = it; screen = Screen.BRUSH_EDITOR },
                onGallery = { closeDrawing() },
                onExport = { format, target ->
                    app.controller.session.meta?.id?.let { app.gallery.export(listOf(it), format, target) }
                },
                busy = galleryBusy,
            )
            Screen.BRUSH_EDITOR -> BrushEditorScreen(app.brushes, editBrushId, onBack = { screen = Screen.CANVAS })
            Screen.SETTINGS -> SettingsScreen(
                app.settings,
                onBack = { screen = if (canvasView != null) settingsReturn else Screen.GALLERY },
                onOpenButtonTest = { screen = Screen.BUTTON_TEST },
            )
            Screen.BUTTON_TEST -> ButtonTestScreen(hub, app.settings, onBack = { screen = Screen.SETTINGS })
        }
    }

    private fun isStylus(ev: MotionEvent): Boolean {
        if (ev.isFromSource(InputDevice.SOURCE_STYLUS)) return true
        for (i in 0 until ev.pointerCount) {
            val t = ev.getToolType(i)
            if (t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER) return true
        }
        return false
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (isStylus(ev)) hub.stylusSink?.invoke(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (isStylus(ev)) hub.stylusSink?.invoke(ev)
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        hub.keySink?.invoke(event)
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onStop() {
        // the app may be closed in the background: save now
        if (canvasView != null) {
            val c = (application as CanvasApp).controller
            c.session.save(null)
            c.timelapse.pause()
        }
        super.onStop()
    }

    override fun onDestroy() {
        hub.stylusSink = null
        val c = (application as CanvasApp).controller
        canvasView?.let { v ->
            c.session.closed()
            if (c.bridge === v) c.bridge = null
            v.release()
        }
        canvasView = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val KEY_OPEN = "open_drawing"
    }
}
