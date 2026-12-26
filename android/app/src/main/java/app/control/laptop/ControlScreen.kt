package app.control.laptop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.control.app
import app.control.claude.ProjectPick
import app.control.net.Link
import app.control.net.OpException
import app.control.net.Status
import app.control.service.WatchService
import app.control.ui.Big
import app.control.ui.DotSlider
import app.control.ui.LocalSheet
import app.control.ui.Matrix
import app.control.ui.MatrixDisplay
import app.control.ui.PageBar
import app.control.ui.Pill
import app.control.ui.Switch
import app.control.ui.Tone
import app.control.ui.Type
import app.control.ui.Working
import app.control.ui.confirm
import app.control.ui.palette
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

@Composable
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
fun ControlScreen(onBack: () -> Unit, onError: (String) -> Unit, askNotifications: () -> Unit, goToScreen: () -> Unit) {
    val app = LocalContext.current.app
    val conn = app.conn
    val p = palette
    val sheet = LocalSheet.current
    val link by conn.link.collectAsStateWithLifecycle()
    val online = link == Link.Online
    val features by conn.features.collectAsStateWithLifecycle()
    val claude = "claude" in features
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<Status?>(null) }
    var opening by remember { mutableStateOf(false) }
    var watch by remember(claude) { mutableStateOf(WatchService.enabled(app)) }
    // Yang sedang digeser: titik di atas berubah menjadi nilainya
    var live by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val levels = remember { Channel<Pair<String, Int>>(Channel.CONFLATED) }

    suspend fun refresh() { runCatching { conn.get<Status>("status") }.onSuccess { status = it } }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(link) { owner.repeatOnLifecycle(Lifecycle.State.STARTED) { while (link == Link.Online) { refresh(); delay(4000) } } }
    LaunchedEffect(Unit) {
        for ((name, v) in levels) {
            runCatching { conn.call("action") { put("name", name); put("arg", v) } }
            if (levels.isEmpty) refresh()
        }
    }
    fun act(name: String, arg: JsonPrimitive? = null) { scope.launch {
        try { conn.call("action") { put("name", name); if (arg != null) put("arg", arg) }; refresh() } catch (e: OpException) { onError(e.message!!) }
    } }

    Column(Modifier.fillMaxSize()) {
        PageBar(conn.server?.name ?: "Laptop", onBack, if (online) null else "Tidak terhubung", warn = !online)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            val s = status ?: Status()
            val l = live
            val frame = when {
                l != null -> Matrix.level(if (l.first == "volume" && l.second == 0) "muted" else l.first, l.second)
                status == null || !online -> Matrix.text(if (online) "..." else "offline", Tone.Dim)
                s.battery == null -> Matrix.text("aktif")
                else -> Matrix.text("${s.battery.percent}%")
            }
            MatrixDisplay(frame, 7.dp, Modifier.padding(top = 28.dp, bottom = 14.dp), dim = if (l == null) p.faint else p.track, align = 0f)
            Text(
                when {
                    status == null || !online -> if (online) "Mengambil keadaan laptop" else "Kendali aktif lagi setelah laptop terhubung"
                    s.battery == null -> "Listrik tersambung"
                    s.battery.discharging -> "Baterai sedang dipakai"
                    s.battery.percent < 5 -> "Listrik tersambung, tapi baterai kosong. Laptop mati kalau charger lepas."
                    else -> "Baterai, listrik tersambung"
                },
                color = p.dim,
            )

            Column(Modifier.alpha(if (online) 1f else .4f)) {
                LevelHead(if (s.muted) "Suara, bisu" else "Suara", l?.takeIf { it.first == "volume" }?.second ?: s.volume, if (s.muted) "Bunyikan" else "Bisukan") { act("mute") }
                DotSlider(s.volume, "Suara", { levels.trySend("volume" to it) }, dimmed = s.muted, onDrag = { v -> live = v?.let { "volume" to it } })
                LevelHead("Kecerahan", l?.takeIf { it.first == "brightness" }?.second ?: s.brightness)
                DotSlider(s.brightness, "Kecerahan", { levels.trySend("brightness" to it) }, min = 1, onDrag = { v -> live = v?.let { "brightness" to it } })
            }

            Text("Buka di laptop", Modifier.padding(top = 32.dp, bottom = 12.dp), style = Type.ask)
            if ("antigravity" in features) Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp).clickable(enabled = online && !opening, role = Role.Button) {
                    sheet.content = { ProjectPick { pr ->
                        sheet.hide(); opening = true
                        scope.launch {
                            try { conn.call("action") { put("name", "antigravity"); put("arg", pr.path) }; goToScreen() }
                            catch (e: OpException) { onError(e.message!!) } finally { opening = false }
                        }
                    } }
                }.clip(Big).background(p.tile).heightIn(min = 72.dp).padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Antigravity", style = Type.head)
                    Text(if (opening) "Sedang dibuka di laptop" else "Pilih project, lalu pindah ke layar", style = Type.small, color = p.faint)
                }
                if (opening) Working()
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Firefox", { act("firefox") }, Modifier.weight(1f), enabled = online, bg = p.tile)
                Pill("Kitty", { act("kitty") }, Modifier.weight(1f), enabled = online, bg = p.tile)
            }

            Text("Saat ditinggal", Modifier.padding(top = 32.dp, bottom = 4.dp), style = Type.ask)
            Toggle("Siaga remote", "Tidak suspend sendiri, juga saat lid ditutup", s.standby, online) { act("standby", JsonPrimitive(it)) }
            Toggle("Layar tetap menyala", "Tidak mengunci atau mematikan layar sendiri", s.awake, online) { act("awake", JsonPrimitive(it)) }
            // Hanya Claude yang mengirim notifikasi
            if (claude) Toggle("Kabari lewat notifikasi", "Tetap terhubung di latar belakang", watch, true) {
                watch = it
                app.prefs.edit { putBoolean("watch", it) }
                if (it) askNotifications()
                WatchService.sync(app)
            }
            Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(if (s.locked) "Terkunci" else "Kunci", { act("lock") }, Modifier.weight(1f), enabled = online && !s.locked, bg = p.tile)
                Pill("Suspend", {
                    sheet.confirm("Suspend laptop?", (if (claude) "Claude ikut berhenti, dan laptop" else "Laptop") + " baru bisa dijangkau lagi setelah dibangunkan langsung.", "Suspend") { act("suspend") }
                }, Modifier.weight(1f), enabled = online, bg = p.tile)
            }
            Text(
                "Putuskan HP ini",
                Modifier.padding(top = 28.dp).clickable(role = Role.Button) {
                    sheet.confirm("Putuskan HP ini?", "Untuk tersambung lagi, scan QR baru dari control pair. Akses lama di laptop dicabut dengan control revoke.", "Putuskan") { conn.unpair() }
                }.padding(vertical = 12.dp),
                style = Type.label, color = p.error,
            )
        }
    }
}

@Composable
private fun LevelHead(name: String, value: Int, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 22.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = Type.head)
        Text("$value", Modifier.padding(start = 10.dp).weight(1f), style = Type.head, color = palette.faint)
        if (action != null) Text(action, Modifier.clickable(role = Role.Button, onClick = onAction).padding(vertical = 10.dp), style = Type.label, color = palette.accent)
    }
}

@Composable
fun Toggle(title: String, detail: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).alpha(if (enabled) 1f else .4f).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = Type.head)
            Text(detail, style = Type.small, color = palette.faint)
        }
        Box { Switch(on) }
    }
}
