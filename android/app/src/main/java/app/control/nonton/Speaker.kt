package app.control.nonton

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val FRAME = 4 // stereo 16 bit
private const val MAX_QUEUE = 400

/** Memutar suara laptop dengan delay sekecil mungkin. Waktu suara yang sedang terdengar menjadi jam untuk gambar. */
class Speaker(private val report: (String) -> Unit) {
    private class Packet(val at: Long, val came: Long, val data: ByteArray)

    private val queue = LinkedBlockingQueue<Packet>()
    private val clock = SoundClock()
    private val buffer = SoundBuffer()
    private val net = Lateness()
    private val stamp = AudioTimestamp()
    private val track = AudioTrack.Builder()
        .setAudioAttributes(attributes)
        .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
        .setBufferSizeInBytes(RATE / 2 * FRAME)
        .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build().apply {
            // Bawaannya AudioTrack diam sampai seluruh buffer penuh, padahal isinya sengaja dijaga sedikit
            if (Build.VERSION.SDK_INT >= 31) setStartThresholdInFrames(1) else setBufferSizeInFrames(RATE / 20)
        }
    @Volatile private var alive = true
    @Volatile private var started = false
    @Volatile private var written = 0L
    private var lag = 0L
    private val held = ArrayDeque<Packet>()
    private var merging: ShortArray? = null
    private var logged = 0L
    private var dry = 0

    private val player = thread(name = "suara") {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        track.play()
        while (alive) try {
            play(queue.poll(50, TimeUnit.MILLISECONDS) ?: continue)
        } catch (e: IllegalStateException) {
            Log.w("me-mote", "suara", e)
        }
        track.release()
    }

    /** Dipanggil dari thread jaringan. */
    fun feed(at: Long, pcm: ByteArray) { if (queue.size < MAX_QUEUE) queue.add(Packet(at, System.nanoTime() / 1000, pcm)) }

    private fun play(p: Packet) {
        val left = written - head()
        val late = net.of(p.at, p.came)
        when (buffer.arrive(left, p.data.size / FRAME, late * RATE / 1_000_000, net.worst * RATE / 1_000_000)) {
            Step.Hold -> { if (held.isEmpty()) dry++; held.add(p) }
            Step.Drop -> merging = null
            Step.Merge -> { val pcm = p.shorts(); merging = merging?.let { blend(it, pcm) } ?: pcm }
            Step.Play -> {
                while (true) held.removeFirstOrNull()?.let { write(it.shorts(), it.at) } ?: break
                write(p.shorts(), p.at)
            }
        }
        if (p.at - logged > 10_000_000) {
            logged = p.at
            report("sisa ${left * 1000 / RATE} ms, cadangan ${buffer.keep * 1000 / RATE} ms, telat ${net.worst / 1000} ms, keluaran ${lag * 1000 / RATE} ms, putus $dry")
        }
    }

    private fun Packet.shorts() = ShortArray(data.size / 2).also { ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }

    private fun write(pcm: ShortArray, at: Long) {
        val out = merging?.let { blend(it, pcm) } ?: pcm
        merging = null
        clock.wrote(written, at)
        val n = track.write(out, 0, out.size, AudioTrack.WRITE_BLOCKING)
        check(n >= 0) { "AudioTrack $n" }
        written += n / 2
        started = true
    }

    private fun head() = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL

    /** Waktu laptop dari suara yang sedang terdengar, termasuk delay earphone Bluetooth; null sebelum mulai. */
    @Synchronized
    fun heard(): Long? {
        if (!started || !alive) return null
        return try {
            val now = System.nanoTime()
            val head = head()
            if (track.getTimestamp(stamp) && now - stamp.nanoTime in 0..1_000_000_000)
                lag = (head - stamp.framePosition - (now - stamp.nanoTime) * RATE / 1_000_000_000).coerceIn(0, RATE.toLong())
            clock.at((head - lag).coerceAtMost(written))
        } catch (_: IllegalStateException) { null }
    }

    fun close() { alive = false; player.join(500) }

    companion object {
        val attributes: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    }
}
