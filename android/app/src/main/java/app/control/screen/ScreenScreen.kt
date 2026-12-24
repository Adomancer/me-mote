package app.control.screen

import android.content.res.Configuration
import android.view.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.control.app
import app.control.closeQuietly
import app.control.home.appName
import app.control.net.Connection
import app.control.net.Link
import app.control.net.OpException
import app.control.net.Size
import app.control.net.Win
import app.control.ui.Choice
import app.control.ui.Icons
import app.control.ui.Key
import app.control.ui.KeyCap
import app.control.ui.KeyCatcher
import app.control.ui.KeyRow
import app.control.ui.Mods
import app.control.ui.LocalSheet
import app.control.ui.PageBar
import app.control.ui.Pill
import app.control.ui.RoundButton
import app.control.ui.SheetTitle
import app.control.ui.Type
import app.control.ui.Working
import app.control.ui.linuxCode
import app.control.ui.palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class RemoteInput(private val conn: Connection, private val mods: Mods) : Pointer {
    override fun click(x: Float, y: Float, button: String) = conn.input { put("t", "click"); put("x", x); put("y", y); put("b", button) }
    override fun clickHere(button: String) = conn.input { put("t", "click"); put("b", button) }
    override fun move(x: Float, y: Float) = conn.input { put("t", "abs"); put("x", x); put("y", y) }
    override fun moveBy(dx: Float, dy: Float) = conn.input { put("t", "rel"); put("x", dx); put("y", dy) }
    override fun button(down: Boolean) = conn.input { put("t", "btn"); put("b", "left"); put("down", down) }
    override fun wheel(x: Float, y: Float) = conn.input { put("t", "wheel"); put("x", x); put("y", y) }

    private fun keys(code: Int) {
        val all = mods.codes() + code
        conn.input { put("t", "keys"); putJsonArray("codes") { all.forEach { add(JsonPrimitive(it)) } } }
        mods.clear()
    }

    fun key(k: Key) = keys(k.code)
    fun code(c: Int) = keys(c)
    fun text(s: String) {
        val code = if (mods.any && s.length == 1) linuxCode(s[0]) else null
        if (code != null) keys(code) else conn.input { put("t", "text"); put("s", s) }
    }
}

@Composable
fun ScreenScreen(onBack: () -> Unit, onError: (String) -> Unit) {
    val p = palette
    val sheet = LocalSheet.current
    val app = LocalContext.current.app
    val conn = app.conn
    val link by conn.link.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val mods = remember { Mods() }
    val input = remember { RemoteInput(conn, mods) }
    var surface by remember { mutableStateOf<Surface?>(null) }
    var view by remember { mutableStateOf<RemoteView?>(null) }
    var keys by remember { mutableStateOf<KeyCatcher?>(null) }
    var hd by remember { mutableStateOf(app.prefs.getBoolean("hd", false)) }
    var trackpad by remember { mutableStateOf(app.prefs.getBoolean("trackpad", false)) }
    var windows by remember { mutableStateOf<List<Win>>(emptyList()) }
    var ready by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    val root = LocalView.current
    DisposableEffect(Unit) {
        root.keepScreenOn = true
        onDispose { root.keepScreenOn = false }
    }
    // App ditinggal: hentikan tangkapan di laptop. Recomposition ikut berhenti, jadi harus lewat lifecycle.
    val left = remember { booleanArrayOf(false) }
    LifecycleStartEffect(Unit) {
        if (left[0]) attempt++
        onStopOrDispose { left[0] = true; app.closeQuietly("screen.stop") }
    }

    DisposableEffect(surface, link, hd, attempt) {
        val s = surface
        if (s == null || link != Link.Online || stopped != null) return@DisposableEffect onDispose {}
        ready = false
        val decoder = runCatching { Decoder(s) { w, h -> view?.post { view?.videoSize(w, h); ready = true } } }
            .getOrElse { onError("Dekoder video gagal: ${it.message}"); return@DisposableEffect onDispose {} }
        conn.onVideo = { key, _, data -> decoder.feed(key, data) }
        val job = scope.launch {
            try {
                val size = conn.get<Size>("screen.start") { put("quality", if (hd) "hd" else "hemat") }
                view?.videoSize(size.width, size.height)
            } catch (e: OpException) { stopped = e.message }
        }
        onDispose {
            job.cancel()
            conn.onVideo = null
            decoder.release()
        }
    }
    LaunchedEffect(Unit) {
        conn.frames.collect { f ->
            if (f.t == "screen") stopped = if (f.state == "taken") "Layar dibuka dari perangkat lain" else f.message ?: "Layar berhenti"
        }
    }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(link) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (link == Link.Online) {
                runCatching { windows = conn.get("windows") }
                delay(4000)
            }
        }
    }

    fun focus(w: Win) { sheet.hide(); scope.launch {
        try { conn.call("focus") { put("address", w.address) }; windows = conn.get("windows") } catch (e: OpException) { onError(e.message!!) }
    } }
    fun pickWindow() { sheet.content = {
        SheetTitle(if (windows.isEmpty()) "Tidak ada jendela terbuka" else "Pindah ke jendela")
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
            for (w in windows) Choice(appName(w), w.focused, w.title.ifBlank { null }) { focus(w) }
        }
    } }

    // Susunannya sama di dua orientasi supaya aliran video tidak dimulai ulang saat HP diputar
    var bar by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(if (landscape) Color.Black else p.bg)) {
        Column(Modifier.fillMaxSize()) {
            if (!landscape) PageBar(windows.firstOrNull { it.focused }?.let { appName(it) } ?: "Layar", onBack, if (link == Link.Online) null else "Terputus, menyambung lagi", warn = true) {
                Text(if (hd) "Tajam" else "Hemat", Modifier.clickable(onClickLabel = "Ganti kualitas", role = Role.Button) { hd = !hd; app.prefs.edit { putBoolean("hd", hd) } }.padding(14.dp), style = Type.label, color = if (hd) p.accent else p.dim)
                Text("Jendela", Modifier.clickable(role = Role.Button) { pickWindow() }.padding(14.dp), style = Type.label, color = p.dim)
            }
            Box((if (landscape) Modifier.weight(1f) else Modifier.aspectRatio(16f / 9)).fillMaxWidth().background(Color.Black).clipToBounds(), contentAlignment = Alignment.Center) {
                AndroidView(
                    factory = { ctx ->
                        RemoteView(ctx, input) { surface = it }.also { v ->
                            view = v
                            val k = KeyCatcher(ctx, input::text, input::key)
                            v.addView(k, android.widget.FrameLayout.LayoutParams(1, 1))
                            keys = k
                        }
                    },
                    update = { it.gestures.trackpad = landscape && trackpad },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { keys?.hide() },
                )
                val why = stopped
                if (why != null) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(why, color = Color.White)
                    Pill("Coba lagi", { stopped = null; attempt++ }, strong = true)
                } else if (!ready) Working(color = Color.White)
            }
            if (!landscape) Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView({ TrackpadView(it, input) }, Modifier.fillMaxSize(), update = { it.colors(p.track.toArgb(), p.accent.toArgb()) })
            }
            if (!landscape || bar) KeyRow(mods, input::key, Modifier.background(p.bg), withMeta = true) {
                KeyCap("Keyboard") { keys?.toggle() }
                if (landscape) KeyCap("Trackpad", trackpad) { trackpad = !trackpad; app.prefs.edit { putBoolean("trackpad", trackpad) } }
                if (landscape) KeyCap("Jendela") { pickWindow() }
            }
        }
        if (landscape) RoundButton(if (bar) Icons.bad else Icons.keyboard, if (bar) "Sembunyikan tombol" else "Tampilkan tombol", { bar = !bar; if (!bar) keys?.hide() }, Modifier.align(Alignment.TopEnd).padding(8.dp), bg = p.tile.copy(alpha = .85f))
    }
}
