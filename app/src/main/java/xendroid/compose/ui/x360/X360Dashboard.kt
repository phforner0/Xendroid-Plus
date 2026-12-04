package xendroid.compose.ui.x360

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import xendroid.compose.R
import xendroid.compose.core.AllFilesAccess
import xendroid.compose.data.Game
import xendroid.compose.gamepad.NavRepeat
import xendroid.compose.ui.compress.GameCompressViewModel
import xendroid.compose.ui.design.LocalSwapConfirm
import xendroid.compose.ui.design.LocalXdToast
import xendroid.compose.ui.design.PadButton
import xendroid.compose.ui.design.XdIcons
import xendroid.compose.ui.design.padButtonOf
import xendroid.compose.ui.library.CoverArt
import xendroid.compose.ui.library.GameActionDialogs
import xendroid.compose.ui.library.GameLibraryViewModel
import xendroid.compose.ui.library.LibraryData
import xendroid.compose.ui.library.LibraryFilter
import xendroid.compose.ui.library.LibraryUiState
import xendroid.compose.ui.library.NoVulkanScreen
import xendroid.compose.ui.library.rememberGameActions
import xendroid.compose.ui.userdata.openUserData
import kotlin.math.abs

/** Where the dashboard's tiles lead: the app's own screens, by route (see AppNavHost). */
class X360Links(
    val onOpenGame: (Game) -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenSettingsSection: (String) -> Unit,
    val onOpenProfiles: () -> Unit,
    val onOpenControls: () -> Unit,
    val onOpenDrivers: () -> Unit,
    val onOpenContent: () -> Unit,
    val onOpenInstallContent: () -> Unit,
    val onOpenGameFolders: () -> Unit,
    val onOpenDiagnostics: () -> Unit,
    val onOpenBenchmark: () -> Unit,
    val onOpenPhoneController: () -> Unit,
    val onOpenControllerTest: () -> Unit,
    val onOpenTouchEditor: () -> Unit,
    val onOpenUpdates: () -> Unit,
    val onOpenAbout: () -> Unit,
    val onInstallFromDisc: (String) -> Unit,
    /** Turns the experience off: the standard library takes its place. */
    val onExitExperience: () -> Unit,
)

/**
 * The Xbox 360 Experience: the library as the console's 2012 dashboard. Channels across the top
 * (LB/RB, the stick past a channel's edge, a swipe or a tap on a name), a grid of tiles under them
 * (the stick or the d-pad; A opens, X shows a game's sheet, Y pins it), and "my games & apps" to
 * drill into. Games come from the library's own view model and start through its own launch flow
 * (who plays, multi-XEX picks, content still on the disc), with the same dialogs.
 */
@Composable
fun X360Dashboard(viewModel: GameLibraryViewModel, compressVm: GameCompressViewModel, links: X360Links) {
    val context = LocalContext.current
    val toast = LocalXdToast.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (state == LibraryUiState.NoVulkan) {
        NoVulkanScreen(onQuit = { context.findActivity()?.finish() })
        return
    }
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val activity by viewModel.activity.collectAsStateWithLifecycle()
    val compat by viewModel.compat.collectAsStateWithLifecycle()
    val collections by viewModel.collections.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val coverRevision by viewModel.coverRevision.collectAsStateWithLifecycle()
    val gamertag by viewModel.activeProfile.collectAsStateWithLifecycle()
    val player by viewModel.activePlayer.collectAsStateWithLifecycle()
    // The player's picture as the profile screen saved it; its stamp changes with the file, so a new one replaces the old at once.
    val profilePicture: Any? = remember(player) {
        player?.takeIf { it.hasAvatar }?.let { p ->
            val file = xendroid.compose.core.ProfilePaths.tile64Path(p.xuid)
            coil.request.ImageRequest.Builder(context).data(file).memoryCacheKey("x360-gamerpic:${file.path}:${p.avatarStamp}").build()
        }
    }
    val actions = rememberGameActions(viewModel, compressVm, links.onInstallFromDisc)

    // Select + Start held together, as the guide's chord on pads without a guide button.
    val held = remember { HashSet<Int>() }

    // As the library does: a return to the app looks for games added meanwhile.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var firstStart = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                if (firstStart) firstStart = false else viewModel.refresh()
            }
            // Who plays is read again each time the dashboard is back in front: the profile may
            // have been renamed or given a picture in its own screen meanwhile.
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshPlayer()
            // A button let go while the app was away is never seen let go: forget what was held, or
            // the next lone press would look like the second half of the chord.
            if (event == Lifecycle.Event.ON_PAUSE) held.clear()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val games = (state as? LibraryUiState.Loaded)?.games.orEmpty()
    val data = remember(games, favorites, activity, compat, collections, sort) {
        LibraryData(games, favorites, activity, compat, collections, sort)
    }
    val cachedArt = remember(coverRevision, games) { HashMap<String, CoverArt>() }
    val art: (Game) -> CoverArt = { g ->
        cachedArt.getOrPut(g.stableId) { CoverArt(viewModel.iconFileOrFallback(g), !viewModel.hasCustomCover(g)) }
    }

    var channel by rememberSaveable { mutableIntStateOf(X360Channel.HOME.ordinal) }
    var headerFocused by rememberSaveable { mutableStateOf(false) }
    val picks = remember { mutableStateMapOf<X360Channel, String>() }
    // The drilled-in view ("my games & apps"): its filter's key, and the search it shows if any.
    var view by rememberSaveable { mutableStateOf<String?>(null) }
    var viewQuery by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf(false) }
    // The Guide (Back + Start, the Xbox / Home button, or the player in the corner).
    var guideOpen by remember { mutableStateOf(false) }
    // The tile being customized (its own picture and name): X or a long press on an app's tile.
    var customizing by remember { mutableStateOf<X360TileSpec?>(null) }
    // The game whose options are open (X, or a long press, on a game).
    var gameMenu by remember { mutableStateOf<Game?>(null) }
    // The game whose box art is being picked from what was found online.
    var artPicker by remember { mutableStateOf<Game?>(null) }
    // Box art being looked up for the whole library.
    var findingAll by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pagePos = remember { Animatable(channel.toFloat()) }
    val soundsOn = rememberX360Sounds()
    val sound = rememberX360SoundPlayer(soundsOn)
    // The startup sequence when the experience opens (once per app start, and when turned on).
    var booting by remember { mutableStateOf(X360ExperienceStore.startupPending) }
    // Then the sign-in notice, once per app start: the player's name rising from the bottom edge.
    var signedIn by remember { mutableStateOf(false) }
    LaunchedEffect(booting, gamertag) {
        if (!booting && gamertag != null && X360ExperienceStore.signInPending) {
            X360ExperienceStore.signInPending = false
            signedIn = true
        }
    }
    // The tiles fly in from the right, column after column, whenever the dashboard comes back.
    val entry = remember { Animatable(0f) }
    LaunchedEffect(booting) { if (!booting) entry.animateTo(1f, tween(X360_ENTRY_MS, easing = LinearEasing)) }

    val goTo: (Int) -> Unit = { target ->
        val t = target.coerceIn(0, X360Channel.entries.lastIndex)
        if (t != channel) sound(if (t > channel) X360Sound.CHANNEL_NEXT else X360Sound.CHANNEL_PREV)
        channel = t
        scope.launch { pagePos.animateTo(t.toFloat(), tween(X360_CHANNEL_MS, easing = X360Ease)) }
    }
    val pageActions = X360PageActions(
        play = { actions.play(it) },
        details = { gameMenu = it },
        pin = { g ->
            val was = data.favorite(g)
            sound(if (was) X360Sound.UNPIN else X360Sound.PIN)
            actions.toggleFavorite(g)
            toast.show(context.getString(if (was) R.string.x360_unpinned else R.string.x360_pinned, g.name))
        },
        openView = { filter, q -> viewQuery = q; view = filter.key },
        search = {
            headerFocused = false
            picks[X360Channel.SEARCH] = SEARCH_BOX
            goTo(X360Channel.SEARCH.ordinal)
            editing = true
        },
        addGames = {
            if (!AllFilesAccess.isSupported || AllFilesAccess.isGranted()) links.onOpenGameFolders()
            else AllFilesAccess.requestAccess(context)
        },
        retry = { viewModel.refresh() },
        userData = { openUserData(context) },
        soundsOn = soundsOn,
        toggleSounds = { X360ExperienceStore.setSoundsEnabled(context, !soundsOn) },
        turnOff = { context.findActivity()?.finish() },
        links = links,
    )
    val pages = x360Pages(data, state, art, gamertag?.ifBlank { null }, query, pageActions, profilePicture)
    // News: the library's games arriving (the first scan finding them, or games added since).
    var gamesKnown by remember { mutableStateOf(games.size) }
    LaunchedEffect(games.size, booting) {
        if (!booting && games.size > gamesKnown) sound(X360Sound.NOTIFY)
        gamesKnown = games.size
    }
    val profileName = gamertag?.ifBlank { null } ?: stringResource(R.string.x360_player)
    val profileLine = x360ProfileLine(context.resources, data)
    val tabLabels = X360Channel.entries.map { stringResource(it.label) }
    val guideTabs = x360GuideTabs(
        data = data,
        soundsOn = soundsOn,
        actions = pageActions,
        home = { headerFocused = false; goTo(X360Channel.HOME.ordinal) },
        findAllArt = {
            if (!findingAll) {
                findingAll = true
                toast.show(context.getString(R.string.x360_boxart_all_start))
                scope.launch {
                    val sweep = viewModel.findAllBoxArt(games)
                    findingAll = false
                    // Nothing looked for (every game has a cover of yours, or none has an id) is said
                    // as that, not as "0 of 0 found".
                    toast.show(
                        when {
                            sweep.looked == 0 && sweep.hadOne == 0 && sweep.noId > 0 -> context.getString(R.string.x360_boxart_all_noid)
                            sweep.looked == 0 -> context.getString(R.string.x360_boxart_all_have)
                            sweep.found == 0 -> context.getString(R.string.x360_boxart_all_none, sweep.looked)
                            else -> context.getString(R.string.x360_boxart_all_done, sweep.found, sweep.looked)
                        },
                    )
                }
            }
        },
    )
    fun openGuide() {
        if (guideOpen || booting || editing) return
        sound(X360Sound.OPEN)
        guideOpen = true
    }
    ConsoleImmersive()
    ConsoleVolumeButtons()
    // B goes back to home (from another channel, or from the channel names); on home the app's
    // own "press again to leave" stays.
    BackHandler(enabled = view == null && !editing && !booting && !guideOpen && (headerFocused || channel != X360Channel.HOME.ordinal)) {
        sound(X360Sound.BACK)
        headerFocused = false
        goTo(X360Channel.HOME.ordinal)
    }

    // Counts the buttons pressed while the startup plays; any of them skips it.
    var skipSignal by remember { mutableIntStateOf(0) }

    CompositionLocalProvider(LocalX360Sound provides sound) {
        Box(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            val code = e.nativeKeyEvent.keyCode
            if (booting) {
                // Any button skips the startup (Back has its own way, the volume keys stay the system's).
                if (code == AndroidKeyEvent.KEYCODE_BACK || code == AndroidKeyEvent.KEYCODE_VOLUME_UP ||
                    code == AndroidKeyEvent.KEYCODE_VOLUME_DOWN || code == AndroidKeyEvent.KEYCODE_VOLUME_MUTE ||
                    code == AndroidKeyEvent.KEYCODE_POWER) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) skipSignal++
                return@onPreviewKeyEvent true
            }
            when (code) {
                AndroidKeyEvent.KEYCODE_BUTTON_SELECT, AndroidKeyEvent.KEYCODE_BUTTON_START -> {
                    if (e.type == KeyEventType.KeyDown) {
                        held += code
                        if (AndroidKeyEvent.KEYCODE_BUTTON_SELECT in held && AndroidKeyEvent.KEYCODE_BUTTON_START in held &&
                            e.nativeKeyEvent.repeatCount == 0) {
                            if (guideOpen) { sound(X360Sound.CLOSE); guideOpen = false } else openGuide()
                            return@onPreviewKeyEvent true
                        }
                    } else if (e.type == KeyEventType.KeyUp) held -= code
                    // Whichever of the two goes down first is taken here, never left for Android: it
                    // turns a gamepad button nobody handled into a confirm press, which launched the
                    // game under the cursor when Start came before Select. A dialog or the search
                    // keyboard keeps its own use of Start.
                    !(editing || customizing != null || gameMenu != null || artPicker != null)
                }
                AndroidKeyEvent.KEYCODE_BUTTON_MODE -> {
                    if (!guideOpen && e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) { openGuide(); true } else false
                }
                else -> false
            }
        }) {
            X360Background()
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
                val m = remember(maxWidth, maxHeight) { X360Metrics.of(maxWidth, maxHeight) }
                AnimatedContent(
                    targetState = view,
                    transitionSpec = {
                        // Drilling in zooms through the tile; coming back settles the dashboard behind it.
                        if (targetState != null) {
                            (fadeIn(tween(240)) + scaleIn(tween(360, easing = X360Ease), initialScale = 1.06f)) togetherWith
                                (fadeOut(tween(180)) + scaleOut(tween(360, easing = X360Ease), targetScale = 0.94f))
                        } else {
                            (fadeIn(tween(240)) + scaleIn(tween(360, easing = X360Ease), initialScale = 0.94f)) togetherWith
                                (fadeOut(tween(180)) + scaleOut(tween(360, easing = X360Ease), targetScale = 1.06f))
                        }
                    },
                    label = "x360-view",
                ) { shown ->
                    if (shown == null) {
                        X360Channels(
                            m = m,
                            pages = pages,
                            tabLabels = tabLabels,
                            channel = channel,
                            headerFocused = headerFocused,
                            picks = picks,
                            pagePos = pagePos,
                            entry = entry,
                            profileName = profileName,
                            profileLine = profileLine,
                            profilePicture = profilePicture,
                            paused = editing || booting || guideOpen || customizing != null || gameMenu != null || artPicker != null,
                            onChannel = goTo,
                            onHeaderFocused = { headerFocused = it },
                            onProfile = { openGuide() },
                            onCustomize = { spec ->
                                if (spec.look is X360Look.Action) { sound(X360Sound.OPEN); customizing = spec }
                            },
                        )
                    } else {
                        X360GamesView(
                            m = m,
                            data = data,
                            art = art,
                            filter = LibraryFilter.parse(shown),
                            query = viewQuery,
                            profileName = profileName,
                            profileLine = profileLine,
                            onFilter = { view = it.key },
                            onPlay = pageActions.play,
                            onDetails = pageActions.details,
                            onPin = pageActions.pin,
                            onBack = { sound(X360Sound.CLOSE); view = null; viewQuery = "" },
                        )
                    }
                }
                if (guideOpen) X360Guide(m, profileName, profileLine, guideTabs, onClose = { guideOpen = false }, profilePicture = profilePicture)
            }
            if (editing) X360Keyboard(query, { typed ->
                sound(X360Sound.KEY)
                query = typed
            }, onClose = {
                sound(X360Sound.CLOSE)
                editing = false
            })
            gameMenu?.let { g ->
                X360GameSheet(
                    game = g,
                    pinned = data.favorite(g),
                    onPlay = { sound(X360Sound.LAUNCH); actions.play(g) },
                    onDetails = { links.onOpenGame(g) },
                    onPin = { pageActions.pin(g) },
                    onArt = { artPicker = g },
                    onDismiss = { gameMenu = null },
                )
            }
            artPicker?.let { g ->
                X360GameArt(
                    game = g,
                    boxArt = remember(g.identityKey, coverRevision) {
                        if (viewModel.hasCustomCover(g)) viewModel.iconFileOrFallback(g) else null
                    },
                    useBoxArt = { viewModel.useBoxArt(g, it) },
                    onBoxArtFile = { actions.pickCover(g) },
                    onClearBoxArt = { actions.ownIcon(g) },
                    onDismiss = { artPicker = null },
                )
            }
            customizing?.let { spec ->
                X360TileSheet(spec, onDismiss = { sound(X360Sound.CLOSE); customizing = null })
            }
            if (actions.preparing) {
                CircularProgressIndicator(Modifier.align(Alignment.BottomEnd).padding(28.dp).size(30.dp), color = X360Colors.green, strokeWidth = 3.dp)
            }
            if (booting) X360Startup(soundsOn = soundsOn, skipSignal = skipSignal, onDone = {
                X360ExperienceStore.startupPending = false
                booting = false
            })
            if (signedIn) X360SignIn(profileName, onDone = { signedIn = false })
        }
    }
    GameActionDialogs(actions)
}

/** The channels: names and the player on top, the tiles of each channel side by side under them. */
@Composable
private fun X360Channels(
    m: X360Metrics,
    pages: List<X360Page>,
    tabLabels: List<String>,
    channel: Int,
    headerFocused: Boolean,
    picks: MutableMap<X360Channel, String>,
    pagePos: Animatable<Float, AnimationVector1D>,
    entry: Animatable<Float, AnimationVector1D>,
    profileName: String,
    profileLine: String,
    profilePicture: Any?,
    /** The search keyboard or the startup has the keys; the channels take them back after. */
    paused: Boolean,
    onChannel: (Int) -> Unit,
    onHeaderFocused: (Boolean) -> Unit,
    onProfile: () -> Unit,
    /** X or a long press on a tile without details: its own picture and name. */
    onCustomize: (X360TileSpec) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val pageWidthPx = with(density) { m.canvasW.toPx() }
    val parallaxPx = with(density) { m.px(24f).toPx() }
    val entryPx = with(density) { m.px(260f).toPx() }
    // A finger dragging the channels sideways, in pages.
    val drag = remember { mutableFloatStateOf(0f) }
    val position = remember { derivedStateOf { pagePos.value + drag.floatValue } }
    val visible by remember(pages.size) {
        derivedStateOf { val p = position.value; pages.indices.filter { abs(it - p) < 1.1f } }
    }
    val focus = remember { FocusRequester() }
    val repeat = remember { NavRepeat() }
    val sound = LocalX360Sound.current

    fun focusKey(page: X360Page): String? =
        picks[page.channel]?.takeIf { k -> page.tiles.any { it.key == k } } ?: page.tiles.firstOrNull()?.key

    val current = pages.getOrNull(channel)
    val currentSpec = current?.let { page -> focusKey(page)?.let { k -> page.tiles.firstOrNull { it.key == k } } }

    // In quarter steps, so channels laid on different grids can be moved between.
    fun cells(page: X360Page) = page.tiles.map { m.cell(it.cell).normalized() }
    // Home's bigger grid.
    val wideM = remember(m) { m.wide() }

    fun move(dir: X360Dir) {
        val page = current ?: return
        if (headerFocused) {
            when (dir) {
                X360Dir.LEFT -> if (channel > 0) onChannel(channel - 1) else sound(X360Sound.EDGE)
                X360Dir.RIGHT -> if (channel < pages.lastIndex) onChannel(channel + 1) else sound(X360Sound.EDGE)
                X360Dir.DOWN -> { sound(X360Sound.MOVE); onHeaderFocused(false) }
                X360Dir.UP -> sound(X360Sound.EDGE)
            }
            return
        }
        val cs = cells(page)
        val from = page.tiles.indexOfFirst { it.key == focusKey(page) }
        if (from < 0) return
        val next = X360Grid.move(cs, from, dir)
        if (next != null) {
            sound(X360Sound.MOVE)
            picks[page.channel] = page.tiles[next].key
            return
        }
        when (dir) {
            X360Dir.UP -> { sound(X360Sound.HEADER); onHeaderFocused(true) }
            X360Dir.LEFT, X360Dir.RIGHT -> {
                // Past the edge the stick carries on into the next channel, at the same height.
                val target = channel + if (dir == X360Dir.RIGHT) 1 else -1
                val nextPage = pages.getOrNull(target)
                if (nextPage == null) {
                    sound(X360Sound.EDGE)
                    return
                }
                val c = cs[from]
                X360Grid.enter(cells(nextPage), dir, 2 * c.row + c.h)?.let { picks[nextPage.channel] = nextPage.tiles[it].key }
                onChannel(target)
            }
            X360Dir.DOWN -> sound(X360Sound.EDGE)
        }
    }

    // A: from the channel names, down into the tiles; on a tile, open it.
    fun select() {
        if (headerFocused) {
            sound(X360Sound.MOVE)
            onHeaderFocused(false)
        } else currentSpec?.let { sound(it.sound); it.onActivate() }
    }

    // X: a game's details; on a tile without any, its own picture and name.
    fun details() {
        val spec = currentSpec ?: return
        val d = spec.onDetails
        if (d != null) { sound(X360Sound.OPEN); d() } else onCustomize(spec)
    }

    fun onKey(e: KeyEvent): Boolean {
        if (paused) return false
        val code = e.nativeKeyEvent.keyCode
        val dir = when (code) {
            AndroidKeyEvent.KEYCODE_DPAD_LEFT -> X360Dir.LEFT
            AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> X360Dir.RIGHT
            AndroidKeyEvent.KEYCODE_DPAD_UP -> X360Dir.UP
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> X360Dir.DOWN
            else -> null
        }
        if (dir != null) {
            if (e.type == KeyEventType.KeyUp) repeat.release()
            else if (e.type == KeyEventType.KeyDown && repeat.press(dir.ordinal + 1, SystemClock.uptimeMillis())) move(dir)
            return true
        }
        // A arrives as DPAD_CENTER (MainActivity turns the pad's confirm button into it).
        if (code == AndroidKeyEvent.KEYCODE_DPAD_CENTER || code == AndroidKeyEvent.KEYCODE_ENTER || code == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) select()
            return true
        }
        return when (padButtonOf(e)) {
            PadButton.LB -> { if (channel > 0) onChannel(channel - 1) else sound(X360Sound.EDGE); true }
            PadButton.RB -> { if (channel < pages.lastIndex) onChannel(channel + 1) else sound(X360Sound.EDGE); true }
            PadButton.X -> if (currentSpec != null) { details(); true } else false
            PadButton.Y -> currentSpec?.onPin?.let { it(); true } ?: false
            else -> false
        }
    }

    fun settle() {
        val moved = drag.floatValue
        val target = when {
            moved > 0.16f -> channel + 1
            moved < -0.16f -> channel - 1
            else -> channel
        }.coerceIn(0, pages.lastIndex)
        scope.launch {
            pagePos.snapTo(pagePos.value + moved)
            drag.floatValue = 0f
            if (target != channel) onChannel(target)
            else pagePos.animateTo(channel.toFloat(), tween(X360_CHANNEL_MS, easing = X360Ease))
        }
    }

    fun tap(index: Int, page: X360Page, spec: X360TileSpec) {
        onHeaderFocused(false)
        if (index != channel) {
            // A tile of the next channel peeking in: go there, selecting it.
            picks[page.channel] = spec.key
            onChannel(index)
            return
        }
        val already = focusKey(page) == spec.key
        picks[page.channel] = spec.key
        if (!spec.selectFirst || already) {
            sound(spec.sound)
            spec.onActivate()
        } else sound(X360Sound.MOVE)
    }

    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .onPreviewKeyEvent { onKey(it) }
            .focusable()
            .pointerInput(pages.size, pageWidthPx, channel) {
                detectHorizontalDragGestures(onDragEnd = { settle() }, onDragCancel = { settle() }) { change, amount ->
                    change.consume()
                    val p = pagePos.value
                    drag.floatValue = (drag.floatValue - amount / pageWidthPx).coerceIn(-0.35f - p, pages.lastIndex + 0.35f - p)
                }
            },
    ) {
        for (i in visible) {
            val page = pages[i]
            val selected = focusKey(page)
            key(page.channel) {
                // Above the tab labels (a selected tile that grows is not crossed by their text), under the legend.
                Box(Modifier.fillMaxSize().zIndex(1f).graphicsLayer { translationX = (i - position.value) * pageWidthPx }) {
                    val pm = if (page.wide) wideM else m
                    for (spec in page.tiles) {
                        val cell = pm.cell(spec.cell)
                        // The column it stands in, whole or part of one.
                        val column = cell.col.toFloat() / cell.sx
                        key(spec.key) {
                            X360TileView(
                                spec = spec,
                                m = pm,
                                focused = i == channel && !headerFocused && spec.key == selected,
                                onTap = { tap(i, page, spec) },
                                onLongPress = {
                                    picks[page.channel] = spec.key
                                    spec.onDetails?.invoke() ?: onCustomize(spec)
                                },
                                modifier = Modifier
                                    .offset(pm.left(cell), pm.top(cell))
                                    .graphicsLayer {
                                        // Columns trail a little while a channel slides, and fly in at first.
                                        val delta = i - position.value
                                        val t = ((entry.value * X360_ENTRY_MS - column * X360_ENTRY_STAGGER_MS) / X360_ENTRY_TILE_MS).coerceIn(0f, 1f)
                                        val arrived = X360Ease.transform(t)
                                        translationX = delta * column * parallaxPx + (1f - arrived) * entryPx
                                        alpha = arrived
                                    },
                            )
                        }
                    }
                }
            }
        }
        X360Tabs(
            m, tabLabels, channel, headerFocused,
            onTab = { onHeaderFocused(false); onChannel(it) },
            modifier = Modifier.offset(m.canvasX + m.margin, m.canvasY + m.tabTop).width(m.canvasW - m.margin * 2),
        )
        X360Profile(
            m, profileName, profileLine, onClick = onProfile, picture = profilePicture,
            modifier = Modifier.align(Alignment.TopEnd).padding(end = m.canvasX + m.margin, top = m.canvasY + m.profileTop),
        )
        // The pad's buttons along the foot, under the grid: A select, B back, X details, and Select + Start
        // for the Guide. Each works as a tap too (B as the system's back, so home keeps "press again to leave").
        val swap = LocalSwapConfirm.current
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        val onSelect: () -> Unit = { select() }
        val onBack: () -> Unit = { backDispatcher?.onBackPressed() }
        val onDetails: () -> Unit = { details() }
        X360Legend(
            m,
            listOf(
                Triple(if (swap) "B" else "A", stringResource(R.string.x360_select), onSelect),
                Triple(if (swap) "A" else "B", stringResource(R.string.x360_back), onBack),
                Triple("X", stringResource(R.string.x360_details), onDetails),
                Triple("Select + Start", stringResource(R.string.x360_legend_guide), onProfile),
            ),
            modifier = Modifier.zIndex(2f).offset(m.canvasX + m.margin, m.canvasY + m.canvasH - m.px(56f)),
        )
    }
    LaunchedEffect(paused) { if (!paused) runCatching { focus.requestFocus() } }
}

/** The volume buttons change the media volume while the dashboard is up, where its sounds play. */
@Composable
private fun ConsoleVolumeButtons() {
    val view = LocalView.current
    DisposableEffect(view) {
        val activity = view.context.findActivity()
        val before = activity?.volumeControlStream ?: AudioManager.USE_DEFAULT_STREAM_TYPE
        activity?.volumeControlStream = AudioManager.STREAM_MUSIC
        onDispose { activity?.volumeControlStream = before }
    }
}

/**
 * A console has no phone status bar: the system bars hide while the dashboard is on screen
 * (a swipe from the edge shows them for a moment) and come back with any other screen.
 */
@Composable
private fun ConsoleImmersive() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
