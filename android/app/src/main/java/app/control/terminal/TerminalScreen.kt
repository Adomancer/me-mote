package app.control.terminal

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.control.app
import app.control.closeQuietly
import app.control.net.Connection
import app.control.net.Link
import app.control.net.OpException
import app.control.ui.Key
import app.control.ui.KeyCap
import app.control.ui.KeyCatcher
import app.control.ui.KeyRow
import app.control.ui.Mods
import app.control.ui.PageBar
import app.control.ui.Palette
import app.control.ui.palette
import app.control.ui.terminalText
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.put

/** xterm.js untuk tampilan; ketikan dan scroll ditangani native karena keyboard Android bermasalah di WebView. */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor", "ClickableViewAccessibility")
class TerminalView(context: Context, private val conn: Connection, private val mods: Mods, private val onSize: (Int, Int) -> Unit) : FrameLayout(context) {
    private val main = Handler(Looper.getMainLooper())
    private val web = WebView(context)
    val keys = KeyCatcher(context, ::text, ::key)
    private val buffer = ByteArrayOutputStream()
    private var flushing = false
    private var font = 13f
    private var rows = 24

    init {
        web.settings.javaScriptEnabled = true
        web.settings.allowContentAccess = false
        web.isFocusable = false
        web.setBackgroundColor(0xFF0A0D10.toInt())
        web.addJavascriptInterface(object {
            @JavascriptInterface fun ready(cols: Int, rows: Int) { main.post { js?.let { web.evaluateJavascript(it, null) }; size(cols, rows) } }
            @JavascriptInterface fun resized(cols: Int, rows: Int) { main.post { size(cols, rows) } }
            @JavascriptInterface fun reply(s: String) { conn.terminal(s.encodeToByteArray()) }
        }, "Host")
        addView(web, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(keys, LayoutParams(1, 1))
        web.loadUrl("file:///android_asset/term/index.html")
    }

    private fun size(c: Int, r: Int) { rows = r; onSize(c, r) }

    /** Gabungkan output per ~16 ms supaya WebView tidak dibanjiri panggilan kecil. */
    fun feed(d: ByteArray) {
        synchronized(buffer) {
            buffer.write(d)
            if (flushing) return
            flushing = true
        }
        main.postDelayed({
            val b64 = synchronized(buffer) {
                flushing = false
                Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP).also { buffer.reset() }
            }
            web.evaluateJavascript("feed('$b64')", null)
        }, 16)
    }

    private var js: String? = null
    fun theme(p: Palette) {
        fun h(c: androidx.compose.ui.graphics.Color) = "#%06x".format(c.toArgb() and 0xFFFFFF)
        setBackgroundColor(p.low.toArgb())
        web.setBackgroundColor(p.low.toArgb())
        js = "theme('${h(p.low)}','${h(p.text)}','${h(p.accent)}','${h(p.track)}')".also { web.evaluateJavascript(it, null) }
    }

    fun clear() = web.evaluateJavascript("clearAll()", null)

    private fun text(s: String) {
        conn.terminal(terminalText(s, mods.ctrl, mods.alt).encodeToByteArray())
        mods.clear()
    }

    fun key(k: Key) {
        val seq = if (k == Key.Tab && mods.shift) "\u001b[Z" else k.seq
        conn.terminal(((if (mods.alt) "\u001b" else "") + seq).encodeToByteArray())
        mods.clear()
    }

    fun paste() {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
        if (clip.itemCount == 0) return
        val s = clip.getItemAt(0).coerceToText(context).toString().replace("\u001b", "").replace('\n', '\r')
        conn.terminal("\u001b[200~$s\u001b[201~".encodeToByteArray())
    }

    private var scrolled = 0f
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { scrolled = 0f; return true }
        override fun onSingleTapUp(e: MotionEvent): Boolean { keys.toggle(); return true }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e2.pointerCount > 1) return true
            scrolled += dy
            val line = height.toFloat() / rows.coerceAtLeast(1) * 2
            while (kotlin.math.abs(scrolled) >= line) {
                val down = scrolled > 0
                // Roda mouse SGR; tmux meneruskannya ke riwayat atau ke app seperti htop
                conn.terminal("\u001b[<${if (down) 65 else 64};1;1M".encodeToByteArray())
                scrolled += if (down) -line else line
            }
            return true
        }
    })
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            font = (font * d.scaleFactor).coerceIn(7f, 28f)
            return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) = web.evaluateJavascript("font(${font.toInt()})", null)
    })

    override fun onInterceptTouchEvent(ev: MotionEvent) = true
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        pinch.onTouchEvent(ev)
        gestures.onTouchEvent(ev)
        return true
    }

    fun destroy() { keys.hide(); web.destroy() }
}

@Composable
fun TerminalScreen(onBack: () -> Unit, onError: (String) -> Unit) {
    val p = palette
    val app = LocalContext.current.app
    val conn = app.conn
    val link by conn.link.collectAsStateWithLifecycle()
    val mods = remember { Mods() }
    var size by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var view by remember { mutableStateOf<TerminalView?>(null) }
    var opened by remember { mutableStateOf(false) }

    // App ditinggal: lepas tampilan tmux-nya saja, sesinya tetap hidup dan dibuka lagi saat kembali
    var visit by remember { mutableIntStateOf(0) }
    LifecycleStartEffect(Unit) {
        visit++
        onStopOrDispose { app.closeQuietly("term.close") }
    }

    LaunchedEffect(link, size != null, visit) {
        opened = false
        val (c, r) = size ?: return@LaunchedEffect
        if (link != Link.Online) return@LaunchedEffect
        view?.clear()
        try {
            conn.call("term.open") { put("cols", c); put("rows", r) }
            opened = true
        } catch (e: OpException) { onError(e.message!!) }
    }
    LaunchedEffect(size, opened) {
        val (c, r) = size ?: return@LaunchedEffect
        if (opened) runCatching { conn.call("term.resize") { put("cols", c); put("rows", r) } }
    }

    LaunchedEffect(p, view) { view?.theme(p) }

    Column(Modifier.fillMaxSize()) {
        PageBar("Terminal", onBack, if (link == Link.Online) null else "Terputus, menyambung lagi", warn = true)
        AndroidView(
            factory = { ctx ->
                TerminalView(ctx, conn, mods) { c, r -> size = c to r }.also { v -> view = v; conn.onTerminal = v::feed }
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            onRelease = {
                conn.onTerminal = null
                it.destroy()
            },
        )
        KeyRow(mods, { view?.key(it) }) {
            KeyCap("Tempel") { view?.paste() }
        }
    }
}
