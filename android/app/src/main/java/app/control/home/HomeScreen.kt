package app.control.home

import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import app.control.ui.Choice
import app.control.ui.DotSlider
import kotlinx.coroutines.channels.Channel
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.control.Page
import app.control.app
import app.control.net.Link
import app.control.net.OpException
import app.control.net.Shot
import app.control.net.Status
import app.control.net.Win
import app.control.ui.Big
import app.control.ui.Flare
import app.control.ui.Flared
import app.control.ui.Icons
import app.control.ui.Matrix
import app.control.ui.MatrixDisplay
import app.control.ui.Tone
import app.control.ui.Type
import app.control.ui.palette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put

private val locale = Locale.forLanguageTag("id")

/** Teks di atas wallpaper selalu terang; wallpapernya yang digelapkan. */
private val OnWall = Color(0xFFF4F2EF)

@Composable
fun HomeScreen(go: (Page) -> Unit, onError: (String) -> Unit) {
    val app = LocalContext.current.app
    val conn = app.conn
    val p = palette
    val link by conn.link.collectAsStateWithLifecycle()
    val live by conn.live.collectAsStateWithLifecycle()
    val features by conn.features.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    var status by remember { mutableStateOf<Status?>(null) }
    var windows by remember { mutableStateOf<List<Win>>(emptyList()) }
    val levels = remember { Channel<Int>(Channel.CONFLATED) }
    var shot by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(link) {
        if (link != Link.Online) { status = null; return@LaunchedEffect }
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var shotId = ""
            while (true) {
                runCatching { status = conn.get("status") }
                runCatching {
                    val got: Shot = conn.get("shot") { put("have", shotId) }
                    if (got.image != null) shot = withContext(Dispatchers.Default) {
                        val b = Base64.decode(got.image, Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap()
                    }
                    shotId = got.id
                }
                runCatching { windows = conn.get("windows") }
                delay(5000)
            }
        }
    }
    LaunchedEffect(Unit) {
        for (v in levels) runCatching {
            conn.call("action") { put("name", "volume"); put("arg", v) }
            status = conn.get("status")
        }
    }
    fun act(name: String, on: Boolean? = null) = scope.launch {
        try { conn.call("action") { put("name", name); if (on != null) put("arg", on) }; status = conn.get("status") } catch (e: OpException) { onError(e.message!!) }
    }
    fun run(block: suspend () -> Unit) = scope.launch { try { block() } catch (e: OpException) { onError(e.message!!) } }

    Column(Modifier.fillMaxSize().background(p.bg)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val density = LocalDensity.current
            var panel by remember { mutableStateOf(430.dp) }
            val sky = maxOf(270.dp, maxHeight - panel + Flare)
            val scroll = rememberScrollState()
            Box(Modifier.fillMaxWidth().height(sky).graphicsLayer { translationY = -scroll.value * .35f }) {
                Box(Modifier.fillMaxSize().background(p.tile))
                app.look.wallpaper?.let {
                    Image(it, null, Modifier.fillMaxSize().drawWithContent { drawContent(); drawRect(Color.Black, alpha = app.look.scrim) }, contentScale = ContentScale.Crop)
                }
            }
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                Column(Modifier.fillMaxWidth().height(sky - Flare).statusBarsPadding().padding(horizontal = 32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                    Clock(live.sumOf { it.pending }, app.look.wallpaper == null)
                    val ink = if (app.look.wallpaper == null) p.text else OnWall
                    Text(remember(rememberMinute()) { SimpleDateFormat("EEEE, d MMMM", locale).format(Date()) }, Modifier.padding(top = 18.dp), style = Type.head, color = ink)
                    Text(stateLine(conn.server?.name.orEmpty(), link, status), Modifier.padding(top = 2.dp), style = Type.small, color = ink.copy(alpha = .8f), textAlign = TextAlign.Center)
                }
                Column(
                    Modifier.fillMaxWidth().onSizeChanged { panel = with(density) { it.height.toDp() } }.clip(Flared(Flare)).background(p.bg)
                        .padding(top = Flare + 8.dp, bottom = 12.dp),
                ) {
                    val online = link == Link.Online
                    val st = status
                    val asking = live.sumOf { it.pending }
                    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clickable(role = Role.Button) { go(Page.Screen) }.clip(Big).background(p.tile).padding(6.dp)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedShot).background(p.low)) {
                            // Belum ada cuplikan: desktop kosong laptop, yaitu wallpaper-nya sendiri
                            val s = shot ?: app.look.wallpaper
                            if (s != null) Image(s, null, Modifier.fillMaxSize().graphicsLayer { alpha = if (online) 1f else .45f }, contentScale = ContentScale.Crop)
                        }
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Layar", Modifier.weight(1f), style = Type.head)
                            Text(
                                if (!online) "Tidak terhubung" else if (st?.locked == true) "Terkunci" else windows.firstOrNull { it.focused }?.let { appName(it) } ?: "Lihat dan sentuh",
                                style = Type.small, color = p.faint, maxLines = 1,
                            )
                        }
                    }
                    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp)) {
                        Tile("Nonton", "Gambar dan suara laptop pindah ke HP", Modifier.weight(1f)) { go(Page.Nonton) }
                    }
                    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Tile("Remote", "Dari jauh", Modifier.weight(1f)) { go(Page.Remote) }
                        Tile("Terminal", "Sesi hp", Modifier.weight(1f)) { go(Page.Terminal) }
                    }
                    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if ("claude" in features) Tile("Claude", if (asking > 0) "Butuh izin" else if (live.any { it.state == "running" }) "Bekerja" else "Santai", Modifier.weight(1f), hot = asking > 0) { go(Page.Sessions) }
                        Tile("Kendali", "Daya, app", Modifier.weight(1f)) { go(Page.Control) }
                    }

                    Column(Modifier.alpha(if (online) 1f else .4f)) {
                        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Quick(Icons.lock, if (st?.locked == true) "Terkunci" else "Kunci", st?.locked == true, online && st?.locked == false, Modifier.weight(1f)) { act("lock") }
                            Quick(Icons.mute, "Bisu", st?.muted == true, online, Modifier.weight(1f)) { act("mute") }
                            Quick(Icons.awake, "Tetap nyala", st?.awake == true, online, Modifier.weight(1f)) { act("awake", st?.awake != true) }
                            Quick(Icons.standby, "Siaga", st?.standby == true, online, Modifier.weight(1f)) { act("standby", st?.standby != true) }
                        }
                        DotSlider(st?.volume ?: 0, "Suara", { if (online) levels.trySend(it) }, Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp), dimmed = st?.muted == true)
                    }

                    if (online && windows.isNotEmpty()) {
                        Text("Terbuka di laptop", Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp), style = Type.head)
                        for (w in windows) Choice(appName(w), w.focused, w.title.ifBlank { null }) {
                            run { conn.call("focus") { put("address", w.address) }; go(Page.Screen) }
                        }
                    }
                }
            }
        }
    }
}

/** Sakelar cepat; terisi aksen saat aktif. */
@Composable
private fun Quick(icon: ImageVector, label: String, on: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = palette
    Column(modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(56.dp).clip(Big).background(if (on) p.accent else p.tile), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(24.dp), tint = if (on) p.onAccent else p.text)
        }
        Text(label, Modifier.padding(top = 6.dp), style = Type.small, color = p.dim, maxLines = 1)
    }
}

private val RoundedShot = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)

@Composable
private fun rememberMinute(): Long {
    var m by remember { mutableLongStateOf(System.currentTimeMillis() / 60_000) }
    LaunchedEffect(Unit) { while (true) { delay(60_000 - System.currentTimeMillis() % 60_000 + 30); m = System.currentTimeMillis() / 60_000 } }
    return m
}

/** Jam yang berubah menjadi hal yang baru terjadi, lalu kembali menjadi jam. */
@Composable
fun Clock(pending: Int, plain: Boolean = false, modifier: Modifier = Modifier) {
    val app = LocalContext.current.app
    val p = palette
    val minute = rememberMinute()
    var flash by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { app.conn.frames.collect { if (it.t == "notify" && it.kind != "perm") flash = if (it.kind == "done") "Selesai" else "Gagal" } }
    LaunchedEffect(flash) { if (flash != null) { delay(2600); flash = null } }
    val f = flash
    val frame = when {
        f != null -> Matrix.text(f)
        pending > 0 -> Matrix.text("$pending izin", Tone.Accent)
        else -> remember(minute) { Matrix.text(SimpleDateFormat("HH:mm", Locale.ROOT).format(Date())) }
    }
    MatrixDisplay(frame, 9.5.dp, modifier, text = if (plain) p.text else OnWall, accent = if (!plain && p.light) lerp(p.accent, Color.White, .55f) else p.accent)
}

private fun stateLine(name: String, link: Link, s: Status?): String = when {
    link == Link.Connecting -> "Menyambungkan ke $name"
    link != Link.Online -> "$name tidak terjangkau. Pastikan laptop menyala dan Tailscale aktif di HP."
    s == null -> "$name terhubung"
    else -> {
        val power = s.battery?.let { if (it.discharging) "baterai ${it.percent}%" else "listrik tersambung" }
        "$name, " + (power ?: "terhubung") + if (s.standby) ", siaga" else ""
    }
}

fun appName(w: Win): String = when (w.`class`) {
    "antigravity-ide" -> "Antigravity"
    "org.mozilla.firefox" -> "Firefox"
    else -> w.`class`.substringAfterLast('.').replaceFirstChar { it.uppercase() }
}

@Composable
private fun Tile(name: String, detail: String, modifier: Modifier, hot: Boolean = false, onClick: () -> Unit) {
    val p = palette
    Column(modifier.clickable(role = Role.Button, onClick = onClick).clip(Big).background(p.tile).padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(name, style = Type.head, maxLines = 1)
        Text(detail, style = Type.small, color = if (hot) p.accent else p.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
