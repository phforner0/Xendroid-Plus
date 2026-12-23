package xendroid.compose.ui.x360

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import xendroid.compose.ui.library.CoverArt

private val TileInk = Shadow(Color.Black.copy(alpha = 0.65f), Offset(0f, 1.5f), 3f)

@Composable
private fun NxeMetrics.type(size: Float, weight: FontWeight = FontWeight.Normal): TextStyle = x360Style(px(size), weight).copy(shadow = TileInk)

/** The words of a tile, written with capitals here (the 2012 dashboard's are all lower case). */
internal fun nxeLabel(text: String): String = text.titled()

/**
 * A tile of the row and its reflection on the floor. It is always drawn at the front tile's size
 * ([width] by [height]) and shrunk to its place by whoever lays the row; [behind] is how far back it
 * is (0 in front), which shades the side that the tile before it stands over.
 */
@Composable
internal fun NxeTileFrame(
    m: NxeMetrics,
    spoken: String,
    focused: Boolean,
    width: Dp,
    height: Dp,
    behind: () -> Float,
    onTap: () -> Unit,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val sink by animateFloatAsState(if (pressed) 0.97f else 1f, tween(90), label = "nxe-press")
    val tap by rememberUpdatedState(onTap)
    val long by rememberUpdatedState(onLongPress)
    val picture = rememberGraphicsLayer()
    val shape = RoundedCornerShape(m.px(6f))
    // The box holds the reflection too: while the row fades, it is drawn in a layer cut to its own size.
    Box(modifier.size(width, height + m.px(NXE_REFLECTION))) {
        Box(
            Modifier.size(width, height)
                .graphicsLayer { scaleX = sink; scaleY = sink }
                .drawWithContent {
                    picture.record { this@drawWithContent.drawContent() }
                    drawLayer(picture)
                    // The tile again, upside down under itself, fading into the floor.
                    val reach = m.px(NXE_REFLECTION).toPx()
                    val under = Rect(0f, size.height, size.width, size.height + reach)
                    drawIntoCanvas { canvas ->
                        canvas.saveLayer(under, Paint())
                        canvas.clipRect(under)
                        withTransform({ translate(0f, size.height * 2f); scale(1f, -1f, Offset.Zero) }) { drawLayer(picture) }
                        drawRect(
                            Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.17f), 1f to Color.Transparent, startY = under.top, endY = under.bottom - 1f),
                            // Past the layer's edges, so no line of it is left whole there.
                            topLeft = under.topLeft - Offset(2f, 0f), size = Size(under.width + 4f, under.height + 2f), blendMode = BlendMode.DstIn,
                        )
                        canvas.restore()
                    }
                }
                .clip(shape)
                .pointerInput(onLongPress != null) {
                    detectTapGestures(
                        onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                        onLongPress = if (onLongPress != null) { _ -> long?.invoke() } else null,
                        onTap = { tap() },
                    )
                }
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = spoken
                    selected = focused
                    onClick { tap(); true }
                },
        ) {
            content()
            // The shade of the tile in front. A layer of its own, so a moving row changes one alpha and no tile is drawn again.
            Box(
                Modifier.matchParentSize().graphicsLayer { alpha = behind().coerceIn(0f, 1f) }.drawWithCache {
                    val reach = size.width * 0.11f
                    val shade = Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.38f), Color.Transparent), 0f, reach)
                    onDrawBehind { drawRect(shade, size = Size(reach, size.height)) }
                },
            )
        }
    }
}

/** What stands on a tile, by what it shows. [live]: near enough to the front for the player's avatar to move. */
@Composable
internal fun NxeTileBody(spec: X360TileSpec, m: NxeMetrics, live: Boolean, picture: Any?) {
    when (val look = spec.look) {
        is X360Look.Action -> ActionTile(spec.key, look.label, look.detail, look.icon, m)
        is X360Look.Search -> ActionTile(spec.key, look.query.ifBlank { look.hint }, null, xendroid.compose.ui.design.XdIcons.search, m, typed = look.query.isNotBlank())
        is X360Look.GameArt -> GameTile(look, m)
        is X360Look.Avatar -> PlayerTile(look, m, live, picture)
        is X360Look.Note -> Box(Modifier.fillMaxSize().nxeTileFace(spec.key.hashCode()), contentAlignment = Alignment.Center) {
            Text(look.text.capitalized(), style = m.type(30f), color = Color.White, textAlign = TextAlign.Center, maxLines = 3,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(m.px(30f)))
        }
    }
}

/** A tile's name and the line under it, where the green has gone dark. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.TileWords(m: NxeMetrics, label: String, detail: String?) {
    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = m.px(20f), end = m.px(20f), bottom = m.px(if (detail == null) 42f else 20f))) {
        Text(label, style = m.type(31f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (detail != null) Text(detail.capitalized(), style = m.type(20f), color = Color.White.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ActionTile(key: String, words: String, detail: String?, icon: ImageVector, m: NxeMetrics, typed: Boolean = false) {
    val context = LocalContext.current
    val revision = X360Custom.revision
    val own = remember(revision, key) { X360Custom.tileImage(context, key) }
    val ownTitle = remember(revision, key) { X360Custom.tileTitle(context, key) }
    Box(Modifier.fillMaxSize().nxeTileFace(key.hashCode())) {
        if (own != null) {
            AsyncImage(own, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(FootOfPicture))
        } else NxeGlossIcon(icon, Modifier.align(Alignment.TopCenter).offset(y = m.px(62f)).size(m.px(176f)))
        // What the player typed stays as it was typed.
        TileWords(m, ownTitle ?: if (typed) words else nxeLabel(words), detail)
    }
}

private val FootOfPicture = Brush.verticalGradient(0.52f to Color.Transparent, 0.82f to Color(0xB3101800), 1f to Color(0xF0101800))

/** A glyph as the tiles carry it: white glass, its lower part taking the tile's green, with a soft shadow. */
@Composable
internal fun NxeGlossIcon(icon: ImageVector, modifier: Modifier) {
    Box(modifier) {
        Icon(icon, null, Modifier.fillMaxSize().offset(y = Dp(2f)), tint = Color(0x40203400))
        Icon(
            icon, null,
            Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                drawRect(GlossBrush(size), blendMode = BlendMode.SrcIn)
            },
            tint = Color.White,
        )
    }
}

@Suppress("FunctionName")
private fun GlossBrush(size: Size) = Brush.verticalGradient(
    0f to Color.White, 0.44f to Color(0xFFF1F4E8), 0.60f to Color(0xFFE2EDB9), 1f to Color(0xFFC4DC3C), startY = 0f, endY = size.height,
)

/** The picture behind a cover: the cover itself read very small and stretched, which blurs it without the cost of a blur on every frame. */
@Composable
internal fun NxeSoftArt(model: Any, modifier: Modifier) {
    val context = LocalContext.current
    val small = remember(model) {
        val b = if (model is ImageRequest) model.newBuilder(context) else ImageRequest.Builder(context).data(model)
        b.size(20, 20).precision(coil.size.Precision.INEXACT).memoryCacheKey("nxe-soft:${(model as? ImageRequest)?.data ?: model}").build()
    }
    AsyncImage(small, null, modifier, contentScale = ContentScale.Crop)
}

@Composable
private fun GameTile(look: X360Look.GameArt, m: NxeMetrics) {
    val context = LocalContext.current
    val hero = remember(X360Custom.revision, look.game.titleId) { X360Custom.hero(context, look.game.titleId) }
    Box(Modifier.fillMaxSize().background(X360Colors.gameBase)) {
        if (hero != null) AsyncImage(hero, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else {
            NxeSoftArt(look.art.model, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.22f)))
            NxeCover(
                look.art, m,
                Modifier.align(Alignment.TopCenter).offset(y = m.px(if (look.art.smart) 74f else 16f))
                    .then(if (look.art.smart) Modifier.size(m.px(150f)) else Modifier.size(m.px(188f), m.px(262f))),
            )
        }
        Box(Modifier.fillMaxSize().background(FootOfPicture))
        TileWords(m, look.title, look.line)
    }
}

@Composable
private fun NxeCover(art: CoverArt, m: NxeMetrics, modifier: Modifier) {
    AsyncImage(art.model, null, modifier.clip(RoundedCornerShape(m.px(3f))), contentScale = ContentScale.Fit)
}

/** The player's tile: the name and the picture, the games played last, and the avatar standing at the right. */
@Composable
private fun PlayerTile(look: X360Look.Avatar, m: NxeMetrics, live: Boolean, picture: Any?) {
    Box(Modifier.fillMaxSize().nxeTileFace(2005)) {
        Column(Modifier.padding(start = m.px(20f), top = m.px(20f)).width(m.px(270f))) {
            Row(horizontalArrangement = Arrangement.spacedBy(m.px(14f)), verticalAlignment = Alignment.CenterVertically) {
                X360Gamerpic(picture, Modifier.size(m.px(72f)).border(m.px(2f), Color.White.copy(alpha = 0.9f)))
                Text(look.name, style = m.type(30f), color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(look.line.capitalized(), style = m.type(19f), color = Color.White.copy(alpha = 0.92f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = m.px(14f)))
        }
        Row(Modifier.align(Alignment.BottomStart).padding(start = m.px(20f), bottom = m.px(26f)), horizontalArrangement = Arrangement.spacedBy(m.px(8f))) {
            for (c in look.covers.take(4)) {
                AsyncImage(c.model, null, Modifier.size(m.px(55f)).clip(RoundedCornerShape(m.px(3f))).background(Color.Black.copy(alpha = 0.25f)), contentScale = ContentScale.Crop)
            }
        }
        val stand = Modifier.align(Alignment.BottomEnd).padding(end = m.px(18f), bottom = m.px(4f)).size(m.px(170f), m.px(346f))
        if (live) X360Avatar(stand) else X360Figure(stand)
    }
}
