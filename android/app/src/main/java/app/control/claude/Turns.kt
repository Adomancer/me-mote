package app.control.claude

import app.control.net.Item

/** Percakapan dibaca sebagai dokumen: permintaan user jadi judul, deretan tool jadi satu baris ringkas. */
sealed interface Row {
    val key: String
    data class Ask(val item: Item) : Row { override val key get() = item.id }
    data class Say(val item: Item) : Row { override val key get() = item.id }
    data class Note(val item: Item) : Row { override val key get() = item.id }
    data class Work(val items: List<Item>) : Row { override val key get() = items.first().id }
}

fun group(items: List<Item>): List<Row> {
    val out = ArrayList<Row>()
    val work = ArrayList<Item>()
    fun flush() { if (work.isNotEmpty()) out += Row.Work(work.toList()); work.clear() }
    for (it in items) {
        if (it.kind == "tool" || it.kind == "thinking") { work += it; continue }
        flush()
        out += when (it.kind) { "user" -> Row.Ask(it); "text" -> Row.Say(it); else -> Row.Note(it) }
    }
    flush()
    return out
}

/** "Membaca 5 file, mengubah 2 file"; selama berjalan, sebutkan yang sedang dikerjakan. */
fun summarize(work: List<Item>): String {
    work.lastOrNull { it.status == "running" }?.let { t ->
        val what = t.title?.takeIf { it.isNotBlank() } ?: return "Memakai ${t.name}"
        return when (t.name) {
            "Read" -> "Membaca ${shortTitle(what)}"
            "Edit", "Write", "NotebookEdit" -> "Mengubah ${shortTitle(what)}"
            else -> shortTitle(what)
        }
    }
    val tools = work.filter { it.kind == "tool" }
    if (tools.isEmpty()) return "Berpikir"
    fun files(vararg n: String) = tools.filter { it.name in n }.map { it.title }.distinct().size
    val known = setOf("Read", "Edit", "Write", "NotebookEdit", "Bash", "Grep", "Glob", "WebSearch", "WebFetch")
    val bash = tools.count { it.name == "Bash" }
    val search = tools.count { it.name in setOf("Grep", "Glob", "WebSearch", "WebFetch") }
    val parts = buildList {
        files("Read").let { if (it > 0) add("membaca $it file") }
        files("Edit", "Write", "NotebookEdit").let { if (it > 0) add("mengubah $it file") }
        if (bash > 0) add("menjalankan $bash perintah")
        if (search > 0) add("mencari $search kali")
        tools.filter { it.name !in known }.map { it.name.orEmpty().substringAfterLast("__") }.distinct().let { if (it.isNotEmpty()) add("memakai ${it.joinToString(", ")}") }
    }
    return parts.joinToString(", ").replaceFirstChar { it.uppercase() }
}

/** Path panjang dipendekkan ke dua bagian terakhir supaya nama file terlihat. */
fun shortTitle(s: String): String =
    if (s.startsWith("/") && ' ' !in s && s.count { it == '/' } > 2) s.split('/').takeLast(2).joinToString("/") else s
