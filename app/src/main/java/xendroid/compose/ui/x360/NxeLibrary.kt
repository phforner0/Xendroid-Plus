package xendroid.compose.ui.x360

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import xendroid.compose.R
import xendroid.compose.data.Game
import xendroid.compose.ui.design.LocalSwapConfirm
import xendroid.compose.ui.design.XdIcons
import xendroid.compose.ui.library.CoverArt

/** The box in front, in reference pixels: the shape of a game's cover, as tall as a tile. */
private const val BOX_W = 274f
private const val BOX_H = NXE_TILE_H
/** How much of a box the row leaves of the one behind it, against how the tiles overlap. */
private const val BOX_PITCH = 0.86f
private const val BOXES_SEEN = 11

/** Where a box [s] steps behind the front one is: the first ones stand side by side, the rest run back as the dashboard's tiles do. */
internal fun nxeBox(s: Float): NxeSlot {
    val t = nxeSlot(if (s <= 0f) s else s * (NXE_VISIBLE / BOXES_SEEN.toFloat()))
    return NxeSlot(t.x * BOX_PITCH, t.y, t.w / NXE_TILE_W * BOX_W, t.alpha)
}

/**
 * The game library on the 2008 dashboard: the boxes standing in a row that runs back to the right, the
 * chosen one in front at the left with its name and when it was played under it. The keys, what is
 * shown and in what order are [X360GamesView]'s; [choices] are its two ("show me" and "sort").
 */
@Composable
internal fun BoxScope.NxeLibrary(
    m: NxeMetrics,
    title: String,
    games: List<Game>,
    at: Int,
    onRow: Boolean,
    art: (Game) -> CoverArt,
    line: @Composable (Game) -> String,
    pinned: (Game) -> Boolean,
    onPick: (Int) -> Unit,
    onPlay: (Game) -> Unit,
    onDetails: (Game) -> Unit,
    onPin: (Game) -> Unit,
    onBack: () -> Unit,
    choices: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val swap = LocalSwapConfirm.current
    val row = remember { Animatable(at.toFloat()) }
    val drag = remember { mutableFloatStateOf(0f) }
    val shade = Shadow(Color.Black.copy(alpha = 0.45f), Offset(0f, 1.5f), 3f)
    LaunchedEffect(at, games.size) {
        val to = at.toFloat()
        // A long way (another filter, the end of the list) is not flown through.
        if (abs(row.value - to) > BOXES_SEEN) row.snapTo(to + if (to > row.value) -2f else 2f)
        row.animateTo(to, tween(NXE_MOVE_MS, easing = NxeEase))
    }
    val stepPx = with(LocalDensity.current) { m.px(190f).toPx() }
    val release by rememberUpdatedState<() -> Unit> {
        val moved = drag.floatValue
        val by = if (abs(moved) in 0.16f..0.5f) (if (moved > 0) 1 else -1) else moved.roundToInt()
        val to = nxeStep(at, by, games.size)
        scope.launch {
            row.snapTo(row.value + drag.floatValue)
            drag.floatValue = 0f
            if (to != at) onPick(to) else row.animateTo(at.toFloat(), tween(NXE_MOVE_MS, easing = NxeEase))
        }
    }
    Box(
        Modifier.fillMaxSize().pointerInput(games.size, stepPx) {
            detectHorizontalDragGestures(onDragEnd = { release() }, onDragCancel = { release() }) { change, amount ->
                change.consume()
                drag.floatValue = (drag.floatValue - amount / stepPx).coerceIn(-0.35f - row.value, games.lastIndex.coerceAtLeast(0) + 0.35f - row.value)
            }
        },
    )
    Box(Modifier.offset(m.left - m.px(8f), m.tileTop - m.px(if (m.portrait) 230f else 214f))) { choices() }
    Text(
        nxeLabel(title), style = x360Style(m.px(NXE_CHANNEL_SIZE)).copy(shadow = shade), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.offset(m.left, m.tileTop - m.px(20f + NXE_CHANNEL_SIZE * 1.22f)).width(m.width - m.left * 2),
    )
    if (games.isEmpty()) Text(
        stringResource(R.string.x360_nothing_here).capitalized(), style = x360Style(m.px(30f)).copy(shadow = shade), color = Color.White,
        modifier = Modifier.offset(m.left, m.tileTop + m.px(40f)),
    )
    val range by remember(games.size) {
        derivedStateOf {
            val p = floor(row.value + drag.floatValue).toInt()
            (p - 1).coerceAtLeast(0)..(p + BOXES_SEEN).coerceAtMost(games.lastIndex)
        }
    }
    for (i in range) {
        val g = games.getOrNull(i) ?: continue
        key(g.stableId) {
            val behind = { i - row.value - drag.floatValue }
            val order by remember(i) { derivedStateOf { 100f - behind() } }
            NxeTileFrame(
                m, g.name, focused = onRow && i == at, width = m.px(BOX_W), height = m.px(BOX_H), behind = { behind() * 0.7f },
                onTap = { if (i == at && onRow) onPlay(g) else onPick(i) }, onLongPress = { onPick(i); onDetails(g) },
                modifier = Modifier.offset(m.left, m.tileTop).zIndex(order).graphicsLayer {
                    val s = nxeBox(behind())
                    val f = m.px(1f).toPx()
                    transformOrigin = TransformOrigin(0f, 0f)
                    translationX = s.x * f
                    translationY = s.y * f
                    scaleX = s.w / BOX_W
                    scaleY = s.w / BOX_W
                    alpha = s.alpha
                },
            ) { NxeGameBox(m, g, art(g), pinned(g)) }
        }
    }
    games.getOrNull(at)?.let { g ->
        // The scene's floor is light here, so these words are dark, as the count under the dashboard's tiles is.
        val light = Shadow(Color.White.copy(alpha = 0.5f), Offset(0f, 1.5f), 2f)
        Column(Modifier.offset(m.left, m.tileTop + m.px(NXE_TILE_H + 8f)).width(m.width - m.left * 2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(m.px(18f)), verticalAlignment = Alignment.Bottom) {
                Text(g.name, style = x360Style(m.px(27f).atLeast(12.dp), FontWeight.Medium).copy(shadow = light), color = Color(0xFF1B1F21), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Text(stringResource(R.string.x360_count_of, at + 1, games.size), style = x360Style(m.px(21f).atLeast(10.dp)).copy(shadow = light),
                    color = Color(0xFF2B2F31), maxLines = 1)
            }
            Text(line(g).capitalized(), style = x360Style(m.px(20f).atLeast(10.dp)).copy(shadow = light), color = Color(0xFF2B2F31), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val g = games.getOrNull(at)
    NxeLegend(
        m,
        buildList {
            if (g != null) {
                add(Triple(if (swap) "B" else "A", stringResource(R.string.x360_play)) { onPlay(g) })
                add(Triple("X", stringResource(R.string.x360_details)) { onDetails(g) })
                add(Triple("Y", stringResource(R.string.x360_pin)) { onPin(g) })
            }
            add(Triple(if (swap) "A" else "B", stringResource(R.string.x360_back)) { onBack() })
        },
        { true }, Modifier.align(Alignment.BottomStart).zIndex(200f),
    )
}

/** A game's cover filling its box; a game with only an icon has it in the middle of its own colours, its name under it. */
@Composable
private fun NxeGameBox(m: NxeMetrics, game: Game, art: CoverArt, pinned: Boolean) {
    Box(Modifier.fillMaxSize().background(X360Colors.gameBase)) {
        if (art.smart) {
            NxeSoftArt(art.model, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.15f), Color.Black.copy(alpha = 0.6f)))))
            AsyncImage(art.model, null, Modifier.align(Alignment.Center).offset(y = -m.px(24f)).size(m.px(140f)), contentScale = ContentScale.Fit)
            Text(game.name, style = x360Style(m.px(24f)), color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(m.px(16f)))
        } else AsyncImage(art.model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (pinned) Icon(XdIcons.pin, null, Modifier.align(Alignment.TopEnd).padding(m.px(10f)).size(m.px(28f)), tint = Color.White)
    }
}
