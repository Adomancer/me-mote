package app.control.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.get
import androidx.core.graphics.scale
import app.control.R
import app.control.net.Connection
import app.control.net.Look
import app.control.net.json
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Peran warna me-shell: permukaan dan teks hampir netral, satu aksen yang hanya menandai yang aktif. */
@Immutable
data class Palette(
    val bg: Color, val low: Color, val tile: Color, val raised: Color, val track: Color,
    val text: Color, val dim: Color, val faint: Color, val accent: Color, val onAccent: Color, val error: Color,
) {
    val light get() = bg.luminance() > .5f

    companion object {
        // Fallback amber milik me-shell
        val fallback = from(emptyMap())

        private fun neutral(c: Color): Color {
            val hsl = FloatArray(3)
            ColorUtils.colorToHSL(argb(c), hsl)
            hsl[1] *= .2f
            return Color(ColorUtils.HSLToColor(hsl))
        }

        private fun argb(c: Color) = android.graphics.Color.rgb((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())

        fun from(m: Map<String, String>): Palette {
            fun raw(k: String, d: Long): Color = m[k]?.let { v -> runCatching { Color(android.graphics.Color.parseColor(v)) }.getOrNull() } ?: Color(d)
            fun n(k: String, d: Long) = neutral(raw(k, d))
            return Palette(
                bg = n("surface", 0xFF18120C), low = n("surfaceContainerLowest", 0xFF130D07), tile = n("surfaceContainer", 0xFF251E17),
                raised = n("surfaceContainerHigh", 0xFF302921), track = n("surfaceContainerHighest", 0xFF3B332B),
                text = n("text", 0xFFEEE0D4), dim = n("textDim", 0xFFD4C4B5), faint = n("outline", 0xFF9C8E80),
                accent = raw("primary", 0xFFF8BB71), onAccent = raw("primaryText", 0xFF472A00), error = raw("error", 0xFFFFB4AB),
            )
        }
    }
}

/** Tampilan laptop terakhir yang diketahui, disimpan supaya beranda langsung benar walau laptop mati. */
class LookState(private val context: Context, private val conn: Connection, scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("look", Context.MODE_PRIVATE)
    private val file = File(context.filesDir, "wallpaper.jpg")
    var palette by mutableStateOf(prefs.getString("colors", null)?.let { Palette.from(json.decodeFromString(it)) } ?: Palette.fallback)
        private set
    var wallpaper by mutableStateOf<ImageBitmap?>(null)
        private set

    /** Wallpaper terang digelapkan lebih kuat supaya jam putih selalu terbaca. */
    var scrim by mutableFloatStateOf(.3f)
        private set

    private fun show(b: Bitmap) {
        val c = b.scale(8, 8).let { s -> (0 until 64).map { ColorUtils.calculateLuminance(s[it % 8, it / 8]) }.average() }.toFloat()
        scrim = (.12f + c * .75f).coerceAtMost(.6f)
        wallpaper = b.asImageBitmap()
    }

    init {
        scope.launch { if (file.exists()) withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path) }?.let(::show) }
        scope.launch { conn.hello.collect { h -> h.look?.let { launch { use(it) } } } }
        scope.launch { conn.frames.collect { f -> if (f.t == "look") f.look?.let { launch { use(it) } } } }
    }

    private suspend fun use(l: Look) {
        l.colors?.let {
            palette = Palette.from(it)
            prefs.edit { putString("colors", json.encodeToString(it)) }
        }
        if (l.wallpaper == null || (l.wallpaper == prefs.getString("wallpaper", null) && file.exists())) return
        runCatching {
            val b64: String = conn.get("wallpaper")
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val img = withContext(Dispatchers.IO) { file.writeBytes(bytes); BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
            show(img)
            prefs.edit { putString("wallpaper", l.wallpaper) }
        }
    }
}

private val LocalPalette = staticCompositionLocalOf { Palette.fallback }
val palette: Palette @Composable @ReadOnlyComposable get() = LocalPalette.current

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, vararg w: Int) = FontFamily(w.map { Font(res, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })
val Sans = variable(R.font.space_grotesk, 400, 500, 600)
val MonoFamily = variable(R.font.jetbrains_mono, 400, 600)

/** Skala huruf. Angka selalu rata (tnum) seperti di me-shell. */
object Type {
    private fun s(size: Int, line: Int, w: Int = 400) =
        TextStyle(fontFamily = Sans, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(w), fontFeatureSettings = "tnum")
    val title = s(28, 34, 500)
    val ask = s(21, 28, 500)
    val head = s(17, 23, 500)
    val body = s(16, 25)
    val label = s(15, 20, 500)
    val small = s(13, 18)
    val code = TextStyle(fontFamily = MonoFamily, fontSize = 12.5.sp, lineHeight = 19.sp)
}

@Composable
fun ControlTheme(p: Palette, content: @Composable () -> Unit) {
    MaterialTheme(darkColorScheme(primary = p.accent, onPrimary = p.onAccent, surface = p.bg, onSurface = p.text, background = p.bg, error = p.error)) {
        CompositionLocalProvider(
            LocalPalette provides p,
            LocalContentColor provides p.text,
            LocalTextStyle provides Type.body,
            LocalTextSelectionColors provides TextSelectionColors(p.accent, p.accent.copy(alpha = .3f)),
            LocalIndication provides PressIndication,
            content = content,
        )
    }
}
