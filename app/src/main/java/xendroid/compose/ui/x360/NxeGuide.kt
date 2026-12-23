package xendroid.compose.ui.x360

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.abs

private val BladeEase = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
private const val BLADE_MS = 280
/** A closed blade's width, and a line's height, on the guide's picture of 1280×720. */
private const val BLADE_W = 54f
private const val LINE_H = 46f

/** The chosen line's green, split across its middle as glass is. */
internal val NxeGlassGreen = Brush.verticalGradient(
    0f to Color(0xFF86B33A), 0.47f to Color(0xFF74A41F), 0.53f to Color(0xFF5B9000), 1f to Color(0xFF639A00),
)
private val BladeLight = Color(0xFFCFDADC)
private val BladeLightFoot = Color(0xFFAEBAC0)
private val BladeOpen = Color(0xFF28343D)

/** How far along a blade is: closed blades stand side by side, and the ones after the open blade are past its page. */
internal fun nxeBladeLeft(i: Int, open: Float, bladeW: Float, pageW: Float): Float = i * bladeW + (i - open).coerceIn(0f, 1f) * pageW

/**
 * The Guide as the 2008 console had it: blades that slide over one another. The open one is slate, its
 * name turned on end beside its lines; the others stand either side as pale strips. It is the same
 * Guide ([X360Guide] has its keys, its tabs and what they do); only the drawing is this one's.
 */
@Composable
internal fun NxeGuideBlades(
    m: X360Metrics,
    profileName: String,
    profileLine: String,
    picture: Any?,
    tabs: List<X360GuideTab>,
    tab: Int,
    item: Int,
    /** How far below its place it still is as it opens, in reference pixels. */
    rise: () -> Float,
    onTab: (Int) -> Unit,
    onChoose: (Int) -> Unit,
) {
    val refW = if (m.portrait) 720f else 1280f
    val pageW = if (m.portrait) 680f - BLADE_W * tabs.size else 600f
    val total = pageW + BLADE_W * tabs.size
    val bodyH = GUIDE_ROWS * LINE_H + 20f
    val open by animateFloatAsState(tab.toFloat(), tween(BLADE_MS, easing = BladeEase), label = "nxe-blade")
    val toTab by rememberUpdatedState(onTab)
    val choose by rememberUpdatedState(onChoose)
    Column(
        Modifier
            .offset(m.canvasX + m.px((refW - total) / 2f), m.canvasY + m.px(if (m.portrait) 200f else 46f))
            .width(m.px(total))
            .graphicsLayer { translationY = m.px(rise()).toPx() }
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        GuideHead(m, rememberClockText(), profileName, profileLine, picture)
        Box(Modifier.fillMaxWidth().height(m.px(bodyH)).clipToBounds()) {
            tabs.forEachIndexed { i, t ->
                key(i) {
                    val name = if (t.isPlayer) profileName else t.label.titled()
                    Row(
                        Modifier
                            .zIndex(i.toFloat())
                            .width(m.px(BLADE_W + pageW)).fillMaxHeight()
                            .graphicsLayer {
                                translationX = m.px(nxeBladeLeft(i, open, BLADE_W, pageW)).toPx()
                                // The further blades stand a little lower, as if behind.
                                scaleY = 1f - 0.035f * abs(i - open).coerceAtMost(3f)
                            }
                            .clip(RoundedCornerShape(topStart = m.px(8f), bottomStart = m.px(8f)))
                            .background(GuidePaper),
                    ) {
                        Box(
                            Modifier.width(m.px(BLADE_W)).fillMaxHeight()
                                .drawBehind {
                                    val here = (1f - abs(i - open)).coerceIn(0f, 1f)
                                    drawRect(Brush.verticalGradient(listOf(lerp(BladeLight, BladeOpen, here), lerp(BladeLightFoot, BladeOpen, here))))
                                    // The edge where it meets the blade before it.
                                    drawRect(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.30f), Color.Transparent), 0f, size.width * 0.2f), size = Size(size.width * 0.2f, size.height))
                                    drawRect(Color.White.copy(alpha = 0.35f * (1f - here)), Offset(0f, 0f), Size(1.dp.toPx(), size.height))
                                }
                                .pointerInput(i) { detectTapGestures { toTab(i) } },
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            GuideVerticalText(
                                name, x360Style(m.px(25f).coerceAtLeast(12.dp)), if (i == tab) Color.White else Color(0xFF3D3D3D),
                                readsUp = false, modifier = Modifier.padding(top = m.px(17f)),
                            )
                        }
                        // A closed blade's page is under the next one: only the open one is made (and the one it slides over).
                        if (abs(i - open) < 1f) Column(Modifier.width(m.px(pageW)).fillMaxHeight().padding(m.px(10f))) {
                            t.items.take(GUIDE_ROWS).forEachIndexed { j, it -> NxeGuideLine(m, it, i == tab && j == item) { if (i == tab) choose(j) } }
                        }
                    }
                }
            }
        }
        GuideLegend(m)
    }
}

@Composable
private fun NxeGuideLine(m: X360Metrics, item: X360GuideItem, on: Boolean, onTap: () -> Unit) {
    val tap by rememberUpdatedState(onTap)
    Row(
        Modifier.fillMaxWidth().height(m.px(LINE_H))
            .then(if (on) Modifier.clip(RoundedCornerShape(m.px(3.4f))).background(NxeGlassGreen) else Modifier)
            .pointerInput(Unit) { detectTapGestures { tap() } }
            .padding(horizontal = m.px(14f)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.px(14f)),
    ) {
        Icon(item.icon, null, Modifier.size(m.px(24f)), tint = if (on) Color.White else Color(0xFFC0CBD1))
        Text(item.label.capitalized(), style = x360Style(m.px(23f).coerceAtLeast(12.dp), if (on) FontWeight.Medium else FontWeight.Normal), color = Color.White,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        item.detail?.let {
            Text(it, style = x360Style(m.px(17f).coerceAtLeast(11.dp)), color = if (on) Color.White else Color(0xFFC0CBD1), maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = minOf(160.dp, m.px(200f))))
        }
    }
}
