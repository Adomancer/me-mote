package app.control.screen

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import kotlin.concurrent.thread

/** Dekoder H.264 latensi rendah ke Surface. feed() dipanggil dari thread jaringan. */
class Decoder(surface: Surface, private val onSize: (Int, Int) -> Unit) {
    private val codec = MediaCodec.createDecoderByType("video/avc")
    @Volatile private var alive = true
    private var needKey = true

    init {
        codec.configure(
            MediaFormat.createVideoFormat("video/avc", 1920, 1080).apply {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }, surface, null, 0,
        )
        codec.start()
    }

    private val drain = thread(name = "decoder") {
        val info = MediaCodec.BufferInfo()
        try {
            while (alive) {
                val i = codec.dequeueOutputBuffer(info, 20_000)
                if (i >= 0) codec.releaseOutputBuffer(i, true)
                else if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) codec.outputFormat.let {
                    val w = if (it.containsKey("crop-right")) it.getInteger("crop-right") - it.getInteger("crop-left") + 1 else it.getInteger(MediaFormat.KEY_WIDTH)
                    val h = if (it.containsKey("crop-bottom")) it.getInteger("crop-bottom") - it.getInteger("crop-top") + 1 else it.getInteger(MediaFormat.KEY_HEIGHT)
                    onSize(w, h)
                }
            }
        } catch (_: IllegalStateException) { // codec dilepas
        }
    }

    @Synchronized
    fun feed(key: Boolean, data: ByteArray) {
        if (!alive || (needKey && !key)) return
        try {
            val i = codec.dequeueInputBuffer(30_000)
            if (i < 0) { needKey = true; return } // dekoder tertinggal: lanjut dari keyframe berikutnya
            codec.getInputBuffer(i)!!.put(data)
            codec.queueInputBuffer(i, 0, data.size, System.nanoTime() / 1000, 0)
            needKey = false
        } catch (_: IllegalStateException) { needKey = true }
    }

    @Synchronized
    fun release() {
        alive = false
        drain.join(500)
        runCatching { codec.stop() }
        codec.release()
    }
}
