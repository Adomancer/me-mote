package app.control.nonton

import android.content.pm.ActivityInfo
import android.widget.FrameLayout
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.control.app
import app.control.home.appName
import app.control.laptop.Toggle
import app.control.net.Link
import app.control.net.OpException
import app.control.net.Site
import app.control.net.Win
import app.control.remote.KEY_F
import app.control.remote.KEY_SPACE
import app.control.remote.clockTime
import app.control.screen.RemoteInput
import app.control.screen.RemoteView
import app.control.ui.Big
import app.control.ui.Choice
import app.control.ui.DotSlider
import app.control.ui.Field
import app.control.ui.Icons
import app.control.ui.Key
import app.control.ui.KeyCap
import app.control.ui.KeyCatcher
import app.control.ui.KeyRow
import app.control.ui.LocalSheet
import app.control.ui.Mods
import app.control.ui.PageBar
import app.control.ui.Pill
import app.control.ui.RoundButton
import app.control.ui.SheetTitle
import app.control.ui.Type
import app.control.ui.Working
import app.control.ui.palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

private val Turns = listOf(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)

/** Menonton video laptop di HP: gambar memenuhi layar, kontrol muncul saat disentuh. */
@Composable
fun NontonScreen(onBack: () -> Unit, onError: (String) -> Unit, volumeKeys: (((Int) -> Unit)?) -> Unit) {
    val p = palette
    val app = LocalContext.current.app
    val conn = app.conn
    val player = app.player
    val play = player.playback
    val sheet = LocalSheet.current
    val scope = rememberCoroutineScope()
    val link by conn.link.collectAsStateWithLifecycle()
    val mods = remember { Mods() }
    val input = remember { RemoteInput(conn, mods) }
    var keys by remember { mutableStateOf<KeyCatcher?>(null) }
    var touch by remember { mutableStateOf(false) } // sentuhan menjadi klik di laptop
    var shown by remember { mutableStateOf(true) }
    var touched by remember { mutableIntStateOf(0) }
    var seekTo by remember { mutableStateOf<Int?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var turn by remember { mutableIntStateOf(app.prefs.getInt("nonton.turn", 0).coerceIn(Turns.indices)) }

    LaunchedEffect(Unit) { if (!player.active) player.start() }
    LifecycleStartEffect(Unit) { player.visible(true); onStopOrDispose { player.visible(false) } }
    LaunchedEffect(player.notice) { player.notice?.let { onError(it); player.notice = null } }

    // Putaran dikunci supaya gambar tidak ikut berputar saat tiduran miring
    val activity = LocalActivity.current
    LaunchedEffect(turn) { activity?.requestedOrientation = Turns[turn] }
    val root = LocalView.current
    DisposableEffect(Unit) {
        root.keepScreenOn = true
        onDispose { root.keepScreenOn = false; volumeKeys(null); activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    LaunchedEffect(player.out) { volumeKeys(if (player.out == Out.Laptop) play::louder else null) }

    val m = play.media
    LaunchedEffect(shown, touched, m?.playing, seekTo, sheet.content) {
        if (shown && seekTo == null && sheet.content == null && m?.playing == true) { delay(3000); shown = false }
    }
    LaunchedEffect(hint) { if (hint != null) { delay(700); hint = null } }

    fun toggle() { if (play.media != null) play.send("toggle") else input.code(KEY_SPACE) }
    fun skip(by: Int) {
        if (play.media?.seek == true) play.send("by", by) else input.key(if (by < 0) Key.Left else Key.Right)
        hint = if (by < 0) "$by detik" else "+$by detik"
    }
    fun open(what: suspend () -> Unit) {
        sheet.hide()
        touch = true
        scope.launch { try { what() } catch (e: OpException) { onError(e.message!!) } }
    }
    fun places() { scope.launch {
        val sites = try { conn.get<List<Site>>("sites") } catch (e: OpException) { onError(e.message!!); return@launch }
        val windows = runCatching { conn.get<List<Win>>("windows") }.getOrDefault(emptyList())
        fun site(what: String) = open { conn.call("action") { put("name", "site"); put("arg", what) } }
        sheet.content = {
            var address by remember { mutableStateOf("") }
            SheetTitle("Buka di laptop")
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).clip(Big).background(p.tile).padding(horizontal = 18.dp, vertical = 12.dp)) { Field(address, { address = it }, "Alamat situs", maxLines = 1) }
                    Pill("Buka", { site(address) }, enabled = address.isNotBlank(), strong = true)
                }
                for (s in sites) Choice(s.name) { site(s.name) }
                if (windows.isNotEmpty()) Text("Sudah terbuka", Modifier.padding(horizontal = 24.dp, vertical = 10.dp), style = Type.small, color = p.faint)
                for (w in windows) Choice(appName(w), w.focused, w.title.ifBlank { null }) { open { conn.call("focus") { put("address", w.address) } } }
            }
        }
    } }
    fun settings() { sheet.content = {
        SheetTitle("Atur Nonton")
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
            Text("Suara keluar di", Modifier.padding(horizontal = 24.dp), style = Type.small, color = p.faint)
            Choice("HP", player.out == Out.Phone, "Laptop dibisukan") { player.choose(out = Out.Phone) }
            Choice("Dua-duanya", player.out == Out.Both, "HP sedikit terlambat, jadi bisa terdengar gema") { player.choose(out = Out.Both) }
            Choice("Laptop", player.out == Out.Laptop, "Tombol volume HP mengatur suara laptop") { player.choose(out = Out.Laptop) }
            if (player.out != Out.Phone) DotSlider(play.volume, "Suara laptop", { play.loud(it) }, Modifier.padding(horizontal = 24.dp), rows = 3)
            Text("Gambar", Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp), style = Type.small, color = p.faint)
            Choice("Tajam", player.film, "Sampai 4,3 GB per jam") { player.quality(true) }
            Choice("Hemat", !player.film, "Sampai 1,6 GB per jam") { player.quality(false) }
            Column(Modifier.padding(horizontal = 24.dp)) {
                Toggle("Gelapkan layar laptop", "Kembali seperti semula setelah selesai", player.dim, true) { player.choose(dim = it) }
                Toggle("Suara tetap jalan", "Saat layar HP mati atau app ditinggal", player.keep, true) { player.background(it) }
            }
        }
    } }

    val watchTouch = Modifier.pointerInput(Unit) { awaitEachGesture { awaitFirstDown(false, PointerEventPass.Initial); touched++ } }
    val solid = p.bg.copy(alpha = .9f)
    Box(Modifier.fillMaxSize().background(Color.Black).then(watchTouch)) {
        Column(Modifier.fillMaxSize()) {
            AndroidView(
                factory = { ctx ->
                    RemoteView(ctx, input) { player.surface(it) }.also { v ->
                        player.ratio = v::videoSize
                        v.addView(KeyCatcher(ctx, input::text, input::key).also { keys = it }, FrameLayout.LayoutParams(1, 1))
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                onRelease = { keys?.hide(); player.ratio = null; player.surface(null) },
            )
            if (touch) KeyRow(mods, input::key, Modifier.background(p.bg), withMeta = true) {
                KeyCap("Selesai", true) { touch = false; keys?.hide(); shown = true }
                KeyCap("Keyboard") { keys?.toggle() }
                KeyCap("Buka") { places() }
            }
        }
        if (!touch) Box(
            Modifier.fillMaxSize().semantics { contentDescription = "Video"; onClick("Tampilkan kontrol") { shown = !shown; true } }.pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { at -> when { at.x < size.width / 3f -> skip(-10); at.x > size.width * 2 / 3f -> skip(10); else -> toggle() } },
                    onTap = { shown = !shown },
                )
            },
        )

        val why = player.problem
        if (why != null) Column(Modifier.align(Alignment.Center).padding(32.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Text(why, color = Color.White, textAlign = TextAlign.Center)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Pill("Kembali", onBack); Pill("Coba lagi", { player.start() }, strong = true) }
        } else if (link != Link.Online || !player.ready) Column(Modifier.align(Alignment.Center), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Working(color = Color.White)
            if (link != Link.Online) Text("Terputus, menyambung lagi", color = Color.White, style = Type.small)
        }
        hint?.let { Text(it, Modifier.align(Alignment.Center).clip(Big).background(solid).padding(horizontal = 20.dp, vertical = 12.dp), style = Type.head) }

        AnimatedVisibility(shown && !touch && why == null, Modifier.fillMaxSize(), enter = fadeIn(tween(140)), exit = fadeOut(tween(200))) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout).padding(12.dp)) {
                Box(Modifier.align(Alignment.TopCenter).clip(Big).background(solid)) {
                    PageBar(m?.title?.ifBlank { null } ?: "Nonton", onBack, m?.artist?.ifBlank { null } ?: if (m == null) "Belum ada video yang diputar di laptop" else null) {
                        Pill("Buka", ::places, bg = Color.Transparent)
                        Pill("Atur", ::settings, bg = Color.Transparent)
                    }
                }
                if (player.ready && hint == null) Row(Modifier.align(Alignment.Center), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
                    RoundButton(Icons.back10, "Mundur 10 detik", { skip(-10) }, Modifier.size(56.dp), bg = solid)
                    RoundButton(if (m?.playing == true) Icons.pause else Icons.play, if (m?.playing == true) "Jeda" else "Putar", ::toggle, Modifier.size(72.dp), strong = true)
                    RoundButton(Icons.skip10, "Maju 10 detik", { skip(10) }, Modifier.size(56.dp), bg = solid)
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().clip(Big).background(solid).padding(horizontal = 16.dp, vertical = 4.dp)) {
                    if (m != null && m.seek && m.length > 0) DotSlider(
                        (play.second * 100L / m.length).toInt().coerceIn(0, 100), "Posisi video", { seekTo = it }, rows = 1,
                        onDrag = { v -> if (v == null) { seekTo?.let { play.send("to", it * m.length / 100) }; seekTo = null } },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val at = seekTo?.let { it * (m?.length ?: 0) / 100 } ?: play.second
                        Text(
                            if (m == null) "" else if (m.length > 0) "${clockTime(at.coerceAtMost(m.length))} / ${clockTime(m.length)}" else clockTime(at),
                            Modifier.weight(1f), style = Type.small, color = p.dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Pill("Sentuh", { touch = true }, bg = Color.Transparent)
                        RoundButton(Icons.turn, "Putar layar HP", { turn = (turn + 1) % Turns.size; app.prefs.edit { putInt("nonton.turn", turn) } })
                        RoundButton(Icons.full, "Layar penuh di laptop", { input.code(KEY_F) })
                    }
                }
            }
        }
    }
}
