package app.control.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import java.text.Normalizer
import kotlin.math.pow

/**
 * Layar dot-matrix dari me-shell (utils/Matrix.js dan MatrixDisplay.qml): titik-titik yang ada berpindah menyusun
 * gambar baru, bukan memudar. x dihitung dari tengah gambar, y dari baris atas (0..6).
 */
enum class Tone { Text, Accent, Dim }
data class Dot(val x: Float, val y: Float, val t: Tone)
data class Frame(val w: Int, val cells: List<Dot>, val label: String)
data class Move(val a: Dot, val sa: Float, val b: Dot, val sb: Float)

object Matrix {
    const val ROWS = 7

    // ASCII 32..126, lima kolom per huruf, bit terendah = baris atas (tabel 5x7 klasik LCD)
    private val font = (
        "0000000000 00005f0000 0007000700 147f147f14 242a7f2a12 2313086462 3649552250 0005030000 001c224100 0041221c00 " +
            "082a1c2a08 08083e0808 0050300000 0808080808 0060600000 2010080402 3e4141413e 00427f4000 4261514946 2141454b31 " +
            "1814127f10 2745454539 3c4a494930 0171090503 3649494936 064949291e 0036360000 0056360000 0814224100 1414141414 " +
            "0041221408 0201510906 324979413e 7e1111117e 7f49494936 3e41414122 7f4141221c 7f49494941 7f09090101 3e41415132 " +
            "7f0808087f 00417f4100 2040413f01 7f08142241 7f40404040 7f0204027f 7f0408107f 3e4141413e 7f09090906 3e4151215e " +
            "7f09192946 4649494931 01017f0101 3f4040403f 1f2040201f 7f2018207f 6314081463 0304780403 6151494543 00007f4141 " +
            "0204081020 41417f0000 0402010204 4040404040 0001020400 2054545478 7f48444438 3844444420 384444487f 3854545418 " +
            "087e090102 081454543c 7f08040478 00447d4000 2040443d00 007f102844 00417f4000 7c04180478 7c08040478 3844444438 " +
            "7c14141408 081414187c 7c08040408 4854545420 043f444020 3c4040207c 1c2040201c 3c4030403c 4428102844 0c5050503c " +
            "4464544c44 0008364100 00007f0000 0041360800 0804080408"
        ).split(' ').map { h -> List(5) { h.substring(it * 2, it * 2 + 2).toInt(16) } }

    private val icons = mapOf(
        "volume" to listOf("...#...", "..##..#", "####.#.", "####.#.", "####.#.", "..##..#", "...#..."),
        "muted" to listOf("...#...", "..##...", "####.#.#", "####..#.", "####.#.#", "..##...", "...#..."),
        "brightness" to listOf("...#...", ".#...#.", "..###..", "#.###.#", "..###..", ".#...#.", "...#..."),
    )

    private fun glyph(ch: Char): List<Int> {
        if (ch == ' ') return listOf(0, 0, 0)
        val cols = font.getOrElse(ch.code - 32) { font[31] }
        // Angka selalu lima kolom supaya jam tidak bergeser
        return if (ch.isDigit()) cols else cols.dropWhile { it == 0 }.dropLastWhile { it == 0 }
    }

    private fun textCells(s: String, x0: Int, tone: (Char) -> Tone): Pair<List<Dot>, Int> {
        val cells = ArrayList<Dot>()
        var x = 0
        for ((i, ch) in s.withIndex()) {
            if (i > 0) x++
            for (bits in glyph(ch)) {
                for (y in 0 until ROWS) if (bits shr y and 1 == 1) cells += Dot((x0 + x).toFloat(), y.toFloat(), tone(ch))
                x++
            }
        }
        return cells to x
    }

    private fun finish(cells: List<Dot>, w: Int, label: String) = Frame(w, cells.map { it.copy(x = it.x - w / 2) }, label)

    fun text(value: String, tone: Tone = Tone.Text): Frame {
        val s = Normalizer.normalize(value, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        val (cells, w) = textCells(s, 0) { if (it == ':') Tone.Accent else tone }
        return finish(cells, w, value)
    }

    /** Ikon, batang level, lalu angka persen. */
    fun level(icon: String, percent: Int, dimmed: Boolean = false): Frame {
        val steps = 24
        val lit = percent.coerceIn(0, 100) * steps / 100
        val base = if (dimmed) Tone.Dim else Tone.Text
        val cells = ArrayList<Dot>()
        icons[icon].orEmpty().forEachIndexed { y, row -> row.forEachIndexed { x, c -> if (c == '#') cells += Dot(x.toFloat(), y.toFloat(), base) } }
        for (i in 0 until steps) for (y in 2..4) cells += Dot((11 + i).toFloat(), y.toFloat(), if (i < lit && !dimmed) Tone.Accent else Tone.Dim)
        val label = "$percent"
        val (digits, _) = textCells(label, 11 + steps + 4 + 17 - (label.length * 6 - 1)) { base }
        return finish(cells + digits, 11 + steps + 4 + 17, "$percent persen")
    }

    private val byColumn = compareBy<Dot>({ it.x }, { it.y })

    /** Titik di sel yang sama diam; sisanya dipasangkan berurutan dari kiri, membelah atau menyatu kalau jumlahnya beda. */
    fun plan(from: List<Dot>, to: List<Dot>): List<Move> {
        val at = to.associateBy { it.x to it.y }
        val kept = HashSet<Pair<Float, Float>>()
        val moves = ArrayList<Move>()
        val loose = ArrayList<Dot>()
        for (c in from) {
            val k = c.x to c.y
            val same = at[k]
            if (same != null && kept.add(k)) moves += Move(c, 1f, same, 1f) else loose += c
        }
        val open = to.filter { (it.x to it.y) !in kept }.sortedWith(byColumn)
        loose.sortWith(byColumn)
        when {
            loose.isEmpty() -> open.mapTo(moves) { Move(it, 0f, it, 1f) }
            open.isEmpty() -> loose.mapTo(moves) { Move(it, 1f, it, 0f) }
            else -> maxOf(loose.size, open.size).let { n ->
                for (i in 0 until n) moves += Move(loose[i * loose.size / n], 1f, open[i * open.size / n], 1f)
            }
        }
        return moves
    }

    /** Kolom kiri berangkat lebih dulu, lalu melambat di tujuan. */
    fun progress(time: Float, x: Float, half: Float): Float {
        val spread = .35f
        val delay = if (half > 0) ((x + half) / (2 * half)).coerceIn(0f, 1f) * spread else 0f
        return 1 - (1 - ((time - delay) / (1 - spread)).coerceIn(0f, 1f)).pow(3)
    }

    fun snapshot(moves: List<Move>, time: Float, half: Float): List<Dot> = moves.mapNotNull { m ->
        val p = progress(time, m.b.x, half)
        if (m.sa + (m.sb - m.sa) * p < .5f) null
        else Dot(m.a.x + (m.b.x - m.a.x) * p, m.a.y + (m.b.y - m.a.y) * p, if (p < .5f) m.a.t else m.b.t)
    }
}

/** Lebar tetap; jarak titik mengecil sendiri kalau gambar tidak muat. */
@Composable
fun MatrixDisplay(frame: Frame, pitch: Dp, modifier: Modifier = Modifier, text: Color = palette.text, accent: Color = palette.accent, dim: Color = palette.track, align: Float = .5f) {
    val time = remember { Animatable(1f) }
    var moves by remember { mutableStateOf(Matrix.plan(emptyList(), frame.cells)) }
    var shown by remember { mutableStateOf(frame) }
    LaunchedEffect(frame) {
        if (frame == shown) return@LaunchedEffect
        val start = Matrix.snapshot(moves, time.value, shown.w / 2f)
        moves = Matrix.plan(start, frame.cells)
        shown = frame
        time.snapTo(0f)
        time.animateTo(1f, tween(450, easing = LinearEasing))
    }
    Canvas(modifier.fillMaxWidth().height(pitch * Matrix.ROWS).semantics { contentDescription = frame.label }) {
        val step = minOf(pitch.toPx(), size.width / (shown.w + 1))
        val half = shown.w / 2f
        // Sel dihitung dari tengah; align 0 = rata kiri, 1 = rata kanan
        val cx = (shown.w / 2) * step + (size.width - shown.w * step) * align
        val top = (size.height - step * Matrix.ROWS) / 2
        for (m in moves) {
            val p = Matrix.progress(time.value, m.b.x, half)
            val s = m.sa + (m.sb - m.sa) * p
            if (s <= 0) continue
            val color = when (if (p < .5f) m.a.t else m.b.t) { Tone.Text -> text; Tone.Accent -> accent; Tone.Dim -> dim }
            drawCircle(
                color, step * .4f * s,
                Offset(cx + (m.a.x + (m.b.x - m.a.x) * p + .5f) * step, top + (m.a.y + (m.b.y - m.a.y) * p + .5f) * step),
            )
        }
    }
}
