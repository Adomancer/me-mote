package app.control.claude

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.control.app
import app.control.net.Item
import app.control.net.Link
import app.control.net.OpException
import app.control.net.Perm
import app.control.net.Question
import app.control.ui.Choice
import app.control.ui.EaseDrawer
import app.control.ui.EaseOut
import app.control.ui.Field
import app.control.ui.Flare
import app.control.ui.Flared
import app.control.ui.Icons
import app.control.ui.LocalSheet
import app.control.ui.Matrix
import app.control.ui.MatrixDisplay
import app.control.ui.PageBar
import app.control.ui.Pill
import app.control.ui.RoundButton
import app.control.ui.SheetTitle
import app.control.ui.Soft
import app.control.ui.Tone
import app.control.ui.Type
import app.control.ui.Working
import app.control.ui.confirm
import app.control.ui.palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val modes = listOf(
    Triple("default", "Tanya dulu", "Minta izin sebelum mengubah atau menjalankan sesuatu"),
    Triple("acceptEdits", "Terima edit", "Edit file jalan sendiri, perintah tetap ditanya"),
    Triple("plan", "Rencana dulu", "Menyusun rencana, belum mengubah apa pun"),
    Triple("auto", "Otomatis", "Claude yang menilai mana yang aman"),
)
private val models = listOf("default" to "Bawaan", "opus" to "Opus", "sonnet" to "Sonnet", "haiku" to "Haiku")

@Composable
fun ChatScreen(chat: Chat, onBack: () -> Unit, onError: (String) -> Unit) {
    val app = LocalContext.current.app
    val claude = app.claude
    val p = palette
    val sheet = LocalSheet.current
    val link by app.conn.link.collectAsStateWithLifecycle()
    val online = link == Link.Online
    val scope = rememberCoroutineScope()
    val rows by remember(chat) { derivedStateOf { group(chat.items).asReversed() } }

    fun run(block: suspend () -> Unit) { scope.launch {
        try { block() } catch (e: OpException) {
            if (e.code != "busy_elsewhere") onError(e.message!!)
            else sheet.confirm(
                e.message!!, "Kalau HP dan laptop menulis ke sesi yang sama, percakapannya terpecah dua. Salinan tetap ingat semua isi sesi ini.",
                yes = "Buat salinan", no = "Pakai yang ini", onNo = { run { claude.send(force = true) } },
            ) { run { claude.fork(); claude.send() } }
        }
    } }

    Column(Modifier.fillMaxSize()) {
        val mode = modes.find { it.first == chat.meta.mode }?.second
        PageBar(chat.meta.title.ifBlank { "Sesi baru" }, onBack, if (!online) "Terputus, menyambung lagi" else listOfNotNull(chat.project, mode?.lowercase()).joinToString(", "), warn = !online) {
            Elapsed(chat.meta.state)
            RoundButton(Icons.more, "Setelan sesi", {
                sheet.content = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        SheetTitle("Izin")
                        for ((id, name, detail) in modes) Choice(name, id == chat.meta.mode, detail) { sheet.hide(); run { claude.op("mode", "mode" to id) } }
                        Spacer(Modifier.height(20.dp))
                        SheetTitle("Model")
                        Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((id, name) in models) {
                                val on = if (id == "default") chat.meta.model == id else id in chat.meta.model
                                Box(
                                    Modifier.weight(1f).clickable(role = Role.Button) { sheet.hide(); run { claude.op("model", "model" to id) } }.clip(Soft)
                                        .background(if (on) palette.accent else palette.tile).heightIn(min = 48.dp),
                                    contentAlignment = Alignment.Center,
                                ) { Text(name, style = Type.label, color = if (on) palette.onAccent else palette.text) }
                            }
                        }
                        Spacer(Modifier.height(20.dp))
                        Choice("Buat salinan sesi") { sheet.hide(); run { claude.fork() } }
                        Choice("Tutup Claude di laptop", detail = "Lakukan ini sebelum melanjutkan sesi langsung di laptop") { sheet.hide(); run { claude.op("close") } }
                    }
                }
            })
        }
        // Dibalik supaya selalu menempel di pesan terbaru tanpa mengganggu saat user scroll ke atas
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 20.dp)) {
            if (chat.meta.state == "running" && (rows.firstOrNull() as? app.control.claude.Row.Work)?.items?.any { it.status == "running" } != true)
                item("kerja") { Working(Modifier.padding(top = 18.dp)) }
            items(rows, key = { it.key }, contentType = { it::class }) { RowView(it) }
            if (rows.isEmpty()) item("kosong") { Text("Mau mengerjakan apa di ${chat.project}?", style = Type.title) }
        }
        AnimatedContent(
            chat.pending.firstOrNull(), contentKey = { it?.id },
            transitionSpec = { (slideInVertically(tween(300, easing = EaseDrawer)) { it / 2 } + fadeIn(tween(160))) togetherWith (slideOutVertically(tween(180, easing = EaseOut)) { it / 2 } + fadeOut(tween(120))) },
            label = "izin",
        ) { perm ->
            if (perm != null) PermPanel(perm, chat.pending.size, online) { d, m, a -> run { claude.answer(perm, d, m, a) } }
            else Composer(chat, claude, online, { run { claude.send() } }, { run { claude.op("stop") } })
        }
    }
}

/** Berapa lama Claude sudah bekerja; berubah jadi "izin" saat menunggu user. */
@Composable
private fun Elapsed(state: String) {
    var sec by remember { mutableIntStateOf(0) }
    val busy = state != "idle"
    LaunchedEffect(busy) { sec = 0; while (busy) { delay(1000); sec++ } }
    if (busy) MatrixDisplay(
        if (state == "waiting") Matrix.text("izin", Tone.Accent) else Matrix.text("%d:%02d".format(sec / 60, sec % 60)),
        3.dp, Modifier.width(84.dp), align = 1f,
    )
}

@Composable
private fun RowView(row: app.control.claude.Row) {
    val p = palette
    when (row) {
        is app.control.claude.Row.Ask -> SelectionContainer {
            // Permintaan panjang tidak pantas jadi judul besar
            Text(row.item.text, Modifier.fillMaxWidth().padding(top = 36.dp, bottom = 4.dp), style = if (row.item.text.length > 220) Type.head else Type.ask, color = p.accent)
        }
        is app.control.claude.Row.Say -> SelectionContainer { Markdown(row.item.text, Modifier.fillMaxWidth().padding(top = 12.dp)) }
        is app.control.claude.Row.Note -> Text(row.item.text, Modifier.padding(top = 12.dp), style = Type.small, color = if (row.item.kind == "error") p.error else p.faint)
        is app.control.claude.Row.Work -> WorkView(row.items)
    }
}

@Composable
private fun WorkView(items: List<Item>) {
    var open by rememberSaveable { mutableStateOf(false) }
    val p = palette
    val running = items.any { it.status == "running" }
    val failed = items.count { it.status == "error" }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Tutup rincian" else "Lihat rincian") { open = !open }.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            if (running) Working(Modifier.padding(end = 10.dp))
            Text(summarize(items) + if (failed > 0 && !running) ", $failed gagal" else "", style = Type.label, color = if (running) p.text else p.faint, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        AnimatedVisibility(open, enter = expandVertically(tween(200, easing = EaseOut)) + fadeIn(tween(160)), exit = shrinkVertically(tween(160, easing = EaseOut)) + fadeOut(tween(100))) {
            Column(Modifier.fillMaxWidth().clip(Soft).background(p.tile).padding(vertical = 6.dp)) { for (it in items) Step(it) }
        }
    }
}

@Composable
private fun Step(item: Item) {
    var open by rememberSaveable(item.id) { mutableStateOf(false) }
    val p = palette
    val thinking = item.kind == "thinking"
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (thinking) "Berpikir" else shortTitle(item.title.orEmpty()).ifBlank { item.name.orEmpty() }, Modifier.weight(1f), style = Type.small, color = p.dim, maxLines = if (open) 6 else 1, overflow = TextOverflow.Ellipsis)
            when (item.status) {
                "running" -> Working(Modifier.padding(start = 8.dp))
                "error" -> Icon(Icons.bad, "Gagal", Modifier.padding(start = 8.dp).size(16.dp), tint = p.error)
            }
        }
        if (open) {
            if (thinking) Text(item.text, style = Type.small, color = p.faint)
            else {
                if (item.text.isNotEmpty()) CodeBox(item.text, diff = item.name == "Edit" || item.name == "Write")
                if (!item.output.isNullOrBlank()) CodeBox(item.output)
            }
        }
    }
}

@Composable
private fun PermPanel(perm: Perm, count: Int, online: Boolean, onAnswer: (String, String?, Map<String, String>?) -> Unit) {
    val p = palette
    val plan = perm.tool == "ExitPlanMode"
    Column(
        Modifier.fillMaxWidth().clip(Flared(Flare)).background(p.tile).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, top = Flare + 16.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val qs = perm.questions
        if (qs != null) { Questions(perm.id, qs, online, onAnswer); return@Column }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(permTitle(perm.tool) + if (count > 1) " ($count menunggu)" else "", style = Type.ask)
            if (perm.title.isNotBlank() && !plan) Text(perm.title, color = p.dim)
            if (!perm.reason.isNullOrBlank()) Text(perm.reason, style = Type.small, color = p.faint)
        }
        if (perm.body.isNotBlank()) Box(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
            if (plan) Markdown(perm.body) else CodeBox(perm.body, diff = perm.tool == "Edit" || perm.tool == "Write", wrap = true) // harus terbaca utuh sebelum disetujui
        }
        var note by remember(perm.id) { mutableStateOf<String?>(null) }
        note?.let { n -> Field(n, { note = it }, "Kenapa ditolak? (boleh kosong)", Modifier.fillMaxWidth().clip(Soft).background(p.raised).padding(16.dp)) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(if (note == null) "Tolak" else "Kirim penolakan", { if (note == null) note = "" else onAnswer("deny", note, null) }, Modifier.weight(1f), enabled = online)
            Pill(if (plan) "Setujui" else "Izinkan", { onAnswer("allow", null, null) }, Modifier.weight(1f), strong = true, enabled = online)
        }
        if (perm.always != null) Text(
            "Selalu izinkan: ${perm.always}", Modifier.fillMaxWidth().clickable(enabled = online, role = Role.Button) { onAnswer("always", null, null) }.padding(vertical = 10.dp),
            style = Type.small, color = p.dim, maxLines = 8, overflow = TextOverflow.Ellipsis,
        )
    }
}

fun permTitle(tool: String) = when (tool) {
    "Bash" -> "Jalankan perintah ini?"
    "Edit", "NotebookEdit" -> "Ubah file ini?"
    "Write" -> "Tulis file ini?"
    "ExitPlanMode" -> "Setuju dengan rencana ini?"
    "WebFetch", "WebSearch" -> "Buka web?"
    else -> "Izinkan ${tool.substringAfterLast("__")}?"
}

@Composable
private fun Questions(id: String, qs: List<Question>, online: Boolean, onAnswer: (String, String?, Map<String, String>?) -> Unit) {
    val picked = remember(id) { mutableStateMapOf<String, Set<String>>() }
    val other = remember(id) { mutableStateMapOf<String, String>() }
    val p = palette
    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        for (q in qs) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(q.question, Modifier.padding(bottom = 4.dp), style = Type.ask)
            for (o in q.options) {
                val on = o.label in picked[q.question].orEmpty()
                Column(
                    Modifier.fillMaxWidth().clickable(role = if (q.multiSelect) Role.Checkbox else Role.RadioButton) {
                        val now = picked[q.question].orEmpty()
                        picked[q.question] = if (!q.multiSelect) setOf(o.label) else if (on) now - o.label else now + o.label
                    }.clip(Soft).background(if (on) p.accent else p.raised).padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(o.label, color = if (on) p.onAccent else p.text, style = Type.label)
                    if (o.description.isNotBlank()) Text(o.description, color = if (on) p.onAccent else p.dim, style = Type.small)
                }
            }
            Field(other[q.question].orEmpty(), { other[q.question] = it }, "Jawaban lain", Modifier.fillMaxWidth().clip(Soft).background(p.raised).padding(16.dp))
        }
    }
    val answers = qs.associate { it.question to joinAnswer(it, picked[it.question].orEmpty(), other[it.question].orEmpty()) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill("Lewati", { onAnswer("deny", "User tidak menjawab pertanyaan ini", null) }, Modifier.weight(1f), enabled = online)
        Pill("Jawab", { onAnswer("allow", null, answers) }, Modifier.weight(1f), strong = true, enabled = online && answers.values.all { it.isNotEmpty() })
    }
}

/** Jawaban bebas menggantikan pilihan tunggal, tetapi menambah pilihan ganda. */
fun joinAnswer(q: Question, picked: Set<String>, other: String): String {
    val o = other.trim()
    if (!q.multiSelect && o.isNotEmpty()) return o
    return (q.options.map { it.label }.filter { it in picked } + listOf(o).filter { it.isNotEmpty() }).joinToString(", ")
}

@Composable
private fun Composer(chat: Chat, claude: ClaudeState, online: Boolean, onSend: () -> Unit, onStop: () -> Unit) {
    val p = palette
    val query = chat.draft.takeIf { it.startsWith("/") && ' ' !in it && '\n' !in it }?.drop(1)
    val hits = if (query == null) emptyList() else claude.commands.filter { it.name.contains(query, true) }.sortedByDescending { it.name.startsWith(query, true) }.take(5)
    Column(Modifier.navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(p.tile)) {
        for (h in hits) Column(Modifier.fillMaxWidth().clickable { chat.draft = "/${h.name} " }.padding(horizontal = 20.dp, vertical = 9.dp)) {
            Text("/${h.name}", style = Type.code)
            if (h.description.isNotBlank()) Text(h.description, style = Type.small, color = p.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.Bottom) {
            Field(chat.draft, { chat.draft = it }, if (chat.items.isEmpty()) "Suruh Claude…" else "Balas…", Modifier.weight(1f).padding(start = 16.dp, top = 12.dp, bottom = 12.dp))
            // Saat Claude bekerja, pesan tetap bisa dikirim dan akan diantre
            if (chat.meta.state != "idle" && chat.draft.isBlank()) RoundButton(Icons.stop, "Hentikan", onStop, enabled = online, bg = p.raised)
            else RoundButton(Icons.send, "Kirim", onSend, strong = true, enabled = online && chat.draft.isNotBlank())
        }
    }
}
