package app.control.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import androidx.core.content.edit
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

class OpException(val code: String, message: String) : Exception(message)

enum class Link { Unpaired, Offline, Connecting, Online }

/**
 * Satu WebSocket ke daemon. Hidup selama ada yang membutuhkannya (UI atau service notifikasi),
 * dan menyambung sendiri setelah putus. Dipakai dari main thread.
 */
class Connection(context: Context, private val store: ServerStore, private val scope: CoroutineScope) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val _link = MutableStateFlow(Link.Unpaired)
    val link: StateFlow<Link> = _link
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** Bagian opsional yang dipakai laptop ini ("claude", "antigravity"). Diingat supaya tampilan tidak berubah saat laptop mati. */
    private val _features = MutableStateFlow<Set<String>>(prefs.getStringSet("features", null)?.toSet() ?: emptySet())
    val features: StateFlow<Set<String>> = _features
    private val _live = MutableStateFlow<List<Live>>(emptyList())
    val live: StateFlow<List<Live>> = _live
    private val _frames = MutableSharedFlow<Frame>(extraBufferCapacity = 4096)
    val frames: SharedFlow<Frame> = _frames
    private val _hello = MutableSharedFlow<Hello>(replay = 1)
    val hello: SharedFlow<Hello> = _hello

    /** Dipanggil dari thread jaringan. */
    @Volatile var onVideo: ((key: Boolean, at: Long, data: ByteArray) -> Unit)? = null
    @Volatile var onAudio: ((at: Long, pcm: ByteArray) -> Unit)? = null
    @Volatile var onTerminal: ((ByteArray) -> Unit)? = null

    var server: Server? = store.load()
        private set

    private val holders = mutableSetOf<String>()
    private var socket: WebSocket? = null
    private var retry: Job? = null
    private var pulse: Job? = null
    private var attempts = 0
    private val ids = AtomicInteger()
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<JsonElement>>()

    private val busy get() = "ui" in holders || "play" in holders

    /**
     * Periksa koneksi: tiap 15 detik saat app dilihat atau suara laptop diputar, tiap 4 menit di latar belakang supaya radio HP dan Tailscale bisa tidur.
     * Izin dan notifikasi tetap langsung sampai karena laptop yang mengirimnya.
     */
    private fun watchPulse() {
        pulse?.cancel()
        pulse = scope.launch {
            while (true) {
                if (_link.value == Link.Online) {
                    val quiet = !busy
                    val ws = socket
                    try { call("ping", 10_000) { put("quiet", quiet) } } catch (e: OpException) {
                        if (e.code == "timeout" && ws === socket) reconnect()
                    }
                }
                delay(if (busy) 15_000 else 240_000)
            }
        }
    }

    init {
        if (server != null) _link.value = Link.Offline
        context.getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                private var last: Network? = null
                override fun onAvailable(network: Network) {
                    val changed = last != null && last != network
                    last = network
                    // Pindah WiFi/seluler: socket lama biasanya sudah mati, jangan tunggu timeout
                    scope.launch { if (changed || _link.value != Link.Online) reconnect() }
                }
            })
    }

    fun hold(who: String) {
        holders += who
        watchPulse()
        if (socket == null) reconnect()
    }

    fun release(who: String) {
        holders -= who
        if (holders.isEmpty()) { pulse?.cancel(); drop() } else watchPulse()
    }

    private fun drop() {
        retry?.cancel()
        socket?.cancel()
        lost(null)
    }

    fun reconnect() {
        retry?.cancel()
        socket?.cancel()
        socket = null
        val s = server ?: return
        if (holders.isEmpty()) return
        _link.value = Link.Connecting
        socket = open(s.host, s.port, buildJsonObject { put("op", "auth"); put("token", s.token) }) { result ->
            result.onSuccess { online(it) }
                .onFailure { if ((it as? OpException)?.code == "auth") unpair() }
        }
    }

    suspend fun pair(host: String, port: Int, name: String, code: String) {
        require(Server.isAllowedHost(host)) { "Alamat ini bukan IP Tailscale" }
        retry?.cancel()
        socket?.cancel()
        socket = null
        val done = CompletableDeferred<Hello>()
        _link.value = Link.Connecting
        val first = buildJsonObject {
            put("op", "pair"); put("code", code); put("name", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        }
        socket = open(host, port, first) { r -> r.fold(done::complete, done::completeExceptionally) }
        try {
            val hello = withTimeout(12_000) { done.await() }
            val s = Server(host, port, hello.name.ifEmpty { name }, checkNotNull(hello.token))
            store.save(s)
            server = s
            online(hello)
        } catch (e: Exception) {
            socket?.cancel()
            socket = null
            _link.value = if (server == null) Link.Unpaired else Link.Offline
            if (server != null) reconnect()
            throw if (e is TimeoutCancellationException) Exception("Laptop tidak menjawab") else e
        }
    }

    fun unpair() {
        store.save(null)
        server = null
        drop()
        _live.value = emptyList()
        useFeatures(emptySet())
        _link.value = Link.Unpaired
    }

    private fun online(h: Hello) {
        attempts = 0
        _live.value = h.sessions
        useFeatures(h.features)
        _link.value = Link.Online
        watchPulse()
        _hello.tryEmit(h)
    }

    private fun useFeatures(f: Set<String>) {
        prefs.edit { putStringSet("features", f) }
        _features.value = f
    }

    private fun lost(ws: WebSocket?) {
        if (ws != null && ws !== socket) return
        socket = null
        waiting.values.forEach { it.completeExceptionally(OpException("offline", "Koneksi terputus")) }
        waiting.clear()
        if (_link.value == Link.Unpaired) return
        _link.value = Link.Offline
        if (holders.isEmpty() || server == null) return
        val wait = (1000L shl attempts.coerceAtMost(5)).coerceAtMost(30_000)
        attempts++
        retry = scope.launch { delay(wait); reconnect() }
    }

    private fun open(host: String, port: Int, first: JsonElement, onAuth: (Result<Hello>) -> Unit): WebSocket {
        var authed = false
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(first.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val f = runCatching { json.decodeFromString<Frame>(text) }.getOrNull() ?: return
                scope.launch {
                    if (webSocket !== socket) return@launch
                    if (!authed) {
                        authed = f.ok
                        onAuth(
                            if (f.ok && f.data != null) runCatching { json.decodeFromJsonElement<Hello>(f.data) }
                            else Result.failure(OpException(f.code ?: "error", f.error ?: "Ditolak")),
                        )
                        return@launch
                    }
                    when (f.t) {
                        "res" -> waiting.remove(f.id)?.let {
                            if (f.ok) it.complete(f.data ?: JsonNull)
                            else it.completeExceptionally(OpException(f.code ?: "error", f.error ?: "Gagal"))
                        }
                        else -> {
                            if (f.t == "live") _live.value = f.sessions
                            _frames.emit(f)
                        }
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (bytes.size < 2) return
                val b = bytes.toByteArray()
                when (b[0]) {
                    CH_VIDEO -> {
                        val timed = b[1].toInt() and 2 != 0
                        if (timed && b.size < 10) return
                        onVideo?.invoke(b[1].toInt() and 1 != 0, if (timed) ByteBuffer.wrap(b, 2, 8).long else 0, b.copyOfRange(if (timed) 10 else 2, b.size))
                    }
                    CH_AUDIO -> if (b.size > 9) onAudio?.invoke(ByteBuffer.wrap(b, 1, 8).long, b.copyOfRange(9, b.size))
                    CH_TERM -> onTerminal?.invoke(b.copyOfRange(1, b.size))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = ended(webSocket, null)
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = ended(webSocket, t)

            private fun ended(ws: WebSocket, t: Throwable?) {
                scope.launch {
                    if (ws !== socket) return@launch
                    if (!authed) onAuth(Result.failure(Exception("Laptop tidak bisa dihubungi", t)))
                    lost(ws)
                }
            }
        }
        return http.newWebSocket(Request.Builder().url("ws://$host:$port/ws").build(), listener)
    }

    /** Kirim operasi dan tunggu jawabannya. Melempar [OpException] kalau gagal atau koneksi putus. */
    suspend fun call(op: String, timeout: Long = 30_000, args: JsonObjectBuilder.() -> Unit = {}): JsonElement {
        val ws = socket?.takeIf { _link.value == Link.Online } ?: throw OpException("offline", "Laptop tidak terhubung")
        val id = ids.incrementAndGet()
        val wait = CompletableDeferred<JsonElement>()
        waiting[id] = wait
        try {
            ws.send(buildJsonObject { args(); put("op", op); put("id", id) }.toString())
            return withTimeout(timeout) { wait.await() }
        } catch (e: TimeoutCancellationException) {
            throw OpException("timeout", "Laptop terlalu lama menjawab")
        } finally {
            waiting.remove(id)
        }
    }

    suspend inline fun <reified T> get(op: String, noinline args: JsonObjectBuilder.() -> Unit = {}): T =
        json.decodeFromJsonElement(call(op, args = args))

    fun input(args: JsonObjectBuilder.() -> Unit) {
        socket?.send(buildJsonObject { args(); put("op", "input") }.toString())
    }

    fun terminal(data: ByteArray) {
        socket?.send((byteArrayOf(CH_TERM) + data).toByteString())
    }
}
