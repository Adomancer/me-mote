package app.control.screen

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

interface Pointer {
    fun click(x: Float, y: Float, button: String)
    fun clickHere(button: String)
    fun move(x: Float, y: Float)
    fun moveBy(dx: Float, dy: Float)
    fun button(down: Boolean)
    fun wheel(x: Float, y: Float)
}

/** Posisi gambar di view: skala muat-layar dikali zoom, digeser, dan dijaga tetap menutupi layar. */
class Viewport {
    var zoom = 1f; private set
    var left = 0f; private set
    var top = 0f; private set
    var width = 0f; private set
    var height = 0f; private set
    private var vw = 0f
    private var vh = 0f
    private var ratio = 16f / 9

    fun layout(viewW: Float, viewH: Float, videoRatio: Float) {
        vw = viewW; vh = viewH; ratio = videoRatio
        apply(left, top)
    }

    private fun apply(l: Float, t: Float) {
        val fit = minOf(vw, vh * ratio)
        width = fit * zoom
        height = width / ratio
        left = if (width <= vw) (vw - width) / 2 else l.coerceIn(vw - width, 0f)
        top = if (height <= vh) (vh - height) / 2 else t.coerceIn(vh - height, 0f)
    }

    fun pan(dx: Float, dy: Float) = apply(left + dx, top + dy)

    fun zoomBy(f: Float, cx: Float, cy: Float) {
        val old = zoom
        zoom = (zoom * f).coerceIn(1f, 6f)
        val k = zoom / old
        apply(cx - (cx - left) * k, cy - (cy - top) * k)
    }

    /** Koordinat layar laptop 0..1, atau null kalau di luar gambar. */
    fun map(x: Float, y: Float): Pair<Float, Float>? {
        if (width <= 0) return null
        val u = (x - left) / width
        val v = (y - top) / height
        return if (u in 0f..1f && v in 0f..1f) u to v else null
    }
}

/**
 * Gestur mode sentuh: tap = klik, tahan = klik kanan, tahan lalu geser = drag, geser = scroll (atau geser gambar saat zoom),
 * dua jari = scroll, cubit = zoom. Mode trackpad: geser = gerakkan kursor, tap = klik di posisi kursor.
 */
class Gestures(private val view: View, private val out: Pointer, private val port: Viewport?, private val redraw: () -> Unit) {
    var trackpad = port == null

    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    private val density = view.resources.displayMetrics.density

    private enum class Mode { None, Tap, Move, Held, Drag, Two, Scroll, Zoom, Done }
    private var mode = Mode.None
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var span = 0f
    private var span0 = 0f
    private var tapAt = 0L
    private var tapX = 0f
    private var tapY = 0f

    private val hold = Runnable {
        if (mode == Mode.Tap) {
            mode = Mode.Held
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    fun onTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                mode = Mode.Tap
                view.postDelayed(hold, 380)
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2 && mode != Mode.Drag) {
                view.removeCallbacks(hold)
                mode = Mode.Two
                lastX = cx(e); lastY = cy(e); downX = lastX; downY = lastY
                span = dist(e); span0 = span
            }
            MotionEvent.ACTION_MOVE -> if (e.pointerCount >= 2 && mode != Mode.Drag) two(e) else one(e)
            // Sisa satu jari setelah dua jari tidak boleh dianggap geseran baru
            MotionEvent.ACTION_POINTER_UP -> if (mode == Mode.Two) { click(downX, downY, "right"); mode = Mode.Done } else if (mode != Mode.Drag) mode = Mode.Done
            MotionEvent.ACTION_UP -> {
                view.removeCallbacks(hold)
                when (mode) {
                    Mode.Tap -> tap(e)
                    Mode.Held -> click(downX, downY, "right")
                    Mode.Drag -> out.button(false)
                    else -> Unit
                }
                mode = Mode.None
            }
            MotionEvent.ACTION_CANCEL -> {
                view.removeCallbacks(hold)
                if (mode == Mode.Drag) out.button(false)
                mode = Mode.None
            }
        }
        return true
    }

    private fun tap(e: MotionEvent) {
        // Tap kedua ditempel ke titik pertama supaya terbaca sebagai klik ganda
        val again = e.eventTime - tapAt < 350 && hypot(downX - tapX, downY - tapY) < slop * 4
        if (!again) { tapX = downX; tapY = downY }
        tapAt = e.eventTime
        click(tapX, tapY, "left")
    }

    private fun click(x: Float, y: Float, button: String) {
        if (trackpad) out.clickHere(button)
        else port?.map(x, y)?.let { (u, v) -> out.click(u, v, button) }
    }

    private fun one(e: MotionEvent) {
        val dx = e.x - lastX
        val dy = e.y - lastY
        if (mode == Mode.Tap || mode == Mode.Held) {
            if (hypot(e.x - downX, e.y - downY) < slop) return
            view.removeCallbacks(hold)
            if (mode == Mode.Held) {
                if (!trackpad) { val (u, v) = port?.map(downX, downY) ?: return; out.move(u, v) }
                out.button(true)
                mode = Mode.Drag
            } else {
                if (!trackpad && port?.zoom == 1f) port?.map(downX, downY)?.let { (u, v) -> out.move(u, v) }
                mode = Mode.Move
            }
        }
        lastX = e.x; lastY = e.y
        when (mode) {
            Mode.Drag -> if (trackpad) accel(dx, dy) else port?.map(e.x, e.y)?.let { (u, v) -> out.move(u, v) }
            Mode.Move -> when {
                trackpad -> accel(dx, dy)
                port != null && port.zoom > 1f -> { port.pan(dx, dy); redraw() }
                else -> scroll(dx, dy)
            }
            else -> Unit
        }
    }

    private fun two(e: MotionEvent) {
        val x = cx(e); val y = cy(e); val d = dist(e)
        if (mode == Mode.Two) {
            if (port != null && abs(d - span0) > slop * 1.5f) mode = Mode.Zoom
            else if (hypot(x - downX, y - downY) > slop) {
                if (!trackpad) port?.map(downX, downY)?.let { (u, v) -> out.move(u, v) }
                mode = Mode.Scroll
            }
        }
        if (mode == Mode.Zoom && span > 0 && port != null) { port.zoomBy(d / span, x, y); port.pan(x - lastX, y - lastY); redraw() }
        else if (mode == Mode.Scroll) scroll(x - lastX, y - lastY)
        lastX = x; lastY = y; span = d
    }

    private fun accel(dx: Float, dy: Float) {
        val speed = hypot(dx, dy) / density
        val k = (0.9f + speed * 0.12f).coerceAtMost(3.5f) / density * 1.4f
        out.moveBy(dx * k, dy * k)
    }

    private fun scroll(dx: Float, dy: Float) = out.wheel(-dx / density / 36, dy / density / 36)

    private fun cx(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2
    private fun cy(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2
    private fun dist(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
}

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class RemoteView(context: Context, out: Pointer, private val onSurface: (Surface?) -> Unit) : FrameLayout(context) {
    private val texture = TextureView(context)
    private val port = Viewport()
    private var ratio = 16f / 9
    val gestures = Gestures(this, out, port, ::draw)

    init {
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { onSurface(Surface(t)); refit() }
            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = refit()
            override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { onSurface(null); return true }
            override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
        }
    }

    fun videoSize(w: Int, h: Int) { ratio = w.toFloat() / h; refit() }

    private fun refit() { port.layout(width.toFloat(), height.toFloat(), ratio); draw() }

    private fun draw() {
        if (width == 0 || height == 0) return
        texture.setTransform(Matrix().apply {
            setScale(port.width / width, port.height / height)
            postTranslate(port.left, port.top)
        })
        texture.invalidate()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent) = true
    override fun onTouchEvent(e: MotionEvent) = gestures.onTouch(e)
}

/** Trackpad: hamparan titik yang membesar dan menyala di sekitar jari. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class TrackpadView(context: Context, out: Pointer) : View(context) {
    private val gestures = Gestures(this, out, null) {}
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var off = 0
    private var on = 0
    private val fingers = ArrayList<FloatArray>() // x, y, kekuatan
    private var down = false
    private var last = 0L

    fun colors(off: Int, on: Int) { this.off = off; this.on = on; invalidate() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        down = e.actionMasked != MotionEvent.ACTION_UP && e.actionMasked != MotionEvent.ACTION_CANCEL
        if (down) {
            while (fingers.size > e.pointerCount) fingers.removeAt(fingers.lastIndex)
            for (i in 0 until e.pointerCount) {
                if (i >= fingers.size) fingers += floatArrayOf(e.getX(i), e.getY(i), .35f)
                else { fingers[i][0] = e.getX(i); fingers[i][1] = e.getY(i) }
            }
        }
        last = System.nanoTime()
        invalidate()
        return gestures.onTouch(e)
    }

    override fun onDraw(c: Canvas) {
        val now = System.nanoTime()
        val dt = ((now - last) / 1e9f).coerceIn(0f, .05f)
        last = now
        for (f in fingers) f[2] += ((if (down) 1f else 0f) - f[2]) * (1 - exp(-dt * if (down) 26 else 9))
        if (!down) fingers.removeAll { it[2] < .02f }

        val gap = 17 * dp
        val cols = (width / gap).toInt()
        val rows = (height / gap).toInt()
        val x0 = (width - (cols - 1) * gap) / 2
        val y0 = (height - (rows - 1) * gap) / 2
        val reach = 62 * dp
        for (r in 0 until rows) for (k in 0 until cols) {
            val x = x0 + k * gap
            val y = y0 + r * gap
            var glow = 0f
            for (f in fingers) { val d = hypot(x - f[0], y - f[1]) / reach; glow = maxOf(glow, exp(-d * d) * f[2]) }
            paint.color = androidx.core.graphics.ColorUtils.blendARGB(off, on, glow)
            c.drawCircle(x, y, (1.5f + 3.6f * glow) * dp, paint)
        }
        val settled = if (down) fingers.all { it[2] > .98f } else fingers.isEmpty()
        if (!settled) postInvalidateOnAnimation()
    }
}
