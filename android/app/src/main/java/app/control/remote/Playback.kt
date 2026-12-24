package app.control.remote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.control.net.Connection
import app.control.net.Link
import app.control.net.Media
import app.control.net.OpException
import app.control.net.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

fun clockTime(sec: Int): String {
    val s = sec.coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Apa yang sedang diputar di laptop dan volumenya. Dipakai halaman Remote, Nonton, dan notifikasi pemutar. */
class Playback(private val conn: Connection, private val scope: CoroutineScope, private val onError: (String) -> Unit) {
    var media by mutableStateOf<Media?>(null); private set
    var second by mutableIntStateOf(0); private set
    var volume by mutableIntStateOf(0); private set
    var muted by mutableStateOf(false); private set
    /** Volume yang baru saja diubah; null lagi setelah sebentar. */
    var level by mutableStateOf<Int?>(null); private set
    private var readAt = 0L
    private var fade: Job? = null
    private val levels = Channel<Int>(Channel.CONFLATED)

    private fun took(m: Media?) { media = m; readAt = System.nanoTime(); second = m?.position ?: 0 }

    /** Detik berjalan sendiri di antara pembacaan, dan volume dikirim berurutan. */
    suspend fun run() = coroutineScope {
        launch { for (v in levels) runCatching { conn.call("action") { put("name", "volume"); put("arg", v) } } }
        while (true) {
            media?.takeIf { it.playing }?.let { second = it.position + ((System.nanoTime() - readAt) / 1_000_000_000).toInt() }
            delay(500)
        }
    }

    suspend fun poll() {
        while (true) {
            if (conn.link.value == Link.Online) {
                runCatching { took(conn.get("media")) }
                runCatching { conn.get<Status>("status").let { if (level == null) { volume = it.volume; muted = it.muted } } }
            }
            delay(4000)
        }
    }

    fun send(what: String, value: Int = 0) = scope.launch {
        try { took(conn.get("media") { put("do", what); put("value", value) }) } catch (e: OpException) { onError(e.message!!) }
    }

    fun loud(v: Int) {
        volume = v; muted = false; level = v
        levels.trySend(v)
        fade?.cancel()
        fade = scope.launch { delay(1200); level = null }
    }
    fun louder(step: Int) = loud((volume + step * 4).coerceIn(0, 100))
}
