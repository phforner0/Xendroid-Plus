package xendroid.compose.ui.x360

import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import xendroid.compose.R
import xendroid.compose.gamepad.NavRepeat
import xendroid.compose.ui.design.ButtonGlyph
import xendroid.compose.ui.design.LocalSwapConfirm
import xendroid.compose.ui.design.PadButton
import xendroid.compose.ui.design.XdLogo
import xendroid.compose.ui.design.padButtonOf

/** What LB and RB skip in a row. */
private const val NXE_SKIP = 5
/** How far a finger goes sideways for one tile, and up or down for one channel, in reference pixels. */
private const val NXE_DRAG_TILE = 330f
private const val NXE_DRAG_CHANNEL = 90f

private val SceneInk = Shadow(Color.Black.copy(alpha = 0.45f), Offset(0f, 1.5f), 3f)

/**
 * The channels as the 2008 dashboard showed them: their names one over another at the left, the chosen
 * one large at the foot of the list with the others receding above it, and the chosen channel's tiles
 * in a row that runs back to the right. Up and down change channel (the list goes round), left and
 * right step along the row, LB and RB skip through it; A opens the tile in front, X shows a game's
 * page or a tile's own picture and name, Y pins. A finger does the same: along the row, up and down
 * between channels, a tap brings a tile to the front and a tap on the one in front opens it.
 *
 * It stands in the place of the 2012 dashboard's channels, with the same tiles and the same calls.
 */
@Composable
internal fun NxeChannels(
    m: NxeMetrics,
    pages: List<X360Page>,
    labels: List<String>,
    channel: Int,
    picks: MutableMap<X360Channel, String>,
    entry: Animatable<Float, AnimationVector1D>,
    profileName: String,
    profileLine: String,
    profilePicture: Any?,
    paused: Boolean,
    legendHidden: () -> Boolean,
    onChannel: (Int) -> Unit,
    onProfile: () -> Unit,
    onCustomize: (X360TileSpec) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val sound = LocalX360Sound.current
    val focus = remember { FocusRequester() }
    val repeat = remember { NavRepeat() }
    val swap = LocalSwapConfirm.current
    val page = pages[channel]
    // The tile in front outlives the screen it opened: back from settings, the row stands where it was.
    var kept by rememberSaveable { mutableStateOf("") }
    val wanted = picks[page.channel] ?: kept
    val at = page.tiles.indexOfFirst { it.key == wanted }.coerceAtLeast(0)
    val spec = page.tiles.getOrNull(at)
    val row = remember { Animatable(at.toFloat()) }
    val drag = remember { mutableFloatStateOf(0f) }
    val roll = remember { Animatable(channel.toFloat()) }
    val unfold = remember { Animatable(1f) }
    // The channel whose row is on the screen, and the one that is folding away.
    var shown by remember { mutableIntStateOf(channel) }
    var leaving by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    fun pick(i: Int) {
        val t = page.tiles.getOrNull(i) ?: return
        picks[page.channel] = t.key
        kept = t.key
    }

    LaunchedEffect(channel, at) {
        if (shown != channel) {
            leaving = shown to row.value.roundToInt()
            shown = channel
            unfold.snapTo(0f)
            row.snapTo(at.toFloat())
        } else if (row.targetValue != at.toFloat() || row.value != at.toFloat()) row.animateTo(at.toFloat(), tween(NXE_MOVE_MS, easing = NxeEase))
    }
    LaunchedEffect(channel) {
        val target = nxeNearest(roll.value, channel, pages.size)
        if (roll.value != target) launch { roll.animateTo(target, tween(NXE_ROLL_MS, easing = NxeRollEase)) }
        snapshotFlow { shown == channel }.collect { here ->
            if (here && unfold.value < 1f) {
                unfold.animateTo(1f, tween(NXE_UNFOLD_MS, easing = LinearEasing))
                leaving = null
            }
        }
    }

    fun step(by: Int) {
        val next = nxeStep(at, by, page.tiles.size)
        if (next == at) { sound(X360Sound.EDGE); return }
        sound(X360Sound.MOVE)
        pick(next)
    }
    fun toChannel(by: Int) {
        val n = pages.size
        // A channel is entered at its first tile, as the console did.
        val next = ((channel + by) % n + n) % n
        picks.remove(pages[next].channel)
        kept = ""
        onChannel(next)
    }
    fun open(t: X360TileSpec) { kept = t.key; sound(t.sound); t.onActivate() }
    fun details() {
        val t = spec ?: return
        val d = t.onDetails
        if (d != null) { kept = t.key; sound(X360Sound.OPEN); d() } else onCustomize(t)
    }

    fun onKey(e: KeyEvent): Boolean {
        if (paused) return false
        val code = e.nativeKeyEvent.keyCode
        val dir = when (code) {
            AndroidKeyEvent.KEYCODE_DPAD_LEFT -> 1
            AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> 2
            AndroidKeyEvent.KEYCODE_DPAD_UP -> 3
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> 4
            else -> 0
        }
        if (dir != 0) {
            if (e.type == KeyEventType.KeyUp) repeat.release()
            else if (e.type == KeyEventType.KeyDown && repeat.press(dir, SystemClock.uptimeMillis())) when (dir) {
                1 -> step(-1)
                2 -> step(1)
                // The names above the chosen one are the channels before it.
                3 -> toChannel(-1)
                else -> toChannel(1)
            }
            return true
        }
        // A arrives as DPAD_CENTER (MainActivity turns the pad's confirm button into it).
        if (code == AndroidKeyEvent.KEYCODE_DPAD_CENTER || code == AndroidKeyEvent.KEYCODE_ENTER || code == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) spec?.let(::open)
            return true
        }
        return when (padButtonOf(e)) {
            PadButton.LB -> { step(-NXE_SKIP); true }
            PadButton.RB -> { step(NXE_SKIP); true }
            PadButton.X -> if (spec != null) { details(); true } else false
            PadButton.Y -> spec?.onPin?.let { it(); true } ?: false
            else -> false
        }
    }

    val density = LocalDensity.current
    val tilePx = with(density) { m.px(NXE_DRAG_TILE).toPx() }
    val channelPx = with(density) { m.px(NXE_DRAG_CHANNEL).toPx() }
    val dragged by rememberUpdatedState<(Float) -> Unit> { by ->
        val to = nxeStep(at, by.roundToInt(), page.tiles.size)
        scope.launch {
            // The row is where the finger left it, and goes on from there.
            row.snapTo(row.value + drag.floatValue)
            drag.floatValue = 0f
            if (to != at) { sound(X360Sound.MOVE); pick(to) } else row.animateTo(at.toFloat(), tween(NXE_MOVE_MS, easing = NxeEase))
        }
    }
    val lastTile by rememberUpdatedState(page.tiles.lastIndex)
    val changeChannel by rememberUpdatedState<(Int) -> Unit> { toChannel(it) }

    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .onPreviewKeyEvent { onKey(it) }
            .focusable()
            .pointerInput(tilePx, channelPx) {
                var x = 0f
                var y = 0f
                // 0 until the finger has said which way it goes, then 1 along the row or 2 between channels.
                var way = 0
                detectDragGestures(
                    onDragStart = { x = 0f; y = 0f; way = 0 },
                    // A short flick is a step too.
                    onDragEnd = { if (way == 1) { val d = drag.floatValue; dragged(if (abs(d) in 0.14f..0.5f) (if (d > 0) 1f else -1f) else d) } },
                    onDragCancel = { if (way == 1) dragged(0f) },
                ) { change, amount ->
                    change.consume()
                    x += amount.x
                    y += amount.y
                    if (way == 0) way = if (abs(x) >= abs(y)) 1 else 2
                    if (way == 1) {
                        val v = row.value
                        drag.floatValue = (-x / tilePx).coerceIn(-0.35f - v, lastTile + 0.35f - v)
                    } else if (abs(y) >= channelPx) {
                        // Pulling the list down brings the names above it to the front.
                        changeChannel(if (y > 0) -1 else 1)
                        y = 0f
                    }
                }
            },
    ) {
        leaving?.let { (was, front) ->
            pages.getOrNull(was)?.let { old ->
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - unfold.value * 4f).coerceIn(0f, 1f) }) {
                    // Gone in a quarter of the move: the two in front are all that is seen of it.
                    for (i in front..minOf(front + 1, old.tiles.lastIndex)) key(was, old.tiles[i].key) {
                        NxeRowTile(old.tiles[i], m, false, false, profilePicture, { (i - front).toFloat() }, { 1f }, { 1f }, {}, null)
                    }
                }
            }
        }
        val here = pages.getOrNull(shown) ?: page
        val range by remember(here.tiles.size, shown) {
            derivedStateOf {
                val p = row.value + drag.floatValue
                (floor(p).toInt() - 1).coerceAtLeast(0)..(floor(p).toInt() + NXE_VISIBLE).coerceAtMost(here.tiles.lastIndex)
            }
        }
        // A new row is built two tiles a frame, from the front: the ones behind are still folded under it.
        var built by remember(shown) { mutableIntStateOf(2) }
        LaunchedEffect(shown) { while (built <= NXE_VISIBLE + 2) { androidx.compose.runtime.withFrameNanos { }; built += 2 } }
        for (i in range) {
            if (i - range.first >= built && i > at) continue
            val t = here.tiles[i]
            key(shown, t.key) {
                NxeRowTile(
                    t, m, focused = shown == channel && i == at, live = abs(i - at) <= 1, picture = profilePicture,
                    behind = { i - row.value - drag.floatValue },
                    // The row unfolds out of the front tile when its channel comes, each tile a little after the one before.
                    spread = {
                        if (unfold.value >= 1f) 1f
                        else NxeRollEase.transform(((unfold.value * NXE_UNFOLD_MS - (i - row.value).coerceAtLeast(0f) * 30f) / 400f).coerceIn(0f, 1f))
                    },
                    // And swings in from the left edge when the dashboard does.
                    arrived = {
                        if (entry.value >= 1f) 1f
                        else NxeFlipEase.transform(((entry.value * X360_ENTRY_MS - 80f - (i - row.value).coerceAtLeast(0f) * 45f) / 420f).coerceIn(0f, 1f))
                    },
                    onTap = {
                        if (i == at) open(t) else { sound(X360Sound.MOVE); pick(i) }
                    },
                    onLongPress = { pick(i); t.onDetails?.let { sound(X360Sound.OPEN); it() } ?: onCustomize(t) },
                )
            }
        }

        NxeChannelNames(m, labels, channel, { roll.value }, { (entry.value * 3f).coerceIn(0f, 1f) }) { i ->
            picks.remove(pages[i].channel)
            kept = ""
            onChannel(i)
        }

        if (page.tiles.isNotEmpty()) Text(
            stringResource(R.string.x360_count_of, at + 1, page.tiles.size),
            style = x360Style(m.px(24f).atLeast(11.dp)).copy(shadow = Shadow(Color.White.copy(alpha = 0.55f), Offset(0f, 1.5f), 2f)),
            color = Color(0xFF2B2F31), maxLines = 1,
            modifier = Modifier.offset(m.left, m.tileTop + m.px(NXE_TILE_H + 9f)).graphicsLayer { alpha = (entry.value * 2f - 1f).coerceIn(0f, 1f) },
        )

        NxePlayer(m, profileName, profileLine, profilePicture, onProfile, Modifier.align(Alignment.TopEnd))

        // The pad's buttons along the foot; each works as a tap too. The Guide and the Start menu have their own, so this steps aside for them.
        val hiddenNow by rememberUpdatedState(legendHidden)
        val fade = remember { Animatable(1f) }
        LaunchedEffect(Unit) {
            snapshotFlow { hiddenNow() }.collect { hide -> scope.launch { fade.animateTo(if (hide) 0f else 1f, tween(160)) } }
        }
        val hints = buildList<Triple<String, String, () -> Unit>> {
            add(Triple(if (swap) "B" else "A", stringResource(R.string.x360_select)) { spec?.let(::open) })
            if (spec?.onDetails != null) add(Triple("X", stringResource(R.string.x360_details)) { details() })
            else if (spec?.look is X360Look.Action) add(Triple("X", stringResource(R.string.x360_tile_edit)) { details() })
            if (spec?.onPin != null) add(Triple("Y", stringResource(R.string.x360_pin)) { spec.onPin.invoke() })
            add(Triple("Back", stringResource(R.string.x360_legend_guide)) { onProfile() })
        }
        NxeLegend(m, hints, { !hiddenNow() }, Modifier.align(Alignment.BottomStart).zIndex(200f).graphicsLayer { alpha = fade.value })

        NxeOrb(
            m.px(if (m.portrait) 64f else 72f),
            Modifier.align(Alignment.BottomEnd).padding(end = m.left, bottom = m.legendFoot - m.px(if (m.portrait) 14f else 18f)),
            stringResource(R.string.x360_legend_guide), onProfile,
        )
    }
    LaunchedEffect(paused) { if (!paused) runCatching { focus.requestFocus() } }
}

internal fun Dp.atLeast(min: Dp): Dp = if (this < min) min else this

/** One tile at its place in the row; where that is is read as it is drawn, so a row that moves is not laid out again. */
@Composable
private fun NxeRowTile(
    spec: X360TileSpec,
    m: NxeMetrics,
    focused: Boolean,
    live: Boolean,
    picture: Any?,
    behind: () -> Float,
    spread: () -> Float,
    arrived: () -> Float,
    onTap: () -> Unit,
    onLongPress: (() -> Unit)?,
) {
    // A row that folds out of its front tile: every tile starts there.
    val place = { behind().let { if (it > 0f) it * spread() else it } }
    // Nearer tiles stand over the ones further back.
    val order by remember { derivedStateOf { 100f - behind() } }
    NxeTileFrame(
        m, spec.look.spoken, focused, m.px(NXE_TILE_W), m.px(NXE_TILE_H), behind = place, onTap = onTap, onLongPress = onLongPress,
        modifier = Modifier
            .offset(m.left, m.tileTop)
            .zIndex(order)
            .graphicsLayer {
                val s = nxeSlot(place())
                val f = m.px(1f).toPx()
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = s.x * f
                translationY = s.y * f
                scaleX = s.w / NXE_TILE_W
                scaleY = s.w / NXE_TILE_W
                val a = arrived()
                if (a < 1f) {
                    rotationY = -98f * (1f - a)
                    cameraDistance = 14f
                }
                alpha = if (a <= 0f) 0f else s.alpha
            },
    ) { NxeTileBody(spec, m, live, picture) }
}

/** The channels' names, the chosen one at the foot of the list. */
@Composable
private fun BoxScope.NxeChannelNames(m: NxeMetrics, labels: List<String>, channel: Int, position: () -> Float, shown: () -> Float, onChannel: (Int) -> Unit) {
    val style = x360Style(m.px(NXE_CHANNEL_SIZE)).copy(shadow = SceneInk)
    val lineH = m.px(NXE_CHANNEL_SIZE * 1.22f)
    labels.forEachIndexed { i, label ->
        Text(
            label, style = style, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .offset(m.left, m.tileTop - m.px(20f) - lineH)
                .graphicsLayer {
                    val r = nxeRow(nxeStepsAbove(position(), i, labels.size), labels.size)
                    transformOrigin = TransformOrigin(0f, 1f)
                    translationY = -m.px(r.up).toPx()
                    scaleX = r.size / NXE_CHANNEL_SIZE
                    scaleY = r.size / NXE_CHANNEL_SIZE
                    alpha = r.alpha * shown()
                }
                .pointerInput(i) { detectTapGestures { onChannel(i) } }
                .semantics { role = Role.Tab; selected = i == channel },
        )
    }
}

/** Who plays, top right: the name, a line under it, and the picture. A tap opens the Guide. */
@Composable
private fun NxePlayer(m: NxeMetrics, name: String, line: String, picture: Any?, onClick: () -> Unit, modifier: Modifier) {
    Row(
        modifier.padding(end = m.left, top = m.profileTop)
            .pointerInput(onClick) { detectTapGestures { onClick() } }
            .semantics(mergeDescendants = true) { role = Role.Button },
        horizontalArrangement = Arrangement.spacedBy(m.px(14f)),
    ) {
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.widthIn(max = m.px(420f))) {
            Text(name, style = x360Style(m.px(26f).atLeast(12.dp), FontWeight.Medium).copy(shadow = SceneInk), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(line, style = x360Style(m.px(19f).atLeast(10.dp)).copy(shadow = SceneInk), color = Color.White.copy(alpha = 0.88f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        X360Gamerpic(picture, Modifier.size(m.px(60f).atLeast(28.dp)).border(m.px(2f).atLeast(1.dp), Color.White.copy(alpha = 0.9f)))
    }
}

/** The buttons along the foot, with a word each. */
@Composable
internal fun NxeLegend(m: NxeMetrics, hints: List<Triple<String, String, () -> Unit>>, live: () -> Boolean, modifier: Modifier) {
    Row(
        modifier.padding(start = m.left, bottom = m.legendFoot),
        horizontalArrangement = Arrangement.spacedBy(m.px(if (m.portrait) 22f else 34f)), verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((button, label, act) in hints) {
            val run by rememberUpdatedState(act)
            Row(
                Modifier.pointerInput(button) { detectTapGestures { if (live()) run() } },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.px(12f)),
            ) {
                ButtonGlyph(button, size = m.px(32f).atLeast(18.dp))
                Text(label.capitalized(), style = x360Style(m.px(22f).atLeast(11.dp)).copy(shadow = SceneInk), color = Color.White, maxLines = 1)
            }
        }
    }
}

/** The silver ball at the foot of the page, with the app's own mark on it. It opens the Guide. */
@Composable
internal fun NxeOrb(size: Dp, modifier: Modifier = Modifier, description: String? = null, onClick: (() -> Unit)? = null) {
    val tap by rememberUpdatedState(onClick)
    Box(
        modifier.size(size)
            .drawBehind { drawNxeOrb() }
            .then(
                if (onClick == null) Modifier
                else Modifier.pointerInput(Unit) { detectTapGestures { tap?.invoke() } }
                    .semantics(mergeDescendants = true) { role = Role.Button; if (description != null) contentDescription = description },
            ),
        contentAlignment = Alignment.Center,
    ) { XdLogo(size = size * 0.56f) }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNxeOrb() {
    // The shadow stays inside the box: a fade draws this in a layer of its own, which would cut it square.
    val out = size.minDimension / 2f
    val r = out * 0.86f
    val c = center - Offset(0f, out * 0.06f)
    drawCircle(Brush.radialGradient(0.78f to Color.Black.copy(alpha = 0.34f), 1f to Color.Transparent, center = center, radius = out), out, center)
    drawCircle(Brush.radialGradient(listOf(Color.White, Color(0xFFDDE1DF), Color(0xFF8D9492), Color(0xFF5A605E)), center = c + Offset(-r * 0.25f, -r * 0.4f), radius = r * 1.55f), r, c)
    // The light on its upper half.
    drawOval(
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.85f), Color.White.copy(alpha = 0f)), startY = c.y - r * 0.94f, endY = c.y + r * 0.1f),
        topLeft = Offset(c.x - r * 0.74f, c.y - r * 0.94f), size = Size(r * 1.48f, r * 1.04f),
    )
}
