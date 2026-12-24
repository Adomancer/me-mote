package app.control

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.control.claude.ClaudeState
import app.control.net.Connection
import app.control.net.ServerStore
import app.control.nonton.Player
import app.control.service.Notifier
import app.control.service.WatchService
import app.control.ui.LookState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var conn: Connection private set
    lateinit var claude: ClaudeState private set
    lateinit var look: LookState private set
    lateinit var player: Player private set
    lateinit var prefs: SharedPreferences private set
    var foreground = false
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("settings", MODE_PRIVATE)
        conn = Connection(this, ServerStore(this), scope)
        claude = ClaudeState(conn, scope)
        look = LookState(this, conn, scope)
        player = Player(this)
        Notifier(this).start()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                foreground = true
                conn.hold("ui")
                WatchService.sync(this@App)
            }

            override fun onStop(owner: LifecycleOwner) {
                foreground = false
                conn.release("ui")
            }
        })
    }
}

val Context.app get() = applicationContext as App

/** Operasi beres-beres saat meninggalkan tab; tidak masalah kalau koneksi sudah putus. */
fun App.closeQuietly(op: String) {
    scope.launch { runCatching { conn.call(op) } }
}
