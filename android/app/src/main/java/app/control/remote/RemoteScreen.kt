package app.control.remote

import android.content.res.Configuration
import android.widget.FrameLayout
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.control.app
import app.control.closeQuietly
import app.control.net.Link
import app.control.net.Media
import app.control.net.OpException
import app.control.net.Status
import app.control.screen.RemoteInput
import app.control.screen.TrackpadView
import app.control.ui.DotSlider
import app.control.ui.Icons
import app.control.ui.Key
import app.control.ui.KeyCatcher
import app.control.ui.KeyRow
import app.control.ui.Matrix
import app.control.ui.MatrixDisplay
import app.control.ui.Mods
import app.control.ui.PageBar
import app.control.ui.RoundButton
import app.control.ui.Tone
import app.control.ui.Type
import app.control.ui.palette
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

private const val KEY_SPACE = 57
private const val KEY_F = 33

fun clockTime(sec: Int): String {
    val s = sec.coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Remote untuk menonton dari jauh: trackpad, keyboard, dan kendali video, tanpa streaming layar. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteScreen(onBack: () -> Unit, onError: (String) -> Unit, volumeKeys: (((Int) -> Unit)?) -> Unit) {
    val p = palette
    val app = LocalContext.current.app
    val conn = app.conn
    val scope = rememberCoroutineScope()
    val link by conn.link.collectAsStateWithLifecycle()
    val online = link == Link.Online
    val mods = remember { Mods() }
    val input = remember { RemoteInput(conn, mods) }
    var keys by remember { mutableStateOf<KeyCatcher?>(null) }
    var media by remember { mutableStateOf<Media?>(null) }
    var readAt by remember { mutableLongStateOf(0L) }
    var second by remember { mutableIntStateOf(0) }
    var volume by remember { mutableIntStateOf(0) }
    var muted by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf<Int?>(null) }
    var seekTo by remember { mutableStateOf<Int?>(null) }
    var visit by remember { mutableIntStateOf(0) }
    val levels = remember { Channel<Int>(Channel.CONFLATED) }
    val typing = WindowInsets.isImeVisible

    fun took(m: Media?) { media = m; readAt = System.nanoTime(); second = m?.position ?: 0 }
    fun media(what: String, value: Int = 0) = scope.launch {
        try { took(conn.get("media") { put("do", what); put("value", value) }) } catch (e: OpException) { onError(e.message!!) }
    }
    fun toggle() { if (media != null) media("toggle") else input.code(KEY_SPACE) }
    fun skip(by: Int) { if (media?.seek == true) media("by", by) else input.key(if (by < 0) Key.Left else Key.Right) }
    fun loud(v: Int) { volume = v; muted = false; level = v; levels.trySend(v) }

    // Input di laptop hanya hidup selama halaman ini terlihat
    LifecycleStartEffect(Unit) {
        visit++
        volumeKeys { step -> loud((volume + step * 4).coerceIn(0, 100)) }
        onStopOrDispose { volumeKeys(null); app.closeQuietly("screen.stop") }
    }
    LaunchedEffect(link, visit) { if (online && visit > 0) try { conn.call("remote.start") } catch (e: OpException) { onError(e.message!!) } }
    LaunchedEffect(Unit) { conn.frames.collect { if (it.t == "screen" && it.state == "taken") onError("Laptop sedang dikontrol dari perangkat lain") } }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(link) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (link == Link.Online) {
                runCatching { took(conn.get("media")) }
                runCatching { conn.get<Status>("status").let { if (level == null) { volume = it.volume; muted = it.muted } } }
                delay(4000)
            }
        }
    }
    LaunchedEffect(media, readAt) { // detik berjalan sendiri di antara pembacaan
        val m = media ?: return@LaunchedEffect
        while (m.playing) { delay(1000); second = m.position + ((System.nanoTime() - readAt) / 1_000_000_000).toInt() }
    }
    LaunchedEffect(Unit) { for (v in levels) runCatching { conn.call("action") { put("name", "volume"); put("arg", v) } } }
    LaunchedEffect(level) { if (level != null) { delay(1200); level = null } }

    // Layar HP tetap hidup tapi meredup sendiri, supaya tidak silau saat menonton di kamar gelap
    var touched by remember { mutableIntStateOf(0) }
    val window = LocalActivity.current?.window
    fun bright(v: Float) { window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = v } } }
    val root = LocalView.current
    DisposableEffect(Unit) { root.keepScreenOn = true; onDispose { root.keepScreenOn = false; bright(-1f) } }
    LaunchedEffect(touched, typing, level) { bright(-1f); if (!typing) { delay(12_000); bright(.01f) } }

    val m = media
    val display: @Composable (Modifier) -> Unit = { mod ->
        val seek = seekTo
        val frame = when {
            level != null -> Matrix.level(if (volume == 0) "muted" else "volume", volume)
            !online -> Matrix.text("offline", Tone.Dim)
            m == null -> Matrix.text("remote")
            seek != null -> Matrix.text(clockTime(seek * m.length / 100), Tone.Accent)
            else -> Matrix.text(clockTime(if (m.length > 0) second.coerceAtMost(m.length) else second), if (m.playing) Tone.Text else Tone.Dim)
        }
        Column(mod) {
            MatrixDisplay(frame, 6.dp, dim = if (level == null) p.faint else p.track, align = 0f)
            Text(m?.title?.ifBlank { "Tanpa judul" } ?: "Belum ada video yang diputar di laptop", Modifier.padding(top = 12.dp), style = Type.head, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (m != null) Text(
                listOf(m.artist, if (m.length > 0) "dari ${clockTime(m.length)}" else "").filter { it.isNotBlank() }.joinToString(", "),
                style = Type.small, color = p.faint, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (m != null && m.seek && m.length > 0) DotSlider(
                (second * 100L / m.length).toInt().coerceIn(0, 100), "Posisi video", { seekTo = it }, rows = 1,
                onDrag = { v -> if (v == null) { seekTo?.let { media("to", it * m.length / 100) }; seekTo = null } },
            )
        }
    }
    val pad: @Composable (Modifier) -> Unit = { mod ->
        AndroidView(
            factory = { ctx ->
                FrameLayout(ctx).apply {
                    addView(TrackpadView(ctx, input), FrameLayout.LayoutParams(-1, -1))
                    addView(KeyCatcher(ctx, input::text, input::key).also { keys = it }, FrameLayout.LayoutParams(1, 1))
                }
            },
            modifier = mod, update = { (it.getChildAt(0) as TrackpadView).colors(p.track.toArgb(), p.accent.toArgb()) }, onRelease = { keys?.hide() },
        )
    }
    val controls: @Composable (Modifier) -> Unit = { mod ->
        Column(mod) {
            DotSlider(volume, "Suara laptop", { if (online) loud(it) }, rows = 3, dimmed = muted)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                RoundButton(Icons.keyboard, "Keyboard", { keys?.toggle() }, Modifier.size(56.dp), enabled = online, bg = p.tile)
                RoundButton(Icons.back10, "Mundur 10 detik", { skip(-10) }, Modifier.size(56.dp), enabled = online, bg = p.tile)
                RoundButton(if (m?.playing == true) Icons.pause else Icons.play, if (m?.playing == true) "Jeda" else "Putar", ::toggle, Modifier.size(72.dp), strong = true, enabled = online)
                RoundButton(Icons.skip10, "Maju 10 detik", { skip(10) }, Modifier.size(56.dp), enabled = online, bg = p.tile)
                RoundButton(Icons.full, "Layar penuh", { input.code(KEY_F) }, Modifier.size(56.dp), enabled = online, bg = p.tile)
            }
        }
    }

    val watchTouch = Modifier.pointerInput(Unit) { awaitEachGesture { awaitFirstDown(false, PointerEventPass.Initial); touched++ } }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    if (landscape) Row(Modifier.fillMaxSize().then(watchTouch)) {
        pad(Modifier.weight(1f).fillMaxHeight())
        if (!typing) Column(Modifier.width(340.dp).fillMaxHeight().padding(horizontal = 16.dp), Arrangement.SpaceBetween) {
            PageBar("Remote", onBack, if (online) null else "Tidak terhubung", warn = true)
            display(Modifier)
            controls(Modifier)
        }
    } else Column(Modifier.fillMaxSize().then(watchTouch)) {
        PageBar("Remote", onBack, if (online) null else "Terputus, menyambung lagi", warn = true)
        if (!typing) display(Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 8.dp))
        pad(Modifier.weight(1f).fillMaxWidth())
        if (typing) KeyRow(mods, input::key, withMeta = true) else controls(Modifier.padding(horizontal = 24.dp))
    }
}
