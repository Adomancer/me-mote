package app.control.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.control.App
import app.control.R
import app.control.app
import app.control.net.Media
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val CH_PLAY = "play"
private const val PLAY_ID = 2
private const val STOP = "stop"

/** Menjaga suara laptop tetap diputar saat layar HP mati, dengan tombol jeda di layar kunci dan earphone. */
class PlayService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var job: Job? = null
    private lateinit var session: MediaSession
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var wifi: WifiManager.WifiLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CH_PLAY, "Nonton", NotificationManager.IMPORTANCE_LOW))
        val play = app.player.playback
        session = MediaSession(this, "me-mote").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { play.send("play") }
                override fun onPause() { play.send("pause") }
                override fun onStop() = app.player.stop("Mode Nonton dihentikan")
                override fun onSeekTo(pos: Long) { play.send("to", (pos / 1000).toInt()) }
                override fun onSkipToNext() { play.send("by", 10) }
                override fun onSkipToPrevious() { play.send("by", -10) }
                override fun onCustomAction(action: String, extras: android.os.Bundle?) { if (action == STOP) app.player.stop("Mode Nonton dihentikan") }
            })
            isActive = true
        }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "me-mote:nonton").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION") // penggantinya hanya berlaku saat layar HP menyala
        wifi = applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "me-mote:nonton").apply { setReferenceCounted(false) }
    }

    @android.annotation.SuppressLint("WakelockTimeout") // dilepas saat mode Nonton berhenti
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(this, PLAY_ID, show(app.player.playback.media), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (!app.player.active) { stopSelf(); return START_NOT_STICKY }
        app.conn.hold("play")
        wake.acquire()
        wifi.acquire()
        job = job ?: scope.launch {
            snapshotFlow { app.player.playback.media }.collect { getSystemService(NotificationManager::class.java).notify(PLAY_ID, show(it)) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        session.release()
        wake.release()
        wifi.release()
        app.conn.release("play")
    }

    private fun show(m: Media?): Notification {
        val title = m?.title?.ifBlank { null } ?: "Suara laptop"
        session.setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).putString(MediaMetadata.METADATA_KEY_ARTIST, m?.artist.orEmpty())
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (m != null && m.length > 0) m.length * 1000L else -1).build(),
        )
        val seek = if (m?.seek == true) PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS else 0
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or seek)
                .setState(
                    if (m?.playing == false) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING,
                    (m?.position ?: 0) * 1000L, if (m?.playing == true) 1f else 0f, SystemClock.elapsedRealtime(),
                )
                .addCustomAction(STOP, "Berhenti", R.drawable.ic_stop).build(),
        )
        return Notification.Builder(this, CH_PLAY)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(m?.artist?.ifBlank { null } ?: "Dari ${app.conn.server?.name ?: "laptop"}")
            .setContentIntent(openSession(this, null, null))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken))
            .setOngoing(true)
            .build()
    }

    companion object {
        /** Samakan service dengan keadaan pemutar. Dinyalakan hanya saat app di depan. */
        fun sync(app: App) {
            val intent = Intent(app, PlayService::class.java)
            if (app.player.active && app.player.keep) ContextCompat.startForegroundService(app, intent) else app.stopService(intent)
        }
    }
}
