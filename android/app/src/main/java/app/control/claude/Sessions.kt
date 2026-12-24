package app.control.claude

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.clip
import app.control.ui.Field
import app.control.ui.Icons
import app.control.ui.LocalSheet
import app.control.ui.RoundButton
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.control.App
import app.control.Page
import app.control.app
import app.control.net.Link
import app.control.net.Live
import app.control.net.OpException
import app.control.net.Project
import app.control.net.SessionRow
import app.control.net.json
import app.control.ui.PageBar
import app.control.ui.SheetTitle
import app.control.ui.Type
import app.control.ui.Working
import app.control.ui.palette
import kotlinx.coroutines.launch

/** Project terakhir yang dipakai dari HP. */
var App.lastProject: Project?
    get() = prefs.getString("project", null)?.let { runCatching { json.decodeFromString<Project>(it) }.getOrNull() }
    set(v) = prefs.edit { putString("project", v?.let { json.encodeToString(Project.serializer(), it) }) }

/** Yang menunggu jawaban di atas, lalu yang sedang jalan, sisanya menurut waktu. Sesi baru yang belum tersimpan ikut tampil. */
fun mergeSessions(rows: List<SessionRow>, live: List<Live>): List<SessionRow> {
    val byId = live.associateBy { it.id }
    val known = rows.map { it.id }.toSet()
    val fresh = live.filter { it.id !in known }.map { SessionRow(it.id, it.title, it.cwd) }
    return (fresh + rows).sortedBy { r -> byId[r.id].let { if (it == null) 2 else if (it.pending > 0) 0 else if (it.state == "running") 1 else 2 } }
}

@Composable
fun SessionsScreen(go: (Page) -> Unit, onBack: () -> Unit, onError: (String) -> Unit) {
    val app = LocalContext.current.app
    val p = palette
    val link by app.conn.link.collectAsStateWithLifecycle()
    val live by app.conn.live.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<SessionRow>?>(null) }
    LaunchedEffect(link, live.map { it.id to it.state }) { if (link == Link.Online) runCatching { rows = app.conn.get("sessions") } }
    val groups = mergeSessions(rows.orEmpty(), live).groupBy { it.cwd }
    Column(Modifier.fillMaxSize()) {
        PageBar("Claude", onBack)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (rows == null) item { if (link == Link.Online) Working(Modifier.padding(24.dp)) else Text("Laptop tidak terhubung.", Modifier.padding(24.dp), color = p.dim) }
            for ((cwd, list) in groups) {
                item(cwd) { Text(cwd.substringAfterLast('/'), Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 4.dp), style = Type.ask) }
                items(list, key = { it.id }) { r ->
                    SessionLine(r, live.find { it.id == r.id }) {
                        scope.launch { try { app.claude.open(r.id, r.cwd); go(Page.Chat) } catch (e: OpException) { onError(e.message!!) } }
                    }
                }
            }
        }
        Command(link == Link.Online, go, onError)
    }
}

@Composable
fun SessionLine(r: SessionRow, live: Live?, onClick: () -> Unit) {
    val p = palette
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(r.title.ifBlank { "Sesi baru" }, style = Type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val time = r.modified.takeIf { it > 0 }?.let { ago(System.currentTimeMillis() - it.toLong()) }
            val where = r.external?.let { "terbuka di $it" }
            Text(where ?: time ?: "sesi baru", style = Type.small, color = p.faint, maxLines = 1)
        }
        when {
            (live?.pending ?: 0) > 0 -> Text("Butuh izin", Modifier.padding(start = 12.dp), style = Type.label, color = p.accent)
            live?.state == "running" -> Working(Modifier.padding(start = 12.dp))
        }
    }
}

fun ago(ms: Long): String {
    val m = ms / 60_000
    return when {
        m < 1 -> "baru saja"
        m < 60 -> "$m menit lalu"
        m < 24 * 60 -> "${m / 60} jam lalu"
        else -> "${m / 1440} hari lalu"
    }
}

@Composable
fun ColumnScope.ProjectPick(onPick: (Project) -> Unit) {
    val conn = LocalContext.current.app.conn
    var projects by remember { mutableStateOf<List<Project>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { try { projects = conn.get("projects") } catch (e: OpException) { error = e.message } }
    SheetTitle("Project mana?", error)
    LazyColumn(Modifier.heightIn(max = 460.dp)) {
        if (projects == null && error == null) item { Working(Modifier.padding(24.dp)) }
        items(projects.orEmpty(), key = { it.path }) { p -> app.control.ui.Choice(p.name) { onPick(p) } }
    }
}

/** Kotak perintah: tulis, pilih project, kirim. Sesi baru langsung berjalan. */
@Composable
fun Command(online: Boolean, go: (Page) -> Unit, onError: (String) -> Unit) {
    val app = LocalContext.current.app
    val p = palette
    val sheet = LocalSheet.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var project by remember { mutableStateOf<Project?>(app.lastProject) }
    fun send(to: Project) {
        busy = true
        scope.launch {
            try {
                app.claude.create(to.path)
                app.claude.chat?.draft = text
                text = ""
                go(Page.Chat)
                app.claude.send()
            } catch (e: OpException) { onError(e.message!!) } finally { busy = false }
        }
    }
    fun pick(then: (Project) -> Unit) { sheet.content = { ProjectPick { app.lastProject = it; project = it; sheet.hide(); then(it) } } }
    Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp).fillMaxWidth().clip(CommandShape).background(p.tile)) {
        Field(text, { text = it }, "Suruh Claude…", Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 2.dp))
        Row(Modifier.padding(start = 8.dp, end = 6.dp, bottom = 6.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Text(
                project?.let { "di ${it.name}" } ?: "Pilih project",
                Modifier.clickable(enabled = online, role = Role.Button) { pick {} }.padding(12.dp),
                style = Type.label, color = if (online) p.accent else p.faint, maxLines = 1, overflow = TextOverflow.Ellipsis,
            ) }
            if (busy) Working(Modifier.padding(end = 14.dp))
            else RoundButton(Icons.send, "Kirim", { project?.let(::send) ?: pick(::send) }, strong = text.isNotBlank(), enabled = online && text.isNotBlank())
        }
    }
}

private val CommandShape = androidx.compose.foundation.shape.RoundedCornerShape(26.dp)
