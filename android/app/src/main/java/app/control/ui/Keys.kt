package app.control.ui

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Tombol khusus: kode Linux untuk layar, urutan escape untuk terminal. */
enum class Key(val label: String, val code: Int, val seq: String) {
    Esc("Esc", 1, "\u001b"), Tab("Tab", 15, "\t"),
    Left("←", 105, "\u001b[D"), Down("↓", 108, "\u001b[B"), Up("↑", 103, "\u001b[A"), Right("→", 106, "\u001b[C"),
    Enter("Enter", 28, "\r"), Backspace("⌫", 14, "\u007f"), Delete("Del", 111, "\u001b[3~"),
    Home("Home", 102, "\u001b[H"), End("End", 107, "\u001b[F"), PgUp("PgUp", 104, "\u001b[5~"), PgDn("PgDn", 109, "\u001b[6~"),
}

/** Ctrl/Alt/Super dari baris tombol; berlaku untuk satu tombol berikutnya. */
class Mods {
    var ctrl by mutableStateOf(false)
    var alt by mutableStateOf(false)
    var shift by mutableStateOf(false)
    var meta by mutableStateOf(false)
    val any get() = ctrl || alt || shift || meta
    fun codes() = buildList { if (ctrl) add(29); if (alt) add(56); if (shift) add(42); if (meta) add(125) }
    fun clear() { ctrl = false; alt = false; shift = false; meta = false }
}

private val rows = listOf("1234567890-=" to 2, "qwertyuiop[]" to 16, "asdfghjkl;'`" to 30, "\\zxcvbnm,./" to 43)

/** Kode Linux sebuah karakter (layout US) untuk kombinasi seperti Ctrl+C. */
fun linuxCode(c: Char): Int? {
    if (c == ' ') return 57
    val l = c.lowercaseChar()
    for ((chars, start) in rows) chars.indexOf(l).let { if (it >= 0) return start + it }
    return null
}

/** Terapkan Ctrl/Alt ke teks terminal. */
fun terminalText(s: String, ctrl: Boolean, alt: Boolean): String {
    var out = s.replace('\n', '\r')
    if (ctrl && out.length == 1) {
        val c = out[0].uppercaseChar()
        if (c in '@'..'_') out = (c.code and 0x1f).toChar().toString() else if (c == ' ') out = "\u0000"
    }
    return if (alt) "\u001b$out" else out
}

/** Perubahan teks komposisi keyboard: jumlah hapus, lalu teks tambahan. */
fun composeDiff(old: String, new: String): Pair<Int, String> {
    val p = old.commonPrefixWith(new)
    return old.codePointCount(p.length, old.length) to new.substring(p.length)
}

/** View tak terlihat yang meneruskan ketikan keyboard HP apa adanya, tanpa autocorrect. */
class KeyCatcher(context: Context, private val onText: (String) -> Unit, private val onKey: (Key) -> Unit) : View(context) {
    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    private val imm = context.getSystemService(InputMethodManager::class.java)

    fun toggle() {
        val shown = rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true
        if (shown) hide() else {
            requestFocus()
            imm.showSoftInput(this, 0)
        }
    }

    fun hide() { imm.hideSoftInputFromWindow(windowToken, 0) }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            private var composing = ""
            private fun update(new: String) {
                val (del, add) = composeDiff(composing, new)
                repeat(del) { onKey(Key.Backspace) }
                if (add.isNotEmpty()) onText(add)
            }
            override fun setComposingText(text: CharSequence, pos: Int): Boolean {
                update(text.toString()); composing = text.toString(); return true
            }
            override fun finishComposingText(): Boolean { composing = ""; return true }
            override fun commitText(text: CharSequence, pos: Int): Boolean {
                update(text.toString()); composing = ""; return true
            }
            override fun deleteSurroundingText(before: Int, after: Int): Boolean {
                repeat(before.coerceAtMost(200)) { onKey(Key.Backspace) }; return true
            }
            override fun performEditorAction(action: Int): Boolean { onKey(Key.Enter); return true }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val key = when (keyCode) {
            KeyEvent.KEYCODE_DEL -> Key.Backspace
            KeyEvent.KEYCODE_FORWARD_DEL -> Key.Delete
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Key.Enter
            KeyEvent.KEYCODE_TAB -> Key.Tab
            KeyEvent.KEYCODE_ESCAPE -> Key.Esc
            KeyEvent.KEYCODE_DPAD_LEFT -> Key.Left
            KeyEvent.KEYCODE_DPAD_RIGHT -> Key.Right
            KeyEvent.KEYCODE_DPAD_UP -> Key.Up
            KeyEvent.KEYCODE_DPAD_DOWN -> Key.Down
            else -> null
        }
        if (key != null) { onKey(key); return true }
        val c = event.unicodeChar
        if (c != 0) { onText(String(Character.toChars(c))); return true }
        return super.onKeyDown(keyCode, event)
    }
}

/** Baris tombol yang tidak ada di keyboard HP. */
@Composable
fun KeyRow(mods: Mods, onKey: (Key) -> Unit, modifier: Modifier = Modifier, withMeta: Boolean = false, extra: @Composable () -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        extra()
        KeyCap("Esc") { onKey(Key.Esc) }
        KeyCap("Tab") { onKey(Key.Tab) }
        KeyCap("Ctrl", mods.ctrl) { mods.ctrl = !mods.ctrl }
        KeyCap("Alt", mods.alt) { mods.alt = !mods.alt }
        for (k in listOf(Key.Left, Key.Down, Key.Up, Key.Right)) KeyCap(k.label) { onKey(k) }
        KeyCap("Shift", mods.shift) { mods.shift = !mods.shift }
        if (withMeta) KeyCap("Super", mods.meta) { mods.meta = !mods.meta }
        for (k in listOf(Key.Enter, Key.Home, Key.End, Key.PgUp, Key.PgDn, Key.Delete)) KeyCap(k.label) { onKey(k) }
    }
}

@Composable
fun KeyCap(label: String, on: Boolean = false, onClick: () -> Unit) {
    val p = palette
    Box(
        Modifier.clickable(role = Role.Button, onClick = onClick).defaultMinSize(minWidth = 46.dp, minHeight = 44.dp).clip(RoundedCornerShape(8.dp))
            .background(if (on) p.accent else p.tile).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (on) p.onAccent else p.dim, style = Type.label) }
}
