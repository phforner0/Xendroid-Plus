package xendroid.compose.ui.x360

import android.graphics.Bitmap
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.transform.Transformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xendroid.compose.R
import xendroid.compose.data.BoxArtScraper
import xendroid.compose.data.CoverStore
import xendroid.compose.data.Game
import xendroid.compose.data.SteamGridDb
import xendroid.compose.ui.design.LocalXdToast
import xendroid.compose.ui.design.Xd
import xendroid.compose.ui.design.XdIcons
import xendroid.compose.ui.design.XdSheet
import xendroid.compose.ui.design.XdText
import xendroid.compose.ui.design.focusRing
import xendroid.compose.ui.design.xdRound

/** Where the game art screen looks: two places online, or the player's own files. */
private enum class ArtSource(val label: Int, val icon: ImageVector) {
    STEAMGRIDDB(R.string.x360_art_src_sgdb, XdIcons.grid),
    UNITY(R.string.x360_boxart_src_unity, XdIcons.cloud),
    FILES(R.string.x360_art_src_files, XdIcons.folder),
}

/** The pictures a game has on the dashboard. */
private enum class ArtSlot { BOX, HERO }

/**
 * A game's art (X, or a long press, on a game → "game art"): where to look along the top (LB / RB:
 * SteamGridDB, XboxUnity or your files), and under it the game's two
 * pictures: its **box art** (my games & apps and the small tiles) and its **hero** (the big tiles
 * of home). A picks the one to change from the chosen place; X clears it.
 */
@Composable
internal fun X360GameArt(
    game: Game,
    boxArt: Any?,
    useBoxArt: suspend (BoxArtScraper.Candidate) -> Result<Unit>,
    onBoxArtFile: () -> Unit,
    onClearBoxArt: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val toast = LocalXdToast.current
    val scope = rememberCoroutineScope()
    val c = Xd.colors
    val titleId = remember(game.titleId) { CoverStore.normalize(game.titleId) }
    var source by remember { mutableStateOf(ArtSource.STEAMGRIDDB) }
    var picking by remember { mutableStateOf<ArtSlot?>(null) }
    var key by remember { mutableStateOf(X360Custom.steamGridDbKey(context) ?: "") }
    val revision = X360Custom.revision
    val hero = remember(revision, titleId) { X360Custom.hero(context, titleId) }
    val heroFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            when (X360Custom.importHero(context, titleId, uri)) {
                X360Custom.Result.OK -> toast.show(context.getString(R.string.x360_art_hero_saved, game.name))
                X360Custom.Result.TOO_BIG -> toast.show(context.getString(R.string.x360_art_too_big))
                else -> toast.show(context.getString(R.string.x360_custom_failed))
            }
        }
    }

    fun saveKey() = X360Custom.setSteamGridDbKey(context, key)

    fun open(slot: ArtSlot) {
        when {
            source == ArtSource.FILES ->
                if (slot == ArtSlot.BOX) onBoxArtFile() else heroFile.launch(arrayOf("image/*"))
            source == ArtSource.STEAMGRIDDB && key.isBlank() ->
                toast.show(context.getString(R.string.x360_art_need_key))
            else -> { saveKey(); picking = slot }
        }
    }

    fun clear(slot: ArtSlot) {
        if (slot == ArtSlot.BOX) onClearBoxArt() else X360Custom.clearHero(context, titleId)
    }

    fun moveSource(by: Int) {
        source = ArtSource.entries[(source.ordinal + by).mod(ArtSource.entries.size)]
    }

    XdSheet(
        onDismiss = { saveKey(); onDismiss() },
        title = game.name,
        subtitle = stringResource(R.string.x360_art_sub),
        wide = true,
    ) {
        Column(
            Modifier.onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_BUTTON_L1 -> { moveSource(-1); true }
                    AndroidKeyEvent.KEYCODE_BUTTON_R1 -> { moveSource(1); true }
                    else -> false
                }
            },
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Where from, as the screen's top row: LB  sources  RB.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Bumper("LB") { moveSource(-1) }
                ArtSource.entries.forEach { s ->
                    SourceTab(s, s == source, Modifier.weight(1f)) { source = s }
                }
                Bumper("RB") { moveSource(1) }
            }
            // The pictures, as they are now.
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Slot(
                    label = stringResource(R.string.x360_art_box),
                    use = stringResource(R.string.x360_art_box_use),
                    image = boxArt,
                    icon = XdIcons.image,
                    modifier = Modifier.width(SLOT_H * 0.72f),
                    onOpen = { open(ArtSlot.BOX) },
                    onClear = { clear(ArtSlot.BOX) },
                )
                Slot(
                    label = stringResource(R.string.x360_art_hero),
                    use = stringResource(R.string.x360_art_hero_use),
                    image = hero,
                    icon = XdIcons.monitor,
                    // The hero's shape: a little wider than square.
                    modifier = Modifier.width(SLOT_H * BoxArtScraper.BAND_RATIO),
                    fill = ContentScale.FillHeight,
                    onOpen = { open(ArtSlot.HERO) },
                    onClear = { clear(ArtSlot.HERO) },
                )
            }
            if (source == ArtSource.STEAMGRIDDB) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.x360_art_key), style = XdText.label, color = c.fg)
                    SecretField(key, { key = it.trim().take(64) }, placeholder = stringResource(R.string.x360_art_key))
                    Text(stringResource(R.string.x360_art_key_hint), style = XdText.small, color = c.fg3)
                }
            }
        }
    }

    picking?.let { slot ->
        val from = source
        val name = game.name
        X360ArtChoices(
            title = stringResource(if (slot == ArtSlot.BOX) R.string.x360_boxart_pick_title else R.string.x360_art_pick_hero, name),
            subtitle = stringResource(when {
                slot == ArtSlot.BOX -> R.string.x360_boxart_pick_sub
                from == ArtSource.STEAMGRIDDB -> R.string.x360_art_pick_hero_sub
                else -> R.string.x360_art_pick_hero_cover_sub
            }),
            wide = slot == ArtSlot.HERO,
            list = {
                withContext(Dispatchers.IO) {
                    runCatching {
                        when (from) {
                            ArtSource.STEAMGRIDDB -> SteamGridDb.find(
                                key, name, if (slot == ArtSlot.BOX) SteamGridDb.Kind.GRID else SteamGridDb.Kind.HERO,
                            )
                            ArtSource.UNITY -> titleId?.let { BoxArtScraper.unity(it) }.orEmpty()
                            ArtSource.FILES -> emptyList()
                        }
                    }.recoverCatching {
                        if (it is SteamGridDb.BadKey) error(context.getString(R.string.x360_art_bad_key)) else throw it
                    }
                }
            },
            use = { choice ->
                if (slot == ArtSlot.BOX) useBoxArt(choice)
                else withContext(Dispatchers.IO) {
                    // SteamGridDB's heroes are wide art; a cover gives a band across its front.
                    val jpeg = if (choice.source == BoxArtScraper.Source.STEAMGRIDDB) BoxArtScraper.downloadWide(choice.url)
                        else BoxArtScraper.downloadBand(choice.url)
                    if (jpeg != null && X360Custom.setHero(context, titleId, jpeg)) Result.success(Unit)
                    else Result.failure(IllegalStateException(context.getString(R.string.x360_boxart_failed)))
                }
            },
            onDone = {
                toast.show(context.getString(if (slot == ArtSlot.BOX) R.string.x360_boxart_found else R.string.x360_art_hero_saved, name))
            },
            onDismiss = { picking = null },
        )
    }
}

/**
 * The API key's field: dots unless the eye is pressed, no suggestions or autocorrect from the
 * keyboard (it must not learn the key), and the key itself never shown in a placeholder.
 */
@Composable
private fun SecretField(value: String, onValueChange: (String) -> Unit, placeholder: String) {
    val c = Xd.colors
    var shown by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val shape = xdRound(10.dp)
    Row(
        Modifier.fillMaxWidth().height(40.dp).clip(shape).background(c.s2)
            .then(if (focused) Modifier.border(1.5.dp, c.acc, shape) else Modifier)
            .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(XdIcons.key, null, Modifier.size(17.dp), tint = c.fg3)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, style = XdText.body, color = c.fg3, maxLines = 1)
            androidx.compose.foundation.text.BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = XdText.body.copy(color = c.fg),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.acc),
                visualTransformation = if (shown) androidx.compose.ui.text.input.VisualTransformation.None
                    else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
            )
        }
        Box(
            Modifier.size(32.dp).clip(xdRound(8.dp)).focusRing(xdRound(8.dp)).clickable(role = Role.Button) { shown = !shown },
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (shown) XdIcons.eyeOff else XdIcons.eye, stringResource(if (shown) R.string.x360_art_key_hide else R.string.x360_art_key_show),
                Modifier.size(18.dp), tint = c.fg2)
        }
    }
}

@Composable
private fun Bumper(text: String, onClick: () -> Unit) {
    val c = Xd.colors
    Box(
        Modifier.clip(xdRound(6.dp)).border(1.5.dp, c.fg3, xdRound(6.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp),
    ) { Text(text, style = XdText.small, color = c.fg2) }
}


@Composable
private fun SourceTab(source: ArtSource, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Xd.colors
    val shape = xdRound(10.dp)
    Column(
        modifier.focusRing(shape)
            .clip(shape)
            .background(if (selected) c.s1 else Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(source.icon, null, Modifier.size(22.dp), tint = if (selected) X360Colors.green else c.fg3)
        Text(
            stringResource(source.label), style = XdText.small, color = if (selected) c.fg else c.fg3,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
    }
}

private val SLOT_H = 170.dp

/** One of the game's pictures: what it is now (or an empty frame), its name along the foot. */
@Composable
private fun Slot(
    label: String,
    use: String,
    image: Any?,
    icon: ImageVector,
    modifier: Modifier,
    onOpen: () -> Unit,
    onClear: () -> Unit,
    fill: ContentScale = ContentScale.Crop,
) {
    val c = Xd.colors
    val shape = xdRound(10.dp)
    var focused by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier.fillMaxWidth().height(SLOT_H)
                .onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent { e ->
                    // X clears it, as the picture's corner says.
                    if (e.nativeKeyEvent.keyCode != AndroidKeyEvent.KEYCODE_BUTTON_X) return@onPreviewKeyEvent false
                    if (e.type == KeyEventType.KeyDown && image != null) onClear()
                    true
                }
                .focusRing(shape)
                .clip(shape)
                .background(c.s1)
                .clickable(role = Role.Button, onClick = onOpen),
        ) {
            if (image != null) {
                AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = fill)
            } else {
                Icon(icon, null, Modifier.align(Alignment.Center).padding(bottom = 28.dp).size(44.dp), tint = c.fg3)
            }
            if (image != null) {
                Row(
                    Modifier.align(Alignment.TopStart).padding(8.dp)
                        .clip(xdRound(12.dp))
                        .background(Color.White.copy(alpha = 0.9f))
                        .clickable(onClick = onClear)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("X", style = XdText.small, color = Color.Black)
                    Icon(XdIcons.trash, null, Modifier.size(14.dp), tint = Color(0xFFD33A2C))
                }
            }
            Text(
                label, style = XdText.label, color = if (image != null) Color.White else c.fg,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(if (image != null) Color.Black.copy(alpha = 0.5f) else Color.Transparent)
                    .padding(vertical = 6.dp),
                textAlign = TextAlign.Center,
            )
        }
        Text(use, style = XdText.small, color = c.fg3, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The pictures found for one of a game's slots, side by side as they will look (a whole case cut
 * down to its front), for the player to pick one. Those that don't load are left out; picking one
 * downloads it and puts it in its place.
 */
@Composable
private fun X360ArtChoices(
    title: String,
    subtitle: String,
    wide: Boolean,
    list: suspend () -> Result<List<BoxArtScraper.Candidate>>,
    use: suspend (BoxArtScraper.Candidate) -> Result<Unit>,
    onDone: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val toast = LocalXdToast.current
    val scope = rememberCoroutineScope()
    val c = Xd.colors
    var choices by remember { mutableStateOf<List<BoxArtScraper.Candidate>?>(null) }
    // The pictures that didn't load (some covers are gone from where they were listed).
    val broken = remember { mutableStateListOf<String>() }
    var saving by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        list().onSuccess { choices = it }.onFailure {
            toast.show(it.message ?: context.getString(R.string.x360_art_none))
            onDismiss()
        }
    }
    val shown = choices?.filter { it.thumb !in broken }
    val h = if (wide) 160.dp else 176.dp
    val w = if (wide) h * BoxArtScraper.BAND_RATIO else 124.dp
    XdSheet(onDismiss = { if (saving == null) onDismiss() }, title = title, subtitle = subtitle, wide = true) {
        when {
            choices == null -> Box(Modifier.fillMaxWidth().height(h), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(30.dp), color = X360Colors.green, strokeWidth = 3.dp)
            }
            shown.isNullOrEmpty() -> Text(stringResource(R.string.x360_art_none), style = XdText.body, color = c.fg2)
            else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                items(shown, key = { it.url }) { choice ->
                    Choice(
                        choice = choice, w = w, h = h, front = !wide,
                        band = wide && choice.source != BoxArtScraper.Source.STEAMGRIDDB,
                        saving = saving == choice.url,
                        onBroken = { broken.add(choice.thumb) },
                        onPick = {
                            if (saving != null) return@Choice
                            saving = choice.url
                            scope.launch {
                                use(choice)
                                    .onSuccess { onDone(); onDismiss() }
                                    .onFailure { toast.show(it.message ?: context.getString(R.string.x360_boxart_failed)) }
                                saving = null
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun Choice(
    choice: BoxArtScraper.Candidate,
    w: Dp,
    h: Dp,
    front: Boolean,
    band: Boolean,
    saving: Boolean,
    onBroken: () -> Unit,
    onPick: () -> Unit,
) {
    val context = LocalContext.current
    val c = Xd.colors
    val shape = xdRound(6.dp)
    val request = remember(choice.thumb, front, band) {
        ImageRequest.Builder(context)
            .data(choice.thumb)
            .addHeader("User-Agent", BoxArtScraper.USER_AGENT)
            .size(if (front) 360 else 640)
            .apply { if (band) transformations(BandOnly) else if (front) transformations(FrontOnly) }
            .crossfade(true)
            .build()
    }
    Column(
        Modifier.width(w).focusRing(shape).clickable(role = Role.Button, onClick = onPick).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(h).clip(shape).background(Color.Black.copy(alpha = 0.25f))) {
            AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = if (front) ContentScale.Crop else ContentScale.FillHeight,
                onError = { onBroken() })
            if (saving) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(26.dp), color = X360Colors.green, strokeWidth = 3.dp)
                }
            }
        }
        Text(
            stringResource(when (choice.source) {
                BoxArtScraper.Source.STEAMGRIDDB -> R.string.x360_art_src_sgdb
                BoxArtScraper.Source.UNITY -> R.string.x360_boxart_src_unity
            }),
            style = XdText.label, color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        val note = listOfNotNull(
            if (choice.official) stringResource(R.string.x360_boxart_official) else null,
            choice.rating?.let {
                stringResource(if (choice.source == BoxArtScraper.Source.STEAMGRIDDB) R.string.x360_art_score else R.string.x360_boxart_rating, it)
            },
            choice.size,
        ).joinToString(" · ")
        if (note.isNotEmpty()) Text(note, style = XdText.small, color = c.fg3, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Shows a cover as the hero it makes: a band across its front (see [BoxArtScraper.bandOf]). */
private object BandOnly : Transformation {
    override val cacheKey = "x360-band"
    override suspend fun transform(input: Bitmap, size: coil.size.Size): Bitmap = BoxArtScraper.bandOf(input)
}

/** Shows a case wrap as its front, as the tile will (see [BoxArtScraper.frontOf]). */
private object FrontOnly : Transformation {
    override val cacheKey = "x360-front"
    override suspend fun transform(input: Bitmap, size: coil.size.Size): Bitmap = BoxArtScraper.frontOf(input)
}
