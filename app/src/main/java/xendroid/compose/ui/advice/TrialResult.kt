package xendroid.compose.ui.advice

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xendroid.compose.R
import xendroid.compose.sessions.GameHelps
import xendroid.compose.sessions.HelpEntry
import xendroid.compose.sessions.HelpTrial
import xendroid.compose.sessions.SessionAdvice.Rule
import xendroid.compose.sessions.SessionCompare
import xendroid.compose.sessions.SessionDigest
import xendroid.compose.sessions.TrialEvent
import xendroid.compose.sessions.Verdict
import xendroid.compose.sessions.Why
import xendroid.compose.ui.design.Xd
import xendroid.compose.ui.design.XdButton
import xendroid.compose.ui.design.XdButtonKind
import xendroid.compose.ui.design.XdIcons
import xendroid.compose.ui.design.XdSheet
import xendroid.compose.ui.design.XdText
import xendroid.compose.ui.design.rememberLeaveTouchMode
import kotlin.math.roundToInt

/** What the player does about an answer, written in the game's notebook. Off the main thread. */
internal interface TrialActs {
    fun decide(choice: TrialEvent): HelpEntry?
    fun undo(): HelpEntry?
}

internal fun decideTest(context: Context, titleId: String, entryId: String, choice: TrialEvent): HelpEntry? =
    GameHelps.store(context.applicationContext).update(titleId, entryId) { HelpTrial.next(it, choice, System.currentTimeMillis()) }

/** The settings of [entry], "Resolution scale: 2x → 1x", one line each. */
@Composable
internal fun entryLines(entry: HelpEntry): List<String> {
    val driver = entry.base.firstOrNull()?.takeIf { it.driverLoader == "custom" }?.driverLabel?.substringBefore(" \u00b7 ")
    return changeLines(entry.change.mapValues { it.value.wrote }, { entry.change[it]?.before }, driver, R.string.adv_h_change)
}

@StringRes
internal fun verdictText(entry: HelpEntry): Int = when (entry.verdict) {
    Verdict.BETTER -> if (entry.rule == Rule.RESET_GAME.id) R.string.adv_v_opened else R.string.adv_v_better
    Verdict.WORSE -> R.string.adv_v_worse
    Verdict.SAME -> R.string.adv_v_same
    Verdict.NOT_OPEN -> R.string.adv_v_not_open
    Verdict.CLOSED_ITSELF -> R.string.adv_v_closed
    Verdict.INCONCLUSIVE, null -> R.string.adv_v_unclear
}

/** Why a test could not tell; null for what a test in progress does not end by. */
@StringRes
private fun whyText(why: Why): Int? = when (why) {
    Why.SETTINGS -> R.string.adv_u_settings
    Why.DRIVER -> R.string.adv_u_driver
    Why.APP -> R.string.adv_u_app
    Why.GAME -> R.string.adv_u_game
    Why.TIME -> R.string.adv_u_time
    Why.PACE, Why.HEAT, Why.CHANGED_BY_HAND, Why.AUTO_REVERTED, Why.DEVICE -> null
}

@Composable
private fun fps(d: SessionDigest?): String? = d?.medianFps?.let { median -> d.lowFps?.let { stringResource(R.string.adv_fps, median, it) } }

/** What the test of [rule] is judged by, in [d]. */
@Composable
private fun measure(rule: String, d: SessionDigest?, warning: Boolean): String? = when {
    d == null -> null
    // Both of what it is judged by: a steadier pace with lower lows may be worse.
    rule == Rule.STEADY_30.id -> d.shareNearMedian?.let { share -> d.lowFps?.let { stringResource(R.string.adv_v_steady, (share * 100).roundToInt(), it) } }
    rule == Rule.AUDIO_BUFFER.id -> d.concealedPerThousand?.let { stringResource(R.string.adv_v_sound, it / 10) }
    rule != Rule.HEAT.id -> fps(d)
    !warning -> SessionCompare.rise(d)?.let { stringResource(R.string.adv_v_rise, it.roundToInt()) }
    d.severeAtMinute != null -> stringResource(R.string.adv_v_hot, d.severeAtMinute)
    else -> stringResource(R.string.adv_v_cool, (d.sampledSeconds / 60).coerceAtLeast(1))
}

/** What the test of [entry] found, with its numbers and what weighs against them. */
@Composable
internal fun TrialAnswer(entry: HelpEntry, title: Boolean = true) {
    val c = Xd.colors
    val compared = entry.verdict == Verdict.BETTER || entry.verdict == Verdict.WORSE || entry.verdict == Verdict.SAME
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (title) Text(stringResource(verdictText(entry)), style = XdText.label, color = c.fg)
        // It never closed, and that is not nothing.
        val late = entry.verdict == Verdict.INCONCLUSIVE && entry.why == listOf(Why.TIME)
        if (late && entry.cleanMs == 0L && entry.ignored == 0) Text(stringResource(R.string.adv_u_unplayed), style = XdText.bodySm, color = c.fg2)
        else if (late && entry.cleanMs > 0) Text(stringResource(R.string.adv_u_short, minutes(entry.cleanMs)), style = XdText.bodySm, color = c.fg2)
        else for (why in entry.why) whyText(why)?.let { Text(stringResource(it), style = XdText.bodySm, color = c.fg2) }
        if (compared && SessionCompare.aboutClosing(entry.rule)) {
            if (entry.verdict == Verdict.BETTER && entry.cleanMs > 0) Text(stringResource(R.string.adv_v_clean, minutes(entry.cleanMs),
                minutes(entry.base.firstOrNull()?.playedMs ?: 0)), style = XdText.bodySm, color = c.fg2)
            if (entry.verdict == Verdict.SAME) Text(stringResource(if (entry.result?.opened == false) R.string.adv_v_no_open else R.string.adv_v_again), style = XdText.bodySm, color = c.fg2)
            val base = entry.base.firstOrNull()
            val result = entry.result
            val was = fps(base)
            val now = fps(result)
            if (was != null && now != null && SessionCompare.slower(entry)) {
                Text(stringResource(R.string.adv_v_slower, was, now), style = XdText.bodySm, color = c.fg)
            }
        } else if (compared) {
            val warning = entry.base.firstOrNull()?.severeAtMinute != null || entry.result?.severeAtMinute != null
            val was = measure(entry.rule, SessionCompare.heldAgainst(entry), warning)
            val now = measure(entry.rule, entry.result, warning)
            if (was != null && now != null) {
                Text(stringResource(R.string.adv_v_numbers, was, now), style = XdText.bodySm, color = c.fg2)
            }
            Text(stringResource(R.string.adv_v_scene), style = XdText.note, color = c.fg3)
        }
    }
}

private fun minutes(ms: Long): Int = (ms / 60_000).toInt().coerceAtLeast(1)

private enum class Choice { KEEP, UNDO, GO_ON }

/** Keep, undo or go on; [first] goes to the likeliest of the three. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TrialChoices(entry: HelpEntry, first: Modifier, canUndo: Boolean, onDecide: (TrialEvent) -> Unit, onUndo: () -> Unit) {
    val stuck = SessionCompare.stuck(entry)
    // It opened or it did not, or it fell the same way: there is nothing more to wait for.
    val over = entry.rule == Rule.RESET_GAME.id || entry.verdict == Verdict.SAME && SessionCompare.aboutClosing(entry.rule)
    val likely = when (entry.verdict) {
        Verdict.BETTER -> Choice.KEEP
        Verdict.INCONCLUSIVE, null -> if (stuck) Choice.KEEP else Choice.GO_ON
        else -> if (canUndo) Choice.UNDO else Choice.KEEP
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (choice in Choice.entries) {
            if (choice == Choice.UNDO && !canUndo) continue
            if (choice == Choice.GO_ON && (stuck || likely != Choice.GO_ON && over)) continue
            XdButton(stringResource(when (choice) {
                Choice.KEEP -> R.string.adv_keep
                Choice.UNDO -> R.string.adv_undo_change
                Choice.GO_ON -> R.string.adv_test_more
            }), {
                when (choice) {
                    Choice.KEEP -> onDecide(TrialEvent.Keep)
                    Choice.UNDO -> onUndo()
                    Choice.GO_ON -> onDecide(TrialEvent.GoOn)
                }
            }, if (choice == likely) TOUCH_HEIGHT.then(first) else TOUCH_HEIGHT,
                kind = if (choice == likely) XdButtonKind.PRIMARY else XdButtonKind.SECONDARY,
                icon = when (choice) {
                    Choice.KEEP -> XdIcons.check
                    Choice.UNDO -> XdIcons.reset
                    Choice.GO_ON -> null
                })
        }
    }
}

/** The answer of a test, back in the app after the session that gave it. Closing it decides nothing: the game's page has it too. */
@Composable
internal fun TrialResultSheet(review: TrialReview, onDismiss: () -> Unit, acts: TrialActs? = null, onCompare: ((titleId: String) -> Unit)? = null) {
    val context = LocalContext.current
    val act = acts ?: remember(review) {
        object : TrialActs {
            override fun decide(choice: TrialEvent) = decideTest(context, review.titleId, review.entry.id, choice)
            override fun undo() = GameHelps.store(context.applicationContext).undo(review.titleId, review.entry.id)
        }
    }
    val scope = rememberCoroutineScope()
    val entry = review.entry
    var said by remember { mutableStateOf<Said?>(null) }
    var busy by remember { mutableStateOf(false) }
    var decided by remember { mutableStateOf(false) }
    // It comes up by itself, maybe under a press.
    val guard = remember { PressGuard() }
    LaunchedEffect(Unit) {
        delay(PRESS_GUARD_MS)
        guard.ready = true
    }
    val focus = remember { FocusRequester() }
    val close = remember { FocusRequester() }

    fun leave() {
        SessionReviews.seen(context, review)
        onDismiss()
    }

    /** [write] and close, unless there is something to say about how it went. */
    fun act(write: () -> HelpEntry?, says: (HelpEntry?) -> Said?) {
        if (busy || !guard.ready) return
        busy = true
        said = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { write() } }
                .onSuccess { left ->
                    HelpChanges.count++
                    said = says(left)
                    decided = said != null
                    if (said == null) leave()
                }
                .onFailure { said = Said(R.string.adv_save_failed) }
            busy = false
        }
    }

    XdSheet(onDismiss = ::leave, title = stringResource(verdictText(entry)), subtitle = review.name, page = true,
        actions = { XdButton(stringResource(R.string.common_close), ::leave, TOUCH_HEIGHT.focusRequester(close)) }) {
        // Asked in here: the sheet is a window of its own, with its own touch mode.
        val leaveTouchMode = rememberLeaveTouchMode()
        val keepsFocus = rememberKeepsFocus()
        LaunchedEffect(decided, Xd.controller) {
            if (!keepsFocus()) return@LaunchedEffect
            leaveTouchMode()
            repeat(FOCUS_FRAMES) { withFrameNanos { } }
            runCatching { (if (decided) close else focus).requestFocus() }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (line in entryLines(entry)) Text(line, style = XdText.label, color = Xd.colors.fg)
            TrialAnswer(entry, title = false)
            said?.let { Text(saidText(it), style = XdText.note, color = Xd.colors.fg) }
            if (!decided) TrialChoices(entry, Modifier.focusRequester(focus).then(guard.keys), canUndo = review.canUndo,
                onDecide = { choice -> act({ act.decide(choice) }) { left -> decidedSaid(choice, left) } },
                onUndo = { act({ act.undo() }) { left -> undoneSaid(left) } })
            if (!decided && onCompare != null && !SessionCompare.aboutClosing(entry.rule)) SheetLine(stringResource(R.string.adv_v_compare), {
                if (guard.ready && !busy) {
                    leave()
                    onCompare(review.titleId)
                }
            }, icon = XdIcons.chevR)
        }
    }
}
