package app.control.claude

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.control.ui.MonoFamily
import app.control.ui.Soft
import app.control.ui.Type
import app.control.ui.palette

sealed interface Block {
    data class Para(val text: String) : Block
    data class Heading(val level: Int, val text: String) : Block
    data class Bullet(val indent: Int, val marker: String, val text: String) : Block
    data class Code(val text: String) : Block
    data object Rule : Block
}

private val heading = Regex("^(#{1,6})\\s+(.+)$")
private val bullet = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)$")
private val rule = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")

/** Subset markdown yang dipakai Claude. Tabel ditampilkan sebagai teks monospace yang bisa digeser. */
fun parseMarkdown(src: String): List<Block> {
    val out = ArrayList<Block>()
    val para = ArrayList<String>()
    fun flush() {
        if (para.isNotEmpty()) out += Block.Para(para.joinToString("\n"))
        para.clear()
    }
    val lines = src.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val fence = line.trimStart().takeIf { it.startsWith("```") || it.startsWith("~~~") }?.take(3)
        when {
            fence != null -> {
                flush()
                val body = ArrayList<String>()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith(fence)) body += lines[i++]
                out += Block.Code(body.joinToString("\n"))
            }
            line.trimStart().startsWith("|") -> {
                flush()
                val rows = ArrayList<String>()
                while (i < lines.size && lines[i].trimStart().startsWith("|")) rows += lines[i++]
                i--
                out += Block.Code(alignTable(rows))
            }
            line.isBlank() -> flush()
            rule.matches(line) -> { flush(); out += Block.Rule }
            heading.matches(line) -> {
                flush()
                val m = heading.find(line)!!
                out += Block.Heading(m.groupValues[1].length, m.groupValues[2])
            }
            bullet.matches(line) -> {
                flush()
                val (space, mark, text) = bullet.find(line)!!.destructured
                out += Block.Bullet(space.length / 2, if (mark.length == 1) "•" else mark, text)
            }
            else -> para += line
        }
        i++
    }
    flush()
    return out
}

private fun alignTable(rows: List<String>): String {
    val cells = rows.map { r -> r.trim().trim('|').split('|').map { it.trim().replace("**", "").replace("`", "") } }
        .filterNot { r -> r.all { c -> c.isNotEmpty() && c.all { it == '-' || it == ':' } } }
    val widths = IntArray(cells.maxOfOrNull { it.size } ?: 0) { c -> cells.maxOf { it.getOrNull(c)?.length ?: 0 } }
    return cells.joinToString("\n") { r -> r.mapIndexed { c, s -> s.padEnd(widths[c]) }.joinToString("  ").trimEnd() }
}

private val inline = Regex("(`+)(.+?)\\1(?!`)|\\*\\*(.+?)\\*\\*|\\[([^\\]]+)]\\(([^)\\s]+)\\)")

fun inlineMarkdown(s: String, codeBg: Color, accent: Color): AnnotatedString = buildAnnotatedString {
    var at = 0
    for (m in inline.findAll(s)) {
        append(s, at, m.range.first)
        val (_, code, bold, link) = m.destructured
        when {
            code.isNotEmpty() -> withStyle(SpanStyle(fontFamily = MonoFamily, fontSize = 14.sp, background = codeBg)) { append(code.trim()) }
            bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(inlineMarkdown(bold, codeBg, accent)) }
            else -> withStyle(SpanStyle(color = accent)) { append(link) }
        }
        at = m.range.last + 1
    }
    append(s, at, s.length)
}

@Composable
fun Markdown(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { parseMarkdown(text) }
    val p = palette
    fun rich(s: String) = inlineMarkdown(s, p.raised, p.accent)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (b in blocks) when (b) {
            is Block.Para -> Text(rich(b.text), style = Type.body)
            is Block.Heading -> Text(rich(b.text), Modifier.padding(top = 8.dp), style = Type.head)
            is Block.Bullet -> Row(Modifier.padding(start = (b.indent * 18).dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(b.marker, style = Type.body, color = p.faint)
                Text(rich(b.text), style = Type.body)
            }
            is Block.Code -> CodeBox(b.text)
            Block.Rule -> Spacer(Modifier.height(8.dp))
        }
    }
}

private val added = Color(0xFF9BD8A8)

@Composable
fun CodeBox(text: String, modifier: Modifier = Modifier, diff: Boolean = false, wrap: Boolean = false) {
    val p = palette
    val shown = remember(text, diff, p) {
        if (!diff) AnnotatedString(text) else buildAnnotatedString {
            text.lines().forEachIndexed { i, l ->
                if (i > 0) append('\n')
                val color = when { l.startsWith("+ ") -> if (p.light) Color(0xFF1E6B34) else added; l.startsWith("- ") -> p.error; else -> Color.Unspecified }
                withStyle(SpanStyle(color = color)) { append(l) }
            }
        }
    }
    Text(
        shown,
        modifier.fillMaxWidth().clip(Soft).background(p.low).then(if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState())).padding(14.dp),
        style = Type.code, softWrap = wrap,
    )
}
