package app.control.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import app.control.App
import app.control.MainActivity
import app.control.R
import app.control.app
import app.control.net.Link
import app.control.net.Live
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val CH_ALERT = "alert"
private const val CH_WATCH = "watch"
private const val WATCH_ID = 1

fun openSession(context: Context, session: String?, cwd: String?): PendingIntent = PendingIntent.getActivity(
    context, session?.hashCode() ?: 0,
    Intent(context, MainActivity::class.java).putExtra("session", session).putExtra("cwd", cwd)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

/** Notifikasi saat Claude butuh izin, selesai, atau error, termasuk yang terjadi selagi HP terputus. */
class Notifier(private val app: App) {
    private val nm = app.getSystemService(NotificationManager::class.java)
    private val asking = mutableSetOf<String>()

    fun start() {
        app.scope.launch {
            app.conn.features.collect { f ->
                if ("claude" in f) {
                    nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Claude", NotificationManager.IMPORTANCE_HIGH))
                    nm.createNotificationChannel(NotificationChannel(CH_WATCH, "Koneksi laptop", NotificationManager.IMPORTANCE_MIN))
                }
                if (app.foreground) WatchService.sync(app)
            }
        }
        app.scope.launch {
            app.conn.frames.collect { f ->
                when (f.t) {
                    "notify" -> {
                        if (f.kind == "perm") asking += f.s
                        post(f.s, f.title, f.body, app.conn.live.value.find { it.id == f.s }?.cwd)
                    }
                    "live" -> { clearAnswered(f.sessions); seen(f.sessions) }
                }
            }
        }
        app.scope.launch {
            app.conn.hello.collect { h ->
                clearAnswered(h.sessions)
                val last = app.prefs.getLong("seen", Long.MAX_VALUE) // jam laptop, supaya selisih jam tidak berpengaruh
                for (s in h.sessions) {
                    if (s.pending > 0 && asking.add(s.id)) post(s.id, "Claude menunggu jawabanmu", s.title, s.cwd)
                    else if (s.state == "idle" && s.finishedAt > last) post(s.id, s.title.ifEmpty { "Claude" }, "Selesai", s.cwd)
                }
                seen(h.sessions)
            }
        }
    }

    private fun seen(sessions: List<Live>) {
        val latest = maxOf(sessions.maxOfOrNull { it.finishedAt.toLong() } ?: 0, app.prefs.getLong("seen", 0))
        app.prefs.edit { putLong("seen", latest) }
    }

    private fun clearAnswered(live: List<Live>) {
        val pending = live.filter { it.pending > 0 }.map { it.id }.toSet()
        (asking - pending).forEach { nm.cancel(it, 0) }
        asking.retainAll(pending)
    }

    private fun post(session: String, title: String, body: String, cwd: String?) {
        if (app.foreground && app.claude.chat?.id == session) return
        nm.notify(
            session, 0,
            NotificationCompat.Builder(app, CH_ALERT)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(openSession(app, session, cwd))
                .setAutoCancel(true)
                .build(),
        )
    }
}

/** Menjaga koneksi saat app ditutup supaya notifikasi tetap masuk. */
class WatchService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, WATCH_ID, notification(app.conn.link.value), type)
        app.conn.hold("watch")
        job = job ?: scope.launch {
            app.conn.link.collect {
                if (it == Link.Unpaired) stopSelf()
                else getSystemService(NotificationManager::class.java).notify(WATCH_ID, notification(it))
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        app.conn.release("watch")
    }

    private fun notification(link: Link): Notification = NotificationCompat.Builder(this, CH_WATCH)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle(if (link == Link.Online) "Terhubung ke ${app.conn.server?.name}" else "Mencari laptop…")
        .setContentIntent(openSession(this, null, null))
        .setOngoing(true)
        .build()

    companion object {
        /** Koneksi latar belakang hanya untuk notifikasi Claude. */
        fun enabled(app: App) = "claude" in app.conn.features.value && app.prefs.getBoolean("watch", true)

        /** Samakan service dengan setelan. Hanya dipanggil saat app di depan. */
        fun sync(app: App) {
            val allowed = Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            val intent = Intent(app, WatchService::class.java)
            if (enabled(app) && allowed && app.conn.server != null) ContextCompat.startForegroundService(app, intent)
            else app.stopService(intent)
        }
    }
}
