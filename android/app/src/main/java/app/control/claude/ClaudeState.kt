package app.control.claude

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.control.net.Command
import app.control.net.Connection
import app.control.net.Event
import app.control.net.Item
import app.control.net.Meta
import app.control.net.OpException
import app.control.net.OpenResult
import app.control.net.Perm
import app.control.net.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Tampilan satu sesi. Event diterapkan berurutan; celah nomor urut berarti harus sinkron ulang. */
class Chat(val id: String, val cwd: String) {
    var epoch = ""
        private set
    var seq = 0
        private set
    val items = mutableStateListOf<Item>()
    val pending = mutableStateListOf<Perm>()
    var meta by mutableStateOf(Meta())
        private set
    var draft by mutableStateOf("")
    private val index = HashMap<String, Int>()

    val project get() = cwd.substringAfterLast('/')

    fun load(s: Snapshot) {
        epoch = s.epoch
        seq = s.seq
        meta = s.meta
        items.clear()
        items.addAll(s.items)
        index.clear()
        s.items.forEachIndexed { i, it -> index[it.id] = i }
        pending.clear()
        pending.addAll(s.pending)
    }

    /** false = ada event yang terlewat. Event lama diabaikan. */
    fun apply(epoch: String, seq: Int, e: Event): Boolean {
        if (epoch != this.epoch) return false
        if (seq <= this.seq) return true
        if (seq != this.seq + 1) return false
        this.seq = seq
        when (e.type) {
            "item" -> e.item?.let(::put)
            "delta" -> {
                val old = index[e.id]?.let { items[it] } ?: Item(e.id, e.kind)
                put(old.copy(text = old.text + e.text))
            }
            "meta" -> e.meta?.let { meta = it }
            "perm" -> e.perm?.let { p -> pending.removeAll { it.id == p.id }; pending.add(p) }
            "permDone" -> pending.removeAll { it.id == e.id }
        }
        return true
    }

    private fun put(item: Item) {
        val i = index[item.id]
        if (i != null) items[i] = item
        else {
            index[item.id] = items.size
            items.add(item)
        }
    }
}

class ClaudeState(private val conn: Connection, private val scope: CoroutineScope) {
    var chat by mutableStateOf<Chat?>(null)
        private set
    var commands by mutableStateOf<List<Command>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    private val early = ArrayList<app.control.net.Frame>()
    private val drafts = HashMap<String, String>()
    private var syncing = false

    init {
        scope.launch {
            conn.frames.collect { f ->
                if (f.t != "ev" || f.e == null) return@collect
                val c = chat
                if (c == null || c.id != f.s || syncing) {
                    if (early.size < 5000) early += f
                } else if (!c.apply(f.epoch, f.seq, f.e)) resync()
            }
        }
        scope.launch { conn.hello.collect { if (chat != null) resync() } }
    }

    private fun adopt(r: OpenResult, current: Chat?) {
        val snap = r.snapshot
        val c = if (snap != null) {
            (current?.takeIf { it.id == snap.id } ?: Chat(snap.id, snap.cwd).also { it.draft = drafts[snap.id].orEmpty() })
                .also { it.load(snap) }
        } else current ?: return
        r.events?.forEach { c.apply(c.epoch, it.seq, it.e) }
        early.filter { it.s == c.id && it.epoch == c.epoch }.forEach { f -> f.e?.let { c.apply(f.epoch, f.seq, it) } }
        early.clear()
        chat = c
    }

    private fun resync() {
        val c = chat ?: return
        if (syncing) return
        syncing = true
        early.clear()
        scope.launch {
            try {
                val r = conn.get<OpenResult>("open") { put("s", c.id); put("cwd", c.cwd); put("epoch", c.epoch); put("after", c.seq) }
                if (chat === c) adopt(r, c)
            } catch (_: OpException) {
                // Terputus lagi; dicoba ulang pada hello berikutnya
            } finally {
                syncing = false
            }
        }
    }

    private suspend fun enter(request: suspend () -> OpenResult) {
        leave()
        early.clear()
        loading = true
        try {
            adopt(request(), null)
        } finally {
            loading = false
        }
        val id = chat?.id ?: return
        scope.launch { runCatching { conn.get<List<Command>>("commands") { put("s", id) } }.onSuccess { commands = it } }
    }

    suspend fun open(id: String, cwd: String) {
        if (chat?.id != id) enter { conn.get("open") { put("s", id); put("cwd", cwd) } }
    }

    suspend fun create(cwd: String) = enter { conn.get("new") { put("cwd", cwd) } }

    suspend fun fork() {
        val c = chat ?: return
        val draft = c.draft
        enter { conn.get("fork") { put("s", c.id) } }
        chat?.draft = draft
    }

    fun leave() {
        val c = chat ?: return
        drafts[c.id] = c.draft
        chat = null
        scope.launch { runCatching { conn.call("unwatch") } }
    }

    suspend fun send(force: Boolean = false) {
        val c = chat ?: return
        val text = c.draft.trim()
        if (text.isEmpty()) return
        conn.call("send") { put("s", c.id); put("text", text); put("force", force) }
        if (c.draft.trim() == text) c.draft = ""
        if (commands.isEmpty()) scope.launch {
            runCatching { conn.get<List<Command>>("commands") { put("s", c.id) } }.onSuccess { commands = it }
        }
    }

    suspend fun answer(perm: Perm, decision: String, message: String? = null, answers: Map<String, String>? = null) {
        val c = chat ?: return
        conn.call("answer") {
            put("s", c.id); put("perm", perm.id); put("decision", decision)
            if (!message.isNullOrBlank()) put("message", message)
            if (answers != null) putJsonObject("answers") { answers.forEach { (k, v) -> put(k, v) } }
        }
    }

    suspend fun op(name: String, arg: Pair<String, String>? = null) {
        val c = chat ?: return
        conn.call(name) { put("s", c.id); arg?.let { put(it.first, it.second) } }
    }
}
