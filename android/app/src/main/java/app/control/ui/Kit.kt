package app.control.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.zIndex
import androidx.activity.compose.BackHandler
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

val EaseOut = CubicBezierEasing(.23f, 1f, .32f, 1f)
val EaseDrawer = CubicBezierEasing(.32f, .72f, 0f, 1f)

/** Panel yang tumbuh dari tepi bawah: sudut atasnya cekung sehingga menyatu dengan sisi layar, seperti drawer me-shell. */
class Flared(private val r: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val q = with(density) { r.toPx() }
        return Outline.Generic(Path().apply {
            moveTo(0f, 0f)
            arcTo(Rect(0f, -q, 2 * q, q), 180f, -90f, false)
            lineTo(size.width - q, q)
            arcTo(Rect(size.width - 2 * q, -q, size.width, q), 90f, -90f, false)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        })
    }
}
val Flare = 24.dp

/** Umpan balik tekan: mengecil sedikit, tanpa ripple. */
object PressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Node(interactionSource)
    override fun hashCode() = 7
    override fun equals(other: Any?) = other === this

    private class Node(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode {
        private val press = Animatable(0f)
        override fun onAttach() {
            coroutineScope.launch {
                source.interactions.collect {
                    when (it) {
                        is PressInteraction.Press -> launch { press.animateTo(1f, tween(110, easing = EaseOut)) }
                        is PressInteraction.Release, is PressInteraction.Cancel -> launch { press.animateTo(0f, tween(180, easing = EaseOut)) }
                    }
                }
            }
        }
        override fun ContentDrawScope.draw() {
            val s = 1 - .03f * press.value
            withTransform({ scale(s, s) }) { this@draw.drawContent() }
        }
    }
}

@Composable
fun Pill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, strong: Boolean = false, enabled: Boolean = true, bg: Color? = null) {
    val p = palette
    Box(
        modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick).clip(CircleShape)
            .background(if (strong && enabled) p.accent else bg ?: p.raised).heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (!enabled) p.faint else if (strong) p.onAccent else p.text, style = Type.label, maxLines = 1) }
}

@Composable
fun RoundButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, strong: Boolean = false, enabled: Boolean = true, bg: Color = Color.Transparent) {
    val p = palette
    Box(
        modifier.size(48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick).clip(CircleShape).background(if (strong && enabled) p.accent else bg),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(24.dp), tint = if (!enabled) p.faint else if (strong) p.onAccent else p.text) }
}

/** Kepala halaman: kembali, judul, lalu isi tambahan di kanan. */
@Composable
fun PageBar(title: String, onBack: () -> Unit, subtitle: String? = null, warn: Boolean = false, end: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(Icons.back, "Kembali", onBack)
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(title, style = Type.head, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = Type.small, color = if (warn) palette.accent else palette.faint, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        end()
    }
}

@Composable
fun Switch(on: Boolean, modifier: Modifier = Modifier) {
    val p = palette
    val x by animateFloatAsState(if (on) 1f else 0f, tween(160, easing = EaseOut), label = "switch")
    Canvas(modifier.size(48.dp, 28.dp)) {
        drawRoundRect(androidx.compose.ui.graphics.lerp(p.track, p.accent, x), cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2))
        val r = size.height / 2 - 5.dp.toPx()
        drawCircle(androidx.compose.ui.graphics.lerp(p.faint, p.onAccent, x), r, Offset(size.height / 2 + (size.width - size.height) * x, size.height / 2))
    }
}

/** Slider berupa titik-titik yang menyala, dengan getaran halus tiap kolom. */
@Composable
fun DotSlider(value: Int, label: String, onChange: (Int) -> Unit, modifier: Modifier = Modifier, min: Int = 0, dimmed: Boolean = false, rows: Int = 5, onDrag: (Int?) -> Unit = {}) {
    val p = palette
    val haptic = LocalHapticFeedback.current
    var live by remember { mutableStateOf<Int?>(null) }
    val change by rememberUpdatedState(onChange)
    val dragging by rememberUpdatedState(onDrag)
    LaunchedEffect(value) { if (live != null) { kotlinx.coroutines.delay(600); live = null } }
    val shown = live ?: value
    Canvas(
        modifier.fillMaxWidth().height(if (rows > 3) 64.dp else 44.dp)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(shown.toFloat(), min.toFloat()..100f)
                setProgress { change(it.roundToInt()); true }
            }
            .pointerInput(min) {
                fun set(x: Float) {
                    val v = (x / size.width * 100).roundToInt().coerceIn(min, 100)
                    if (v / 4 != (live ?: -9) / 4) haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                    if (v != live) { live = v; dragging(v); change(v) }
                }
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitPointerEvent().changes.firstOrNull { it.pressed } ?: continue
                        // Beri kesempatan halaman untuk di-scroll: slider aktif setelah gerak mendatar atau saat dilepas
                        var moved = false
                        while (true) {
                            val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            val d = c.position - down.position
                            if (!moved && c.isConsumed) break
                            if (!moved && kotlin.math.abs(d.x) > 8.dp.toPx() && kotlin.math.abs(d.x) > kotlin.math.abs(d.y)) moved = true
                            if (moved) { c.consume(); set(c.position.x) }
                            if (!c.pressed) { if (!moved && d.getDistance() < 10.dp.toPx()) set(c.position.x); break }
                        }
                        dragging(null)
                    }
                }
            },
    ) {
        val cols = 34
        val step = size.width / cols
        val lit = (shown / 100f * cols).roundToInt()
        val top = (size.height - step * rows) / 2
        for (x in 0 until cols) for (y in 0 until rows) {
            val on = x < lit
            drawCircle(if (!on) p.track else if (dimmed) p.faint else p.accent, step * .36f, Offset((x + .5f) * step, top + (y + .5f) * step))
        }
    }
}

@Composable
fun Field(value: String, onValue: (String) -> Unit, hint: String, modifier: Modifier = Modifier, style: TextStyle = Type.body, maxLines: Int = 6) {
    val p = palette
    BasicTextField(
        value, onValue, modifier.semantics { contentDescription = hint }, textStyle = style.copy(color = p.text), cursorBrush = SolidColor(p.accent), maxLines = maxLines,
        decorationBox = { inner ->
            Box { if (value.isEmpty()) Text(hint, style = style, color = p.faint); inner() }
        },
    )
}

/** Titik-titik yang menyala bergantian: ada pekerjaan berjalan. */
@Composable
fun Working(modifier: Modifier = Modifier, color: Color = palette.accent) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "kerja")
    val at by t.animateFloat(0f, 4f, androidx.compose.animation.core.infiniteRepeatable(tween(900, easing = androidx.compose.animation.core.LinearEasing)), label = "titik")
    val off = palette.track
    Canvas(modifier.size(22.dp, 6.dp)) {
        for (i in 0..3) drawCircle(if (at.toInt() == i) color else off, 2.4.dp.toPx(), Offset(size.width * (i + .5f) / 4, size.height / 2))
    }
}

/** Panel sementara dari tepi bawah. Hanya satu yang terbuka. */
class SheetState { var content by mutableStateOf<(@Composable ColumnScope.() -> Unit)?>(null); fun hide() { content = null } }
val LocalSheet = androidx.compose.runtime.staticCompositionLocalOf { SheetState() }

@Composable
fun SheetHost(state: SheetState) {
    val p = palette
    val scope = rememberCoroutineScope()
    var last by remember { mutableStateOf(state.content) }
    val open = remember { Animatable(0f) }
    var height by remember { mutableFloatStateOf(1200f) }
    LaunchedEffect(state.content) {
        val c = state.content
        if (c != null) { last = c; open.animateTo(1f, tween(320, easing = EaseDrawer)) }
        else { open.animateTo(0f, tween(200, easing = EaseOut)); last = null }
    }
    val body = last ?: return
    BackHandler(state.content != null) { state.hide() }
    Box(Modifier.fillMaxSize().zIndex(5f)) {
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = .55f * open.value) }.pointerInput(Unit) { detectTapGestures { state.hide() } })
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { height = it.height.toFloat() }
                .offset { IntOffset(0, ((1 - open.value) * height).roundToInt()) }
                .draggable(rememberDraggableState { d -> scope.launch { open.snapTo((open.value - d / height).coerceIn(0f, 1f)) } }, Orientation.Vertical, onDragStopped = { v ->
                    if (v > 900 || open.value < .6f) state.hide() else scope.launch { open.animateTo(1f, tween(200, easing = EaseOut)) }
                })
                .clip(Flared(Flare)).background(p.bg).pointerInput(Unit) { detectTapGestures { } }
                .imePadding().navigationBarsPadding().padding(top = Flare + 16.dp, bottom = 16.dp),
            content = body,
        )
    }
}

@Composable
fun SheetTitle(text: String, detail: String? = null) {
    Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text, style = Type.ask)
        if (detail != null) Text(detail, style = Type.body, color = palette.dim)
    }
}

/** Baris pilihan; titik aksen menandai yang aktif. */
@Composable
fun Choice(label: String, on: Boolean = false, detail: String? = null, onClick: () -> Unit) {
    val p = palette
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = Type.head, color = if (on) p.accent else p.text)
            if (detail != null) Text(detail, style = Type.small, color = p.faint)
        }
        if (on) Box(Modifier.padding(start = 16.dp).size(8.dp).clip(CircleShape).background(p.accent).semantics { contentDescription = "Dipilih" })
    }
}

/** Sheet konfirmasi dua tombol. */
fun SheetState.confirm(title: String, text: String, yes: String, no: String = "Batal", onNo: () -> Unit = {}, onYes: () -> Unit) {
    content = {
        SheetTitle(title, text)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(no, { hide(); onNo() }, Modifier.weight(1f))
            Pill(yes, { hide(); onYes() }, Modifier.weight(1f), strong = true)
        }
    }
}

val Soft = RoundedCornerShape(12.dp)
val Big = RoundedCornerShape(20.dp)
