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
import com.hannes.canvas.ui.SettingsScreen
import com.hannes.canvas.ui.theme.CanvasTheme
import com.hannes.canvas.view.CanvasView

class MainActivity : ComponentActivity() {
    private lateinit var canvasView: CanvasView
    private val hub = PenEventHub()

    private enum class Screen { CANVAS, SETTINGS, BUTTON_TEST, BRUSH_EDITOR }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as CanvasApp

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        // Default canvas: 1.5x the screen resolution (landscape) so it stays sharp when zoomed in.
        val bounds = windowManager.maximumWindowMetrics.bounds
        val docW = (maxOf(bounds.width(), bounds.height()) * 3) / 2
        val docH = (minOf(bounds.width(), bounds.height()) * 3) / 2
        canvasView = CanvasView(this, app.controller, docW, docH)

        val compose = ComposeView(this).apply {
            setContent { CanvasTheme { AppRoot(app) } }
        }
        val root = FrameLayout(this)
        root.addView(canvasView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(compose, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        if (savedInstanceState == null) handleImportIntent(intent)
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
        (application as CanvasApp).controller.importBrushes(this, uri)
        // don't import the same file again after a configuration change
        intent?.action = Intent.ACTION_MAIN
    }

    @Composable
    private fun AppRoot(app: CanvasApp) {
        var screen by rememberSaveable { mutableStateOf(Screen.CANVAS) }
        var editBrushId by rememberSaveable { mutableStateOf("") }
        LaunchedEffect(screen) {
            canvasView.inputEnabled = screen == Screen.CANVAS
            if (screen == Screen.CANVAS) {
                hub.stylusSink = canvasView::observeStylus
                canvasView.redraw()
            } else if (screen != Screen.BUTTON_TEST) {
                hub.stylusSink = null
            }
        }
        when (screen) {
            Screen.CANVAS -> CanvasScreen(
                app.controller,
                onOpenSettings = { screen = Screen.SETTINGS },
                onEditBrush = { editBrushId = it; screen = Screen.BRUSH_EDITOR },
            )
            Screen.BRUSH_EDITOR -> BrushEditorScreen(app.brushes, editBrushId, onBack = { screen = Screen.CANVAS })
            Screen.SETTINGS -> SettingsScreen(
                app.settings,
                onBack = { screen = Screen.CANVAS },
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

    override fun onDestroy() {
        hub.stylusSink = null
        canvasView.release()
        super.onDestroy()
    }
}
