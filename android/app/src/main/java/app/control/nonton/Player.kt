package app.control.nonton

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import app.control.App
import app.control.closeQuietly
import app.control.net.Link
import app.control.net.OpException
import app.control.remote.Playback
import app.control.screen.Decoder
import app.control.service.PlayService
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put

/** Suara keluar di mana. Nilai [id] sama dengan daemon/src/nonton.ts. */
enum class Out(val id: String) { Phone("hp"), Both("dua"), Laptop("laptop") }

/**
 * Mode Nonton: gambar dan suara laptop diputar di HP. Milik App, bukan halaman, supaya suara tetap jalan
 * saat layar HP mati dan app terkunci. Dipakai dari main thread.
 */
class Player(private val app: App) {
    private data class Stage(val on: Boolean = false, val surface: Surface? = null, val visible: Boolean = false, val film: Boolean, val attempt: Int = 0)

    private val conn = app.conn
    private val audio = app.getSystemService(AudioManager::class.java)
    /** Wi-Fi tanpa jeda hemat daya selama gambar ditonton; jeda itu menambah puluhan ms. */
    private val wifi = app.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "me-mote:gambar").apply { setReferenceCounted(false) }
    private val stage = MutableStateFlow(Stage(film = app.prefs.getBoolean("nonton.film", true)))
    private var speaker: Speaker? = null
    @Volatile private var shown: VideoQueue? = null
    private var follow: Job? = null
    private var resume = false

    var active by mutableStateOf(false); private set
    var ready by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null); private set
    /** Kesalahan sesaat, ditampilkan lalu dihapus halaman. */
    var notice by mutableStateOf<String?>(null)
    var ratio: ((Int, Int) -> Unit)? = null

    var out by mutableStateOf(Out.entries.find { it.id == app.prefs.getString("nonton.out", null) } ?: Out.Phone); private set
    var dim by mutableStateOf(app.prefs.getBoolean("nonton.dim", false)); private set
    var film by mutableStateOf(stage.value.film); private set
    var keep by mutableStateOf(app.prefs.getBoolean("nonton.keep", true)); private set

    val playback = Playback(conn, app.scope) { notice = it }

    init {
        app.scope.launch { combine(stage, conn.link) { s, l -> s to l }.distinctUntilChanged().collectLatest { (s, l) -> run(s, l) } }
        app.scope.launch {
            conn.frames.collect { f ->
                if (!active) return@collect
                if (f.t == "nonton") if (f.state == "taken") end("Laptop dipakai dari perangkat lain") else notice = f.message
                if (f.t == "screen" && f.state == "error") problem = f.message ?: "Gambar berhenti"
            }
        }
    }

    fun start() {
        problem = null
        if (active) { stage.update { it.copy(attempt = it.attempt + 1) }; return }
        active = true
        follow = app.scope.launch { launch { playback.run() }; playback.poll() }
        route()
        PlayService.sync(app)
        stage.update { it.copy(on = true, attempt = it.attempt + 1) }
    }

    fun stop(why: String? = null) { if (active) { app.closeQuietly("nonton.stop"); end(why) } }

    private fun end(why: String?) {
        active = false
        problem = why
        stage.update { it.copy(on = false) }
        follow?.cancel()
        route()
        PlayService.sync(app)
    }

    fun surface(s: Surface?) = stage.update { it.copy(surface = s) }

    fun visible(on: Boolean) {
        stage.update { it.copy(visible = on) }
        if (!on && active && !keep) pause()
    }

    fun choose(out: Out = this.out, dim: Boolean = this.dim) {
        this.out = out
        this.dim = dim
        app.prefs.edit { putString("nonton.out", out.id); putBoolean("nonton.dim", dim) }
        if (!active) return
        route()
        app.scope.launch { try { conn.call("nonton.set") { wants() } } catch (e: OpException) { notice = e.message } }
    }

    fun quality(film: Boolean) {
        this.film = film
        app.prefs.edit { putBoolean("nonton.film", film) }
        stage.update { it.copy(film = film) }
    }

    fun background(on: Boolean) {
        keep = on
        app.prefs.edit { putBoolean("nonton.keep", on) }
        PlayService.sync(app)
    }

    fun pause() { if (playback.media != null) playback.send("pause") }

    private fun JsonObjectBuilder.wants() { put("out", out.id); put("dim", dim) }

    private suspend fun run(s: Stage, link: Link) {
        ready = false
        if (link == Link.Unpaired && active) return end("HP ini belum terhubung")
        if (!s.on || link != Link.Online) return
        val screen = s.surface?.takeIf { s.visible && it.isValid }
        val decoder = screen?.let { surface ->
            runCatching { Decoder(surface) { w, h -> app.scope.launch { ratio?.invoke(w, h); ready = true } } }
                .getOrElse { problem = "Dekoder video gagal: ${it.message}"; null }
        }
        val pictures = decoder?.let { d -> VideoQueue({ speaker?.heard() }, d::feed) }
        shown = pictures
        conn.onVideo = pictures?.let { q -> q::add }
        if (decoder != null) wifi.acquire()
        try {
            if (decoder == null) conn.call("screen.stop")
            conn.call("nonton.start") { wants(); put("quality", if (s.film) "film" else "film-hemat"); put("video", decoder != null) }
            awaitCancellation()
        } catch (e: OpException) {
            if (e.code != "offline") problem = e.message
        } finally {
            conn.onVideo = null
            if (wifi.isHeld) wifi.release()
            pictures?.close()
            decoder?.release()
        }
    }

    /** Kelancaran dicatat di log daemon: log app disembunyikan sebagian merek HP. */
    private fun report(sound: String) {
        val v = shown?.let { ", gambar ${it.total}, terlambat ${it.behind}" }.orEmpty()
        app.scope.launch { runCatching { conn.call("nonton.stat") { put("text", sound + v) } } }
    }

    /** Nyalakan atau matikan pemutar suara di HP sesuai pilihan. */
    private fun route() {
        val on = active && out != Out.Laptop
        if (on == (speaker != null)) return
        if (on) {
            speaker = Speaker(::report).also { conn.onAudio = it::feed }
            audio.requestAudioFocus(focus)
            ContextCompat.registerReceiver(app, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        } else {
            conn.onAudio = null
            speaker?.close()
            speaker = null
            resume = false
            audio.abandonAudioFocusRequest(focus)
            app.unregisterReceiver(unplugged)
        }
    }

    // Telepon masuk atau app lain memutar suara: video di laptop ikut dijeda
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(Speaker.attributes)
        .setOnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    resume = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT && playback.media?.playing == true
                    pause()
                }
                AudioManager.AUDIOFOCUS_GAIN -> if (resume) { resume = false; playback.send("play") }
            }
        }.build()

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pause()
    }
}
