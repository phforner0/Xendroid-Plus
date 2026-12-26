package xendroid.compose.ui.advice

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xendroid.compose.R
import xendroid.compose.sessions.GameHelps
import xendroid.compose.sessions.HelpEntry
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionRun
import xendroid.compose.sessions.Source
import xendroid.compose.sessions.SessionCompare
import xendroid.compose.sessions.State
import xendroid.compose.sessions.TrialEvent
import xendroid.compose.ui.design.Xd
import xendroid.compose.ui.design.XdBadge
import xendroid.compose.ui.design.XdButton
import xendroid.compose.ui.design.XdCard
import xendroid.compose.ui.design.XdEyebrow
import xendroid.compose.ui.design.XdIcons
import xendroid.compose.ui.design.XdSheet
import xendroid.compose.ui.design.XdRadius
import xendroid.compose.ui.design.XdLink
import xendroid.compose.ui.design.XdText
import xendroid.compose.ui.design.focusRing
import xendroid.compose.ui.design.rememberLeaveTouchMode
import xendroid.compose.ui.design.xdRound

/** Bumped by every apply and undo, so a page under a sheet reads the notebook again. */
internal object HelpChanges {
    var count by mutableStateOf(0)
}

/** What the card reads and writes. Off the main thread, but [muted] and [unmute]. */
internal interface GameHelpSource {
    fun shelf(titleId: String): HelpShelf
    /** What the rules say of [run], whatever was muted or shown today. */
    fun suggestions(run: SessionRun, titleId: String, name: String): SessionReview
    fun notebook(review: SessionReview): AdviceNotebook
    fun undo(titleId: String, entryId: String): HelpEntry?
    /** What the player says to the answer of a test. */
    fun decide(titleId: String, entryId: String, choice: TrialEvent): HelpEntry?
    fun muted(titleId: String): Boolean
    fun unmute(titleId: String)
}

private class DeviceHelp(private val context: Context) : GameHelpSource {
    private val sources = DeviceSources(context)
    override fun shelf(titleId: String) = sources.shelf(titleId)
    override fun suggestions(run: SessionRun, titleId: String, name: String) = reviewFor(sources, run, sources.runs(), titleId, name)
    override fun notebook(review: SessionReview) = SessionReviews.notebook(context, review)
    override fun undo(titleId: String, entryId: String) = GameHelps.store(context).undo(titleId, entryId)
    override fun decide(titleId: String, entryId: String, choice: TrialEvent) = decideTest(context, titleId, entryId, choice)
    override fun muted(titleId: String) = SessionAdvice.gameKey(titleId) in SessionAdvicePrefs.muted(context)
    override fun unmute(titleId: String) = SessionAdvicePrefs.unmute(context, SessionAdvice.gameKey(titleId))
}

// Where the focus can land on the card, besides an entry's own button (its id).
private const val REVIEW = "review"
private const val SEE_ALL = "all"
private const val TURN_ON = "on"
// The buttons of an answer go away together.
private const val DECIDED = "decided"

private class CardState(val shelf: HelpShelf?, val muted: Boolean)

/**
 * "Help for this game", on the game's page: what self-help has in the game, its history with
 * Undo, and what [run] (the session the page shows) suggests, folded. It never takes the focus
 * by itself. [newest]: the game's last session, after which the boot guard may have written here.
 */
@Composable
internal fun GameHelpCard(titleId: String, name: String, run: SessionRun?, source: GameHelpSource? = null, newest: String? = null, onCompare: (() -> Unit)? = null) {
    val context = LocalContext.current
    val from = source ?: remember(context) { DeviceHelp(context.applicationContext) }
    val state by produceState<CardState?>(null, titleId, run?.runId, newest, HelpChanges.count) {
        value = withContext(Dispatchers.IO) {
            CardState(runCatching { from.shelf(titleId) }.getOrNull(), runCatching { from.muted(titleId) }.getOrDefault(false))
        }
    }
    val shown = state ?: return
    val finished = run?.takeIf { it.state.final }
    val entries = shown.shelf?.help?.entries.orEmpty()
    // Pressing its last button does not take the card away: the focus would have nowhere to go.
    var used by remember { mutableStateOf(false) }
    if (entries.isEmpty() && !shown.muted && finished == null && !used) return

    val c = Xd.colors
    val scope = rememberCoroutineScope()
    var open by rememberSaveable(titleId) { mutableStateOf(false) }
    var all by rememberSaveable(titleId) { mutableStateOf(false) }
    /** A change the app itself took out asks twice: the game did not open with it. */
    var asking by remember { mutableStateOf<String?>(null) }
    var said by remember { mutableStateOf<Said?>(null) }
    var busy by remember { mutableStateOf(false) }
    var undone by remember { mutableStateOf(0) }
    // The button just pressed. It may go away once the notebook is read again: the focus lands on what is left.
    var pressed by remember { mutableStateOf<String?>(null) }
    val place = remember { FocusRequester() }
    val closeAll = remember { FocusRequester() }
    val leaveTouchMode = rememberLeaveTouchMode()
    val keepsFocus = rememberKeepsFocus()
    LaunchedEffect(shown) {
        val button = pressed ?: return@LaunchedEffect
        pressed = null
        val still = if (button == DECIDED) false else if (button == TURN_ON) shown.muted else shown.shelf == null || button in shown.shelf.undoable
        if (still || !keepsFocus()) return@LaunchedEffect
        leaveTouchMode()
        repeat(3) { withFrameNanos { } }
        runCatching { (if (all) closeAll else place).requestFocus() }
    }

    /** The notebook or the mute changed under [button]. */
    fun changed(button: String) {
        used = true
        pressed = button
        HelpChanges.count++
    }

    fun undo(entry: HelpEntry) {
        if (busy) return
        if (entry.source == Source.GUARD && asking != entry.id) {
            asking = entry.id
            return
        }
        busy = true
        asking = null
        said = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { from.undo(titleId, entry.id) } }
                // What stayed or went to the global value is on the entry's own line.
                .onSuccess { left -> if (left == null || left.state == State.UNDOING) said = undoneSaid(left) }
                .onFailure { said = Said(R.string.adv_save_failed) }
            busy = false
            undone++
            changed(entry.id)
        }
    }

    fun decide(entry: HelpEntry, choice: TrialEvent) {
        if (busy) return
        busy = true
        said = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { from.decide(titleId, entry.id, choice) } }
                .onSuccess { left ->
                    said = decidedSaid(choice, left)
                    // What the session suggests may be applied now.
                    undone++
                    changed(DECIDED)
                }
                .onFailure { said = Said(R.string.adv_save_failed) }
            busy = false
        }
    }

    val rows = shown.shelf?.let { helpRows(it.help, it.undoable, it.stays) } ?: HelpRows(emptyList(), emptyList())

    // One of them always exists; with no button left it is the card itself.
    val land = when {
        finished != null -> REVIEW
        else -> (rows.inEffect + rows.history.take(HISTORY_SHOWN)).firstOrNull { it.canUndo }?.entry?.id
            ?: SEE_ALL.takeIf { rows.history.size > HISTORY_SHOWN } ?: TURN_ON.takeIf { shown.muted }
    }
    fun landing(id: String): Modifier = if (land == id) Modifier.focusRequester(place) else Modifier

    @Composable
    fun Lines(lines: List<HelpRow>, onPage: Boolean) {
        for (row in lines) key(row.entry.id) {
            HelpLine(row, asking = asking == row.entry.id, if (onPage) landing(row.entry.id) else Modifier, onUndo = { undo(row.entry) },
                onDecide = { decide(row.entry, it) }, onCompare = onCompare)
        }
    }

    val itself = if (land != null || !used) Modifier else Modifier.focusRequester(place).focusRing(xdRound(XdRadius.lg)).focusable()
    XdCard(Modifier.fillMaxWidth().then(itself), title = stringResource(R.string.adv_h_title), icon = XdIcons.reset) {
        if (shown.muted) {
            Text(stringResource(R.string.adv_h_muted), style = XdText.bodySm, color = c.fg2)
            XdButton(stringResource(R.string.adv_h_unmute), {
                from.unmute(titleId)
                changed(TURN_ON)
            }, TOUCH_HEIGHT.then(landing(TURN_ON)))
        }
        if (shown.shelf == null) Text(stringResource(R.string.adv_h_unreadable), style = XdText.note, color = c.fg3)
        else if (entries.isEmpty()) Text(stringResource(R.string.adv_h_none), style = XdText.note, color = c.fg3)
        if (rows.inEffect.isNotEmpty()) {
            XdEyebrow(stringResource(R.string.adv_h_now))
            Lines(rows.inEffect, onPage = true)
        }
        if (rows.history.isNotEmpty()) {
            XdEyebrow(stringResource(R.string.adv_h_history))
            Lines(rows.history.take(HISTORY_SHOWN), onPage = true)
            if (rows.history.size > HISTORY_SHOWN) SheetLine(stringResource(R.string.adv_h_all, rows.history.size), { all = true }, landing(SEE_ALL))
        }
        said?.let { Text(saidText(it), style = XdText.note, color = c.fg) }
        if (rows.inEffect.isNotEmpty() || rows.history.any { it.canUndo }) {
            Text(stringResource(R.string.adv_h_only_ours), style = XdText.note, color = c.fg3)
        }
        if (finished != null) {
            Fold(stringResource(R.string.adv_h_review), open, { open = !open }, landing(REVIEW))
            // Read again after an undo from the history, which these suggestions would not hear of.
            if (open) key(finished.runId, undone) { Suggestions(from, finished, titleId, name) }
        }
    }

    if (all) XdSheet(onDismiss = { all = false }, title = stringResource(R.string.adv_h_title), subtitle = name, page = true,
        actions = { XdButton(stringResource(R.string.common_close), { all = false }, TOUCH_HEIGHT.focusRequester(closeAll)) }) {
        // Opened by a controller with the window still in touch mode, no button would take the focus.
        val leaveTouch = rememberLeaveTouchMode()
        val keeps = rememberKeepsFocus()
        LaunchedEffect(Unit) { if (keeps()) leaveTouch() }
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Lines(rows.history, onPage = false)
            said?.let { Text(saidText(it), style = XdText.note, color = Xd.colors.fg) }
        }
    }
}

/** A change: from what to what, what came of it and, where the game still holds it, Undo. */
@Composable
private fun HelpLine(row: HelpRow, asking: Boolean, button: Modifier, onUndo: () -> Unit, onDecide: (TrialEvent) -> Unit, onCompare: (() -> Unit)?) {
    val c = Xd.colors
    val context = LocalContext.current
    val entry = row.entry
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for (line in entryLines(entry)) Text(line, style = XdText.labelSm, color = c.fg)
        XdBadge(stringResource(row.label.text))
        Text(DateUtils.formatDateTime(context, entry.appliedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH),
            style = XdText.tiny, color = c.fg3)
        if (entry.kept.isNotEmpty()) Text(saidText(Said(R.string.adv_undone_yours, entry.kept)), style = XdText.note, color = c.fg2)
        if (entry.toGlobal.isNotEmpty()) Text(stringResource(R.string.adv_undone_global), style = XdText.note, color = c.fg2)
        if (entry.state == State.WAITING) Text(saidText(waitingSaid(entry)), style = XdText.note, color = c.fg2)
        if (entry.state == State.READY) {
            TrialAnswer(entry)
            TrialChoices(entry, button, canUndo = row.canUndo, onDecide = onDecide, onUndo = onUndo)
            if (onCompare != null && !SessionCompare.aboutClosing(entry.rule)) SheetLine(stringResource(R.string.adv_v_compare), onCompare, icon = XdIcons.chevR)
        } else if (row.canUndo) {
            if (asking) Text(stringResource(R.string.adv_h_guard_warn), style = XdText.note, color = c.fg)
            val action = when {
                entry.source != Source.GUARD -> R.string.xd_undo
                asking -> R.string.adv_h_restore_anyway
                else -> R.string.adv_h_restore
            }
            XdButton(stringResource(action), onUndo, TOUCH_HEIGHT.then(button), icon = XdIcons.reset)
        }
    }
}

/** What the rules say of [run], each with the same Apply and Undo as the sheet's. */
@Composable
private fun Suggestions(from: GameHelpSource, run: SessionRun, titleId: String, name: String) {
    val read by produceState<Result<SessionReview>?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { from.suggestions(run, titleId, name) } }
    }
    val result = read ?: return
    val review = result.getOrNull()
    if (review == null || review.advice.isEmpty()) {
        Text(stringResource(if (review == null) R.string.adv_h_unreadable else R.string.adv_h_nothing),
            style = XdText.note, color = Xd.colors.fg3)
        return
    }
    val scope = rememberCoroutineScope()
    val writes = remember(review) { AdviceWrites(review.applied) }
    val notebook = remember(review) { from.notebook(review) }
    var shown by remember(review) { mutableStateOf(review) }
    for (f in shown.advice) key(f.rule) {
        AdviceCard(f, shown, writes, initial = false, guard = null,
            onToggle = { writes.toggle(f, notebook, scope) { now -> shown = refreshed(shown, now, writes.touched) } }, onNotNow = null)
    }
}

/** On the overview: a change being tested, or its answer waiting, and the way to it. Nothing otherwise. */
@Composable
internal fun GameTestLine(titleId: String, newest: String?, onOpen: () -> Unit, source: GameHelpSource? = null) {
    val context = LocalContext.current.applicationContext
    val from = source ?: remember(context) { DeviceHelp(context) }
    val test by produceState<HelpEntry?>(null, titleId, newest, HelpChanges.count) {
        value = withContext(Dispatchers.IO) { runCatching { from.shelf(titleId).help.active }.getOrNull() }
    }
    val text = when (test?.state) {
        State.WAITING -> R.string.adv_line_testing
        State.READY -> R.string.adv_line_answered
        else -> return
    }
    XdLink(stringResource(text), onOpen, TOUCH_HEIGHT.wrapContentHeight())
}
