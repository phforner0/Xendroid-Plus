package xendroid.compose.ui.x360

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.PI
import kotlin.math.sin

/**
 * The startup in the 2008 dashboard's manner, [t] milliseconds in: a white light opens out of the
 * dark, rings of green run outward from its middle and arcs close round the place where the ball with
 * the app's mark comes up. An original sequence, on the same clock and over the same sound as the
 * 2012 dashboard's streaks ([X360Startup]).
 */
internal fun DrawScope.drawNxeLight(t: Float) {
    fun phase(start: Float, length: Float) = ((t - start) / length).coerceIn(0f, 1f)
    val c = Offset(size.width / 2f, size.height * 0.45f)
    val reach = size.maxDimension * 0.62f
    val light = X360Ease.transform(phase(0f, 900f))
    if (light > 0f) {
        drawRect(Color(0xFFF3F7EC).copy(alpha = light))
        drawRect(
            Brush.radialGradient(
                0f to Color.White.copy(alpha = light), 0.45f to Color(0xFFE6F0C4).copy(alpha = light), 1f to Color(0xFF9FC43A).copy(alpha = light),
                center = c, radius = reach,
            ),
        )
    }
    for (k in 0 until 6) {
        val p = phase(180f + k * 210f, 1500f)
        if (p <= 0f || p >= 1f) continue
        val a = sin(PI * p).toFloat()
        val r = size.minDimension * (0.10f + 0.85f * NxeFlipEase.transform(p))
        drawCircle(Color(0xFF7DB500).copy(alpha = 0.30f * a), r, c, style = Stroke(size.minDimension * 0.012f * (1f + k % 3)))
    }
    val close = NxeFlipEase.transform(phase(350f, 1250f))
    if (close > 0f) {
        val r = size.minDimension * (0.62f - 0.44f * close)
        val fade = (1f - phase(1500f, 500f)) * close
        for (k in 0 until 4) rotate(k * 90f + 260f * close, c) {
            drawArc(
                Color(0xFF6AA800).copy(alpha = 0.75f * fade), startAngle = 0f, sweepAngle = 20f + 46f * close, useCenter = false,
                topLeft = c - Offset(r, r), size = Size(r * 2f, r * 2f), style = Stroke(size.minDimension * 0.016f),
            )
        }
    }
}
