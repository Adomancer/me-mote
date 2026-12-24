package app.control.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp

// Bentuk yang sama dengan branding/symbol-dark.svg, kanvas 256 x 256
private const val POINTER = "M41.45 30.14L215.32 76.73Q230.78 80.87 219.46 92.18L202.34 109.31A68 68 0 0 0 109.31 202.34L92.18 219.46Q80.87 230.78 76.73 215.32L30.14 41.45Q26 26 41.45 30.14Z"

/** Logo me-mote. Kursornya ikut warna teks, titiknya ikut warna aksen dari wallpaper laptop. */
@Composable
fun Mark(size: Dp, modifier: Modifier = Modifier, pointer: Color = palette.text, dot: Color = palette.accent) {
    val path = remember { PathParser().parsePathString(POINTER).toPath() }
    Canvas(modifier.size(size)) {
        scale(this.size.width / 256f, Offset.Zero) {
            drawPath(path, pointer)
            drawCircle(dot, 48f, Offset(168f, 168f))
        }
    }
}
