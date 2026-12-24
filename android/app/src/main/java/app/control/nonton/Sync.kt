package app.control.nonton

import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

const val RATE = 48_000

/** Menerjemahkan nomor sampel di AudioTrack ke waktu laptop (mikrodetik). */
class SoundClock {
    private var offset: Double? = null

    /** Paket datang bergerombol, jadi selisihnya dihaluskan; lompatan sungguhan langsung diikuti. */
    @Synchronized
    fun wrote(frame: Long, at: Long) {
        val raw = at - frame * 1e6 / RATE
        val old = offset
        offset = if (old == null || abs(raw - old) > 80_000) raw else old + (raw - old) * .05
    }

    @Synchronized
    fun at(frame: Long): Long? = offset?.let { (it + frame * 1e6 / RATE).toLong() }
}

/** Seberapa telat paket dibanding yang tercepat, dan yang paling telat dalam 20 sampai 40 detik terakhir. Mikrodetik. */
class Lateness(private val span: Long = 20_000_000) {
    private var since = Long.MIN_VALUE
    private var fast = Long.MAX_VALUE
    private var fastBefore = Long.MAX_VALUE
    private var worstNow = 0L
    private var worstBefore = 0L
    val worst get() = maxOf(worstNow, worstBefore)

    /** Paket bercap waktu [at] (jam laptop) tiba pada [now] (jam HP). */
    fun of(at: Long, now: Long): Long {
        if (since == Long.MIN_VALUE) since = now
        if (now - since > span) {
            since = now
            fastBefore = fast; fast = Long.MAX_VALUE
            worstBefore = worstNow; worstNow = 0
        }
        fast = minOf(fast, now - at)
        val late = now - at - minOf(fast, fastBefore)
        worstNow = maxOf(worstNow, late)
        return late
    }
}

enum class Step { Hold, Play, Merge, Drop }

private const val MS = RATE / 1000L

/**
 * Menjaga cadangan suara cukup untuk paket yang paling telat belakangan ini, tidak lebih. Berlebih dipangkas
 * sedikit demi sedikit; setelah habis, diisi ulang sampai cukup. Satuan: sampel.
 */
class SoundBuffer(private val min: Long = 30 * MS, private val max: Long = 200 * MS) {
    var keep = min; private set
    private var filling = true
    private var held = 0L
    private var dropping = false
    private var low = Long.MAX_VALUE
    private var seen = 0L
    private var merge = 0

    /** Paket berisi [n] sampel datang [late] sampel terlambat, saat [left] sampel belum diputar. [worst] = keterlambatan terparah. */
    fun arrive(left: Long, n: Int, late: Long, worst: Long): Step {
        keep = (worst + 5 * MS).coerceIn(min, max)
        if (!filling && left <= 0) { filling = true; held = 0 }
        if (filling) {
            held += n
            if (held < keep + 10 * MS) return Step.Hold
            filling = false
            dropping = false
            restart()
            return Step.Play
        }
        if (left > keep + 200 * MS) dropping = true
        if (dropping) {
            if (left > keep + 20 * MS) return Step.Drop
            dropping = false
            restart()
        }
        low = minOf(low, left + late) // cadangan seandainya paket ini tepat waktu
        seen += n
        if (seen >= RATE) {
            merge = ((low - keep - 10 * MS) / n).toInt().coerceIn(0, 4)
            low = Long.MAX_VALUE
            seen = 0
        }
        if (merge > 0) { merge--; return Step.Merge }
        return Step.Play
    }

    private fun restart() { low = Long.MAX_VALUE; seen = 0; merge = 0 }
}

/** Dua paket berurutan dilebur menjadi satu, supaya memangkas delay tidak terdengar sebagai klik. */
fun blend(a: ShortArray, b: ShortArray): ShortArray {
    val frames = minOf(a.size, b.size) / 2
    val out = b.copyOf()
    for (i in 0 until frames * 2) {
        val t = (i / 2 + 1f) / (frames + 1)
        out[i] = (a[i] * (1 - t) + b[i] * t).toInt().toShort()
    }
    return out
}

// Tangkap layar, dekode, sampai tampil: gambar dilepas sebanyak ini lebih awal supaya pas dengan suaranya
private const val LEAD = 45_000L
private const val MAX_HOLD = 600_000L // suara macet: gambar tidak ikut macet. Cukup untuk earphone Bluetooth

/** Bolehkah frame bercap waktu [at] ditampilkan, kalau suara yang sedang terdengar berasal dari waktu [heard]. */
fun due(at: Long, newest: Long, heard: Long?) = at == 0L || heard == null || at <= heard + LEAD || newest - at > MAX_HOLD

/** Menahan gambar sampai suaranya terdengar; sekaligus meratakan jarak antar frame. add() dipanggil dari thread jaringan. */
class VideoQueue(private val clock: () -> Long?, private val out: (Boolean, ByteArray) -> Unit) {
    private class Picture(val key: Boolean, val at: Long, val data: ByteArray)

    private val waiting = LinkedBlockingDeque<Picture>()
    @Volatile private var newest = 0L
    @Volatile private var alive = true
    /** Untuk laporan: jumlah frame, dan yang tiba sesudah waktunya. */
    @Volatile var total = 0; private set
    @Volatile var behind = 0; private set
    private val net = Lateness()
    @Volatile private var fastest: Long? = null

    private val feeder = thread(name = "gambar") {
        while (alive) {
            val v = waiting.poll(100, TimeUnit.MILLISECONDS) ?: continue
            total++
            if (due(v.at, newest, now())) behind++
            else while (alive && !due(v.at, newest, now())) Thread.sleep(2)
            if (alive) out(v.key, v.data)
        }
    }

    /** Tanpa suara di HP, gambar tetap diratakan dengan cadangan kecil. */
    private fun now(): Long? = clock() ?: fastest?.let { System.nanoTime() / 1000 - it - LEAD - 25_000 }

    fun add(key: Boolean, at: Long, data: ByteArray) {
        val t = System.nanoTime() / 1000
        fastest = t - at - net.of(at, t)
        newest = at
        waiting.add(Picture(key, at, data))
    }

    fun close() { alive = false; feeder.join(300) }
}
