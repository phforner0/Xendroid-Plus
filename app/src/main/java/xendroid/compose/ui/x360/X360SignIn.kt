package xendroid.compose.ui.x360

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import xendroid.compose.R
import xendroid.compose.ui.design.XdLogo

/**
 * The sign-in notice's timeline, in milliseconds from the moment it appears: the closed ring slides up, the pill opens
 * out from it and the name arrives; after a hold the name goes, the pill closes round the ring and the ring slides down.
 */
internal object X360SignInTimeline {
    const val RISE_MS = 480f
    const val RING_START = 240f
    const val RING_MS = 700f
    const val OPEN_START = 620f
    const val OPEN_MS = 560f
    const val TEXT_START = 840f
    const val TEXT_MS = 440f
    /** The name starts to go. */
    const val HOLD_END = 4000f
    const val TEXT_OUT_MS = 260f
    const val CLOSE_START = 4100f
    const val CLOSE_MS = 520f
    const val LEAVE_START = 4700f
    const val LEAVE_MS = 480f
    const val TOTAL_MS = LEAVE_START + LEAVE_MS

    fun phase(t: Float, start: Float, length: Float): Float = ((t - start) / length).coerceIn(0f, 1f)

    /** 0 below the screen's edge, 1 in place. */
    fun rise(t: Float): Float = X360Ease.transform(phase(t, 0f, RISE_MS))

    /** How much of the ring is drawn. */
    fun ring(t: Float): Float = X360Ease.transform(phase(t, RING_START, RING_MS))

    /** 0 while the pill is closed round the ring, 1 when it is open; it opens, stays and closes again. */
    fun open(t: Float): Float =
        X360Ease.transform(phase(t, OPEN_START, OPEN_MS)) * (1f - X360Ease.transform(phase(t, CLOSE_START, CLOSE_MS)))

    /** The name arriving, and going again. */
    fun text(t: Float): Float = X360Ease.transform(phase(t, TEXT_START, TEXT_MS)) * (1f - phase(t, HOLD_END, TEXT_OUT_MS))

    /** 0 while it stays, 1 once it has sunk away. */
    fun leave(t: Float): Float = phase(t, LEAVE_START, LEAVE_MS)

    /** 0 while the green sweeps round, then 1 as it lets go of all but the player's own quarter. */
    fun settle(t: Float): Float = phase(t, RING_START + RING_MS + 100f, 360f)

    /** A short brightening as the ring closes. */
    fun flash(t: Float): Float = sin(PI * phase(t, RING_START + RING_MS - 60f, 480f)).toFloat()
}

/**
 * The console's sign-in notice, drawn here in the console's greys: a ring holding the app's own mark slides up from
 * the bottom edge with a green sweep going round it, then a charcoal pill opens out from it and the player's name
 * reads "signed in". After a few seconds the name goes, the pill closes round the ring again and it slides down.
 * The console placed its notice at the bottom centre; none of its art is used. [onDone] when it has gone. Takes no input.
 */
@Composable
internal fun X360SignIn(name: String, onDone: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
        val m = remember(maxWidth, maxHeight) { X360Metrics.of(maxWidth, maxHeight) }
        SignInPill(m, name, onDone)
    }
}

@Composable
private fun BoxScope.SignInPill(m: X360Metrics, name: String, onDone: () -> Unit) {
    val clock = remember { Animatable(0f) }
    val sound = LocalX360Sound.current
    val text = stringResource(R.string.x360_signed_in, name)
    LaunchedEffect(Unit) {
        clock.animateTo(X360SignInTimeline.TOTAL_MS, tween(X360SignInTimeline.TOTAL_MS.toInt(), easing = LinearEasing))
        onDone()
    }
    // The sound loads while the startup plays; a start too quick for it tries again for a moment.
    LaunchedEffect(Unit) {
        repeat(15) {
            if (sound(X360Sound.LOGIN)) return@LaunchedEffect
            delay(100)
        }
    }
    val shape = RoundedCornerShape(percent = 50)
    val height = m.px(62f)
    val lift = m.px(34f)
    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = lift)
            .graphicsLayer {
                val t = clock.value
                val away = (height + lift).toPx()
                val rise = X360SignInTimeline.rise(t)
                val leave = X360SignInTimeline.leave(t)
                translationY = (1f - rise) * away + X360Ease.transform(leave) * away
                alpha = rise * (1f - leave)
            }
            .semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = text
            },
    ) {
        // The pill is as wide as the ring when closed and opens out from the middle, its contents kept to the left and
        // clipped by the edge as it goes.
        Box(
            Modifier
                // A faint pale glow round the pill, drawn as a few outlines growing outwards.
                .drawBehind {
                    val step = 1.1.dp.toPx()
                    for (i in 4 downTo 1) {
                        val g = i * step
                        drawRoundRect(
                            Color.White.copy(alpha = 0.03f),
                            topLeft = Offset(-g, -g),
                            size = Size(size.width + 2f * g, size.height + 2f * g),
                            cornerRadius = CornerRadius(size.height / 2f + g),
                        )
                    }
                }
                .height(height)
                .clip(shape)
                .background(PILL)
                .border(1.dp, PILL_EDGE, shape)
                .layout { measurable, constraints ->
                    val body = measurable.measure(constraints.copy(minWidth = 0))
                    val open = X360SignInTimeline.open(clock.value)
                    val width = body.height + ((body.width - body.height) * open).roundToInt()
                    layout(width, body.height) { body.placeRelative(0, 0) }
                },
        ) {
            Row(
                Modifier
                    .height(height)
                    .widthIn(max = m.px(430f))
                    .padding(start = m.px(3f), end = m.px(28f)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(m.px(14f)),
            ) {
                SignInBadge(m) { clock.value }
                Text(
                    text,
                    style = x360Style(m.px(19f), FontWeight.Normal),
                    color = X360Colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = m.px(250f)).graphicsLayer {
                        val p = X360SignInTimeline.text(clock.value)
                        alpha = p
                        translationX = (1f - p) * 16.dp.toPx()
                    },
                )
            }
        }
    }
}

// The console notice's greys, as it was drawn: a flat charcoal pill with a slightly darker edge, a black ring in
// four grey quarters, a silver ball.
private val PILL = Color(0xFF535152)
private val PILL_EDGE = Color(0xFF3F3D3E)
private val RING_DARK = Color(0xFF161416)
private val RING_GREY = Color(0xFF9D9B9C)
private val RING_GREEN = Color(0xFF8CD24A)

/**
 * A black ring in four grey quarters with a silver ball inside. A green sweep goes once round the ring, clockwise from
 * the top, and settles on the top left quarter, the player's own; the app's mark comes up on the ball.
 */
@Composable
private fun SignInBadge(m: X360Metrics, time: () -> Float) {
    val d = m.px(56f)
    Box(
        Modifier.size(d).drawBehind {
            val t = time()
            val sweep = 360f * X360SignInTimeline.ring(t)
            val settle = X360SignInTimeline.settle(t)
            val flash = X360SignInTimeline.flash(t)
            val s = size.minDimension
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(RING_DARK)
            val line = s * 0.12f
            val r = s * 0.435f
            val arc = Size(2f * r, 2f * r)
            val at = Offset(c.x - r, c.y - r)
            for (k in 0..3) {
                val from = k * 90f + 5f
                val start = -90f + from
                drawArc(RING_GREY, start, 80f, false, topLeft = at, size = arc, style = Stroke(line))
                val lit = (sweep - from).coerceIn(0f, 80f)
                if (lit > 0f) {
                    // The top left quarter, the last the sweep reaches, is the one that stays lit.
                    val keep = if (k == 3) 1f else 1f - settle
                    drawArc(RING_GREEN.copy(alpha = (0.2f + 0.3f * flash) * keep), start, lit, false, topLeft = at, size = arc, style = Stroke(line * 1.9f))
                    drawArc(RING_GREEN.copy(alpha = keep), start, lit, false, topLeft = at, size = arc, style = Stroke(line))
                }
            }
            val ball = s * 0.335f
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0xFFF4F4F4), Color(0xFFB6B6B6), Color(0xFF6C6C6C)),
                    center = Offset(c.x - ball * 0.35f, c.y - ball * 0.4f),
                    radius = ball * 1.55f,
                ),
                radius = ball,
                center = c,
            )
        },
        contentAlignment = Alignment.Center,
    ) {
        XdLogo(size = d * 0.5f, modifier = Modifier.graphicsLayer {
            val p = X360SignInTimeline.ring(time())
            alpha = p
            scaleX = 0.8f + 0.2f * p
            scaleY = 0.8f + 0.2f * p
        })
    }
}
