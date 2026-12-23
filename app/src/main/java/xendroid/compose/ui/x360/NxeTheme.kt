package xendroid.compose.ui.x360

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.random.Random

/*
 * The New Xbox Experience of 2008, the experience's other dashboard. Where things stand and how they
 * move follows Xenlyxin, Cinnaminin's recreation of it (https://github.com/Cinnaminin/xenlyxin), which
 * served as the reference for the layout and the timing; nothing of that project, nor of the console,
 * is in the app: the scene, the tiles and the blades are drawn here, in code.
 */

/** How the tiles step along the row, the channels roll and the blades slide. */
internal val NxeEase = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
internal val NxeRollEase = CubicBezierEasing(0.35f, 0f, 0.25f, 1f)
internal val NxeFlipEase = CubicBezierEasing(0.22f, 0.61f, 0.36f, 1f)
internal const val NXE_MOVE_MS = 480
internal const val NXE_ROLL_MS = 470
internal const val NXE_UNFOLD_MS = 680

/** The size of the tile in front, in reference pixels. Every tile is drawn at it, then shrunk to its place. */
internal const val NXE_TILE_W = 486f
internal const val NXE_TILE_H = 370f
/** How far a tile's reflection runs down the floor. */
internal const val NXE_REFLECTION = 66f

/**
 * The dashboard on a picture of 1490×838, scaled to the screen. The row starts at the left margin and
 * runs off the right edge, so a wider screen simply shows more of it; portrait keeps the tile's size
 * against a narrower picture, with a sliver of the next one, and has the row lower down.
 */
@Immutable
internal class NxeMetrics private constructor(val portrait: Boolean, private val unit: Float, val width: Dp, val height: Dp) {
    /** [v] reference pixels in dp. */
    fun px(v: Float): Dp = (v * unit).dp

    /** The picture's height; it sits in the middle of a screen that is taller than it. */
    private val refH: Float get() = height.value / unit
    private val shift: Float get() = if (portrait) 0f else (refH - REF_H) / 2f

    val left: Dp get() = px(if (portrait) 48f else 112f)
    val tileTop: Dp get() = px(if (portrait) refH * 0.40f else 291f + shift)
    val profileTop: Dp get() = px(if (portrait) 70f else 46f + shift.coerceAtMost(20f))
    /** The legend's line, up from the foot. */
    val legendFoot: Dp get() = px(if (portrait) 60f else 62f)

    companion object {
        private const val REF_W = 1490f
        private const val REF_H = 838f

        fun of(width: Dp, height: Dp): NxeMetrics {
            val portrait = height > width
            val unit = if (portrait) width.value / 640f else minOf(width.value / REF_W, height.value / REF_H)
            return NxeMetrics(portrait, unit, width, height)
        }
    }
}

/** Where a tile of the row stands, in reference pixels from the row's top left: its left, its top, its width, how solid it is. */
@Immutable
internal data class NxeSlot(val x: Float, val y: Float, val w: Float, val alpha: Float)

/** The row's nine places, from the front one to the last before the edge, each further back than the one before. */
private val NXE_SLOTS = listOf(
    NxeSlot(0f, 0f, 486f, 1f),
    NxeSlot(485f, 28.8f, 370f, 1f),
    NxeSlot(780f, 54.4f, 295f, 1f),
    NxeSlot(966f, 70.4f, 245f, 1f),
    NxeSlot(1104f, 83.2f, 210f, 1f),
    NxeSlot(1204f, 92.8f, 185f, 1f),
    NxeSlot(1294f, 100.8f, 160f, 1f),
    NxeSlot(1370f, 105.6f, 140f, 1f),
    NxeSlot(1460f, 112f, 112f, 1f),
    NxeSlot(1560f, 128f, 100f, 0f),
)

/** Where a tile that was passed has gone: off to the left, nearer than the front one. */
private val NXE_PASSED = NxeSlot(-650f, -48f, 650f, 0f)

/** How many places of the row are seen. */
internal const val NXE_VISIBLE = 9

/**
 * The place of a tile [s] steps behind the front one (0 is the front, 1 the next…), or that has been
 * passed (below 0). Between two places while the row moves.
 */
internal fun nxeSlot(s: Float): NxeSlot {
    if (s <= -1f) return NXE_PASSED
    if (s >= NXE_SLOTS.lastIndex) return NXE_SLOTS.last()
    val i = floor(s).toInt()
    val from = if (i < 0) NXE_PASSED else NXE_SLOTS[i]
    val to = NXE_SLOTS[i + 1]
    val t = s - i
    fun mix(a: Float, b: Float) = a + (b - a) * t
    return NxeSlot(mix(from.x, to.x), mix(from.y, to.y), mix(from.w, to.w), mix(from.alpha, to.alpha))
}

/** A channel's name in the list: how far up from the chosen one, its size, how solid it is. */
@Immutable
internal data class NxeRow(val up: Float, val size: Float, val alpha: Float)

private val NXE_ROWS = listOf(
    NxeRow(0f, 46f, 1f),
    NxeRow(50f, 34f, 0.80f),
    NxeRow(92f, 28f, 0.60f),
    NxeRow(128f, 22.5f, 0.42f),
    NxeRow(158f, 20.4f, 0.26f),
    NxeRow(184f, 18f, 0f),
)

/** The chosen channel's type; the others are the same words shrunk. */
internal const val NXE_CHANNEL_SIZE = 46f

/**
 * Where a channel's name is, [d] steps above the chosen one in a list that goes round ([n] channels,
 * [d] from 0 up to [n]). The last step before it comes round again is the one below the chosen: it
 * comes up from there, or drops away.
 */
internal fun nxeRow(d: Float, n: Int): NxeRow {
    if (d > n - 1f) {
        val t = d - (n - 1f)
        val front = NXE_ROWS[0]
        return NxeRow(-30f * (1f - t), front.size * (0.86f + 0.14f * t), t)
    }
    val i = floor(d).toInt().coerceAtLeast(0)
    if (i >= NXE_ROWS.lastIndex) return NXE_ROWS.last()
    val t = d - i
    val a = NXE_ROWS[i]
    val b = NXE_ROWS[i + 1]
    return NxeRow(a.up + (b.up - a.up) * t, a.size + (b.size - a.size) * t, a.alpha + (b.alpha - a.alpha) * t)
}

/** How many steps above the chosen one channel [i] is, with the list at [position] (which runs on past its ends). */
internal fun nxeStepsAbove(position: Float, i: Int, n: Int): Float {
    val d = (position - i) % n
    return if (d < 0f) d + n else d
}

/** The place on the endless list that is [channel] and nearest to [from], so the list always rolls the short way. */
internal fun nxeNearest(from: Float, channel: Int, n: Int): Float {
    val turns = Math.round((from - channel) / n)
    return (channel + turns * n).toFloat()
}

/** The tile [by] steps from [at], held to the row (its ends do not join). */
internal fun nxeStep(at: Int, by: Int, count: Int): Int = (at + by).coerceIn(0, (count - 1).coerceAtLeast(0))

// ---------------------------------------------------------------- the scene

/** The dashboard's scene: a lime sky over a grey floor that curves away, with faint rings in it. Drawn once for a size, then only repeated. */
internal fun Modifier.nxeScene(): Modifier = drawWithCache {
    val w = size.width
    val h = size.height
    val horizon = h * 0.575f
    val sky = Brush.verticalGradient(
        0f to Color(0xFF477603), 0.30f to Color(0xFF7FA63A), 0.62f to Color(0xFFA3C388), 1f to Color(0xFFC3D6CC), startY = 0f, endY = horizon,
    )
    // Paler and greyer toward the right, as the light falls off.
    val mist = Brush.horizontalGradient(0.30f to Color(0x00808A84), 1f to Color(0xD9808C84), startX = 0f, endX = w)
    val corner = Brush.radialGradient(listOf(Color(0xE0182C00), Color(0x00182C00)), center = Offset(0f, 0f), radius = w * 0.24f)
    val dusk = Brush.radialGradient(listOf(Color(0xE61C2420), Color(0x001C2420)), center = Offset(w * 1.02f, -h * 0.05f), radius = w * 0.42f)
    val sun = Brush.radialGradient(listOf(Color(0xC8D2E03C), Color(0x00D2E03C)), center = Offset(w * 1.02f, h * 0.40f), radius = w * 0.20f)
    val floorPath = Path().apply {
        moveTo(0f, horizon + h * 0.008f)
        quadraticTo(w * 0.42f, horizon - h * 0.045f, w, horizon + h * 0.012f)
        lineTo(w, h)
        lineTo(0f, h)
        close()
    }
    val floor = Brush.verticalGradient(
        0f to Color(0xFF454F58), 0.22f to Color(0xFF7C8791), 0.50f to Color(0xFFA2ADB8), 0.74f to Color(0xFF7D838B), 1f to Color(0xFF4B5054),
        startY = horizon - h * 0.02f, endY = h,
    )
    val floorShade = Brush.horizontalGradient(0f to Color(0x00252B30), 0.25f to Color(0x00252B30), 1f to Color(0xD0252B30), startX = 0f, endX = w)
    val rings = NxeRings.sky
    // Kept as one picture: these are a dozen passes over the whole screen, and the scene never moves.
    val scene = obtainGraphicsLayer().apply { compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen }
    scene.record {
        drawRect(sky)
        drawRect(mist)
        drawRect(sun)
        for (r in rings) r.draw(this, w, h)
        drawRect(corner)
        drawRect(dusk)
        drawPath(floorPath, floor)
        drawPath(floorPath, floorShade)
    }
    onDrawBehind { drawLayer(scene) }
}

/** A faint ring (or disc) of the scene's and the tiles' ornament, in fractions of the picture. */
internal class NxeRing(private val x: Float, private val y: Float, private val r: Float, private val rings: Int, private val color: Color) {
    fun draw(scope: DrawScope, w: Float, h: Float) = with(scope) {
        val c = Offset(x * w, y * h)
        val radius = r * h
        if (rings == 0) drawCircle(color, radius, c)
        else for (k in 0 until rings) drawCircle(color, radius * (1f - 0.42f * k), c, style = Stroke(radius * 0.13f))
    }
}

internal object NxeRings {
    /** Along the top and at the right of the sky, thicker where the light is; the same every time. */
    val sky: List<NxeRing> = Random(2008).let { rnd ->
        List(34) {
            val right = rnd.nextFloat() < 0.55f
            val x = if (right) 0.62f + 0.40f * rnd.nextFloat() else rnd.nextFloat()
            val y = if (right) 0.02f + 0.46f * rnd.nextFloat() else 0.01f + 0.14f * rnd.nextFloat()
            val n = rnd.nextInt(0, 3)
            NxeRing(x, y, if (n == 0) 0.006f + 0.014f * rnd.nextFloat() else 0.014f + 0.032f * rnd.nextFloat(), n,
                if (rnd.nextFloat() < 0.5f) Color(0x14F4FFC8) else Color(0x0F203000))
        }
    }

    /** A tile's own: gathered at its right side and in its lower left corner, different from one tile to the next. */
    fun tile(seed: Int): List<NxeRing> {
        val rnd = Random(seed)
        return List(26) {
            val right = rnd.nextFloat() < 0.6f
            val x = if (right) 0.78f + 0.22f * rnd.nextFloat() else 0.16f * rnd.nextFloat()
            val y = if (right) 0.08f + 0.80f * rnd.nextFloat() else 0.50f + 0.40f * rnd.nextFloat()
            val n = rnd.nextInt(0, 3)
            NxeRing(x, y, if (n == 0) 0.008f + 0.02f * rnd.nextFloat() else 0.02f + 0.05f * rnd.nextFloat(), n,
                if (n == 0) Color(0x2AEBF27A) else Color(0x22F4FFB0))
        }
    }
}

/** The face of a green tile: lit from the top, green through the middle, near black at the foot where its name is. */
internal fun Modifier.nxeTileFace(seed: Int): Modifier = drawWithCache {
    val face = Brush.verticalGradient(
        0f to Color(0xFFC6DA30), 0.18f to Color(0xFFBCD52B), 0.42f to Color(0xFFA2C520), 0.55f to Color(0xFF89B514), 0.65f to Color(0xFF7BAA0E),
        0.72f to Color(0xFF679009), 0.79f to Color(0xFF4C7104), 0.86f to Color(0xFF365100), 0.93f to Color(0xFF263B00), 1f to Color(0xFF1A2900),
    )
    val glow = Brush.radialGradient(
        0f to Color(0xF0F6F3B4), 0.35f to Color(0x99ECEC6A), 1f to Color(0x00DDE23A),
        center = Offset(size.width * 0.5f, -size.height * 0.04f), radius = size.width * 0.44f,
    )
    val edge = Brush.horizontalGradient(listOf(Color(0x66E6E510), Color(0xE6E9E610), Color(0x66E6E510)))
    val rings = NxeRings.tile(seed)
    // The rings go down into the dark at the foot.
    val foot = Brush.verticalGradient(0.68f to Color.Transparent, 1f to Color(0xB31A2900))
    onDrawBehind {
        drawRect(face)
        drawRect(glow)
        for (r in rings) r.draw(this, size.width, size.height)
        drawRect(foot)
        drawRoundRect(edge, size = Size(size.width, size.height * 0.010f), cornerRadius = CornerRadius.Zero)
    }
}
