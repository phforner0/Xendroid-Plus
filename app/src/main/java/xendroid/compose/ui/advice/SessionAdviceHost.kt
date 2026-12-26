package xendroid.compose.ui.advice

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xendroid.compose.BuildConfig
import xendroid.compose.R
import xendroid.compose.core.diagnosticsShareIntent
import xendroid.compose.settings.Setting
import xendroid.compose.settings.SettingsSchema
import xendroid.compose.sessions.Applied
import xendroid.compose.sessions.Certainty
import xendroid.compose.sessions.Evidence
import xendroid.compose.sessions.Finding
import xendroid.compose.sessions.OutsideKill
import xendroid.compose.sessions.RunReport
import xendroid.compose.sessions.RunReports
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionRun
import xendroid.compose.sessions.SessionRuns
import xendroid.compose.sessions.State
import xendroid.compose.ui.design.BadgeTone
import xendroid.compose.ui.design.Xd
import xendroid.compose.ui.design.XdBadge
import xendroid.compose.ui.design.XdButton
import xendroid.compose.ui.design.XdButtonKind
import xendroid.compose.ui.design.XdCard
import xendroid.compose.ui.design.XdIcons
import xendroid.compose.ui.design.XdSheet
import xendroid.compose.ui.design.XdText
import xendroid.compose.ui.design.rememberLeaveTouchMode
import xendroid.compose.ui.library.RunReportDialog
import xendroid.compose.ui.settings.optionLabel
import xendroid.compose.ui.settings.settingTitle

/** Round 2: what the end-of-session suggestions remember: when they show, what is muted, what was seen. */
object SessionAdvicePrefs {
    private const val PREFS = "session_advice"
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(context: Context): SessionAdvice.Mode =
        runCatching { SessionAdvice.Mode.valueOf(prefs(context).getString("mode", null) ?: "ALWAYS") }.getOrDefault(SessionAdvice.Mode.ALWAYS)

    fun setMode(context: Context, mode: SessionAdvice.Mode) = prefs(context).edit { putString("mode", mode.name) }

    /** The newest run already looked at: a session is offered once. */
    fun reviewed(context: Context): String? = prefs(context).getString("reviewed", null)
    fun setReviewed(context: Context, runId: String) = prefs(context).edit { putString("reviewed", runId) }


    /** Rule ids, "rule@TITLE" and "game@TITLE" that do not show again. */
    fun muted(context: Context): Set<String> = prefs(context).getStringSet("muted", null).orEmpty().toSet()
    fun mute(context: Context, key: String) = prefs(context).edit { putStringSet("muted", muted(context) + key) }
    fun unmute(context: Context, key: String) = prefs(context).edit { putStringSet("muted", muted(context) - key) }

    fun lastPerformanceShown(context: Context, titleId: String): Long = prefs(context).getLong("perf@${titleId.uppercase()}", 0L)
    fun performanceShown(context: Context, titleId: String, at: Long) = prefs(context).edit { putLong("perf@${titleId.uppercase()}", at) }

    /** "Not until the app opens again": this process only. */
    @Volatile var quietUntilRestart = false

    internal fun memory(context: Context): ReviewMemory = object : ReviewMemory {
        override val mode get() = mode(context)
        override val quiet get() = quietUntilRestart
        override var reviewed
            get() = reviewed(context)
            set(value) { if (value != null) setReviewed(context, value) }
        override fun answered(titleId: String) = prefs(context).getString("answered@$titleId", null)
        override fun answered(titleId: String, answer: String) = prefs(context).edit { putString("answered@$titleId", answer) }
        override val muted get() = muted(context)
        override fun lastPerformanceShown(titleId: String) = SessionAdvicePrefs.lastPerformanceShown(context, titleId)
        override fun performanceShown(titleId: String, at: Long) = SessionAdvicePrefs.performanceShown(context, titleId, at)
    }
}

/**
 * Round 2: back in the app after a session (closed, failed or crashed), "How did <game> go": up
 * to three suggestions from its log and numbers, each applied to the game right there (with
 * Undo). It shows only when there is something to do, once per session; a suggestion, the game
 * or every sheet can be told not to come back, and Settings → Interface sets when they show.
 */
@Composable
fun SessionAdviceHost(onCompare: ((titleId: String) -> Unit)? = null, gameName: suspend (titleId: String?, path: String) -> Pair<String?, String?>) {
    val context = LocalContext.current
    AdviceHost(onReturn = {
        if (withContext(Dispatchers.IO) { runCatching { SessionReviews.settle(context) }.getOrDefault(false) }) HelpChanges.count++
    }, onCompare = onCompare) { keep ->
        withContext(Dispatchers.IO) { runCatching { SessionReviews.look(context, gameName, keep) }.getOrNull() }
            // The game's page may be open behind the sheet.
            .also { if (it is TrialReview) HelpChanges.count++ }
    }
}

/**
 * [look] is asked on every return to the app; its argument is the run of the sheet a recreated
 * screen had. [onReturn] comes with each one, whatever there is to show and whoever wants to see it.
 */
@Composable
internal fun AdviceHost(onReturn: suspend () -> Unit = {}, onCompare: ((titleId: String) -> Unit)? = null, look: suspend (keep: String?) -> Look?) {
    val scope = rememberCoroutineScope()
    var review by remember { mutableStateOf<Look?>(null) }
    var looking by remember { mutableStateOf(false) }
    // The run (or test) whose sheet is up: it survives the screen being recreated (a change of font size).
    var onScreen by rememberSaveable { mutableStateOf<String?>(null) }
    val find by rememberUpdatedState(look)
    val returned by rememberUpdatedState(onReturn)
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e ->
            if (e != Lifecycle.Event.ON_RESUME) return@LifecycleEventObserver
            // First what changed meanwhile: an answer about a value the player has changed since is none.
            val settled = scope.launch { returned() }
            if (review == null && !looking) {
                looking = true
                scope.launch {
                    try {
                        settled.join()
                        review = find(onScreen)
                        onScreen = review?.key
                    } finally {
                        looking = false
                    }
                }
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val leave = { review = null; onScreen = null }
    when (val r = review) {
        is SessionReview -> SessionAdviceSheet(r, onDismiss = leave)
        is TrialReview -> TrialResultSheet(r, onDismiss = leave, onCompare = onCompare)
        null -> {}
    }
}

/** How the session ended, in the shown language: the core's own words are for the report. */
@StringRes
internal fun endingText(run: SessionRun): Int {
    val reason = run.endReason.orEmpty()
    return when {
        reason.contains("GPU device lost", ignoreCase = true) -> R.string.adv_end_gpu
        reason == "cancelled while starting" -> R.string.adv_end_cancelled
        reason.startsWith("The emulator could not open the game's file") -> R.string.adv_end_file
        reason == OutsideKill.MEMORY_REASON -> R.string.adv_end_memory
        reason.startsWith("killed") -> R.string.adv_end_outside
        reason.startsWith("not responding") -> R.string.adv_end_frozen
        run.state == RunState.FAILED ->
            if (reason.startsWith("native crash", ignoreCase = true) || reason == "Java crash") R.string.adv_end_crash
            else R.string.adv_end_failed
        run.state == RunState.INTERRUPTED -> R.string.adv_end_unknown
        else -> R.string.adv_ended
    }
}

internal const val PRESS_GUARD_MS = 500L
private val CONFIRM_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.ButtonA, Key.Spacebar)

/** Whether the focus has to be somewhere: for a controller, or a keyboard on the touch look. Touch shows none. Asked when it has to move. */
@Composable
internal fun rememberKeepsFocus(): () -> Boolean {
    val controller = Xd.controller
    val input = LocalInputModeManager.current
    return { controller || input.inputMode == InputMode.Keyboard }
}

/**
 * The sheet comes up by itself, maybe under a press. The main action waits [PRESS_GUARD_MS]
 * ([ready]), and [keys] drop a press that did not start after that.
 */
internal class PressGuard {
    var ready by mutableStateOf(false)
    private var began = false

    val keys: Modifier = Modifier.onPreviewKeyEvent { e ->
        if (e.key !in CONFIRM_KEYS) return@onPreviewKeyEvent false
        if (ready && e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) began = true
        !began
    }
}

/**
 * "How did <game> go": the session in a line and a chart, one suggestion with its proof, the
 * rest folded, a report and the ways to keep the sheet quiet.
 */
@Composable
fun SessionAdviceSheet(
    review: SessionReview,
    onDismiss: () -> Unit,
    /** Where a suggestion is written and undone; null is the game's own notebook (tests pass theirs). */
    notebook: AdviceNotebook? = null,
) {
    val c = Xd.colors
    val context = LocalContext.current
    val book = notebook ?: remember(review) { SessionReviews.notebook(context, review) }
    val scope = rememberCoroutineScope()
    // What is left of [review], as the rules see it after each write.
    var shown by remember { mutableStateOf(review) }
    val left = shown.advice
    val writes = remember(review) { AdviceWrites(review.applied) }
    var others by rememberSaveable { mutableStateOf(false) }
    var less by rememberSaveable { mutableStateOf(false) }
    var report by remember { mutableStateOf<RunReport?>(null) }
    var reportBusy by remember { mutableStateOf(false) }
    var reportFailed by remember { mutableStateOf(false) }
    val guard = remember { PressGuard() }
    LaunchedEffect(Unit) {
        delay(PRESS_GUARD_MS)
        guard.ready = true
    }
    val strip = remember(review) { drawableStrip(review.strip) }
    val closeFocus = remember { FocusRequester() }
    val othersFocus = remember { FocusRequester() }
    val lessFocus = remember { FocusRequester() }
    val offersChange = review.advice.firstOrNull()?.let { it.values.isNotEmpty() && (!review.testing || it.rule in review.applied) } == true

    // Seen only now that the player closes or decides: a sheet lost with its screen comes back.
    fun seen() = SessionReviews.seen(context, review)
    fun leave() {
        seen()
        onDismiss()
    }

    fun mute(mutedKey: String, finding: Finding) {
        SessionAdvicePrefs.mute(context, mutedKey)
        seen()
        shown = shown.with(shown.advice - finding)
        if (shown.advice.isEmpty()) onDismiss()
    }

    @Composable
    fun Card(f: Finding, main: Boolean) {
        key(f.rule) {
            AdviceCard(
                f, shown, writes,
                // Only the one shown first takes the focus as the sheet opens.
                initial = f.rule == review.advice.firstOrNull()?.rule, guard = guard,
                onToggle = { seen(); writes.toggle(f, book, scope) { now -> shown = refreshed(shown, now, writes.touched) } }, onNotNow = { leave() }.takeIf { main },
            )
        }
    }

    XdSheet(onDismiss = ::leave, title = stringResource(R.string.adv_title, review.name), subtitle = summary(review.run), page = true,
        actions = {
            // With nothing to change the press the sheet came up under would land here.
            XdButton(stringResource(R.string.common_close), { if (offersChange || guard.ready) leave() },
                TOUCH_HEIGHT.focusRequester(closeFocus).then(if (offersChange) Modifier else guard.keys),
                kind = if (offersChange) XdButtonKind.SECONDARY else XdButtonKind.PRIMARY)
        }) {
        // With nothing to change the sheet starts on Close.
        val leaveTouchMode = rememberLeaveTouchMode()
        val keepsFocus = rememberKeepsFocus()
        if (!offersChange) LaunchedEffect(Xd.controller) {
            if (!keepsFocus()) return@LaunchedEffect
            leaveTouchMode()
            repeat(FOCUS_FRAMES) { withFrameNanos { } }
            runCatching { closeFocus.requestFocus() }
        }
        val rest = left.drop(1)
        // B closes what is open first, then the sheet. The last of the others may have gone from an open fold.
        BackHandler(enabled = others && rest.isNotEmpty() || less) {
            val head = if (less) lessFocus else othersFocus
            if (less) less = false else others = false
            runCatching { head.requestFocus() }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (strip != null) SessionStripChart(strip)
            left.firstOrNull()?.let { Card(it, main = true) }
            if (rest.isNotEmpty()) {
                Fold(pluralStringResource(R.plurals.adv_more, rest.size, rest.size), others, { others = !others }, Modifier.focusRequester(othersFocus))
                if (others) for (f in rest) Card(f, main = false)
            }
            SheetLine(stringResource(R.string.adv_q_report), {
                reportFailed = false
                scope.launch {
                    val history = runCatching { withContext(Dispatchers.IO) { book.history() } }.getOrNull()
                    runCatching {
                        RunReports.build(review.run, review.events, emptyList(), SessionRuns.reportDevice(BuildConfig.VERSION_NAME),
                            System.currentTimeMillis(), review.strip, history)
                    }.onSuccess { report = it }.onFailure { reportFailed = true }
                }
            }, icon = XdIcons.share)
            if (reportFailed) Text(stringResource(R.string.lib_report_failed), style = XdText.note, color = c.fg2)
            Fold(stringResource(R.string.adv_less_often), less, { less = !less }, Modifier.focusRequester(lessFocus))
            if (less) {
                left.firstOrNull()?.let { main ->
                    SheetLine(stringResource(R.string.adv_mute_here), { mute(SessionAdvice.ruleKey(main.rule, review.titleId), main) })
                    SheetLine(stringResource(R.string.adv_mute_rule), { mute(main.rule.id, main) })
                }
                SheetLine(stringResource(R.string.adv_quiet), { SessionAdvicePrefs.quietUntilRestart = true; leave() })
                SheetLine(stringResource(R.string.adv_mute_game), { SessionAdvicePrefs.mute(context, SessionAdvice.gameKey(review.titleId)); leave() })
                SheetLine(stringResource(R.string.adv_never), { SessionAdvicePrefs.setMode(context, SessionAdvice.Mode.NEVER); leave() })
                Text(stringResource(R.string.adv_settings_hint), style = XdText.note, color = c.fg3)
            }
        }
    }

    report?.let { ready ->
        RunReportDialog(ready, reportBusy, onShare = {
            reportBusy = true
            scope.launch {
                runCatching {
                    val file = withContext(Dispatchers.IO) { SessionRuns.writeReport(context, ready) }
                    context.startActivity(diagnosticsShareIntent(context, file))
                }.onFailure { reportFailed = true }
                report = null
                reportBusy = false
            }
        }, onDismiss = { report = null })
    }
}

internal val TOUCH_HEIGHT = Modifier.heightIn(min = 48.dp)
internal const val FOCUS_FRAMES = 3
private const val CHANGE_LINES = 3

/** A line of the sheet or of the card that does something. */
@Composable
internal fun SheetLine(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) =
    XdButton(text, onClick, modifier.fillMaxWidth().then(TOUCH_HEIGHT), kind = XdButtonKind.GHOST, icon = icon)

/** The head of a folded part. */
@Composable
internal fun Fold(text: String, open: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) =
    SheetLine(text, onClick, modifier, icon = if (open) XdIcons.chevD else XdIcons.chevR)

/** What was applied from a sheet or a card, one write at a time. [initial]: already in the notebook. */
internal class AdviceWrites(initial: Map<SessionAdvice.Rule, String>) {
    val applied = mutableStateMapOf<SessionAdvice.Rule, String>().apply { initial.forEach { (rule, id) -> put(rule, id) } }
    var said by mutableStateOf<Pair<SessionAdvice.Rule, Said>?>(null)
    /** What was applied or undone here, and the last of it to be pressed. */
    val touched = mutableSetOf<SessionAdvice.Rule>()
    var last by mutableStateOf<SessionAdvice.Rule?>(null)
        private set
    private var busy = false

    /** Applies [f], or undoes it when it is applied. [onWritten] gets what the rules say then. */
    fun toggle(f: Finding, notebook: AdviceNotebook, scope: CoroutineScope, onWritten: (SessionReview) -> Unit) {
        // A second press while the first is writing would undo what it has not heard of yet.
        if (busy) return
        busy = true
        last = f.rule
        said = null
        scope.launch {
            val entry = applied[f.rule]
            var unfinished = false
            runCatching {
                if (entry == null) {
                    when (val result = withContext(Dispatchers.IO) { notebook.apply(f) }) {
                        is Applied.Done -> {
                            applied[f.rule] = result.entry.id
                            if (result.entry.state == State.WAITING) said = f.rule to waitingSaid(result.entry)
                        }
                        is Applied.Not -> said = f.rule to Said(notAppliedText(result.why))
                    }
                } else {
                    val left = withContext(Dispatchers.IO) { notebook.undo(entry) }
                    // Not finished: the game still has it, and pressing again tries again.
                    unfinished = left?.state == State.UNDOING
                    if (!unfinished) applied.remove(f.rule)
                    said = undoneSaid(left)?.let { f.rule to it }
                }
                touched += f.rule
                runCatching { withContext(Dispatchers.IO) { notebook.again() } }.getOrNull()?.let { now ->
                    // Looking again may have finished it.
                    if (unfinished && f.rule !in now.applied) {
                        applied.remove(f.rule)
                        said = null
                    }
                    onWritten(now)
                }
            }.onFailure { said = f.rule to Said(R.string.adv_save_failed) }
            busy = false
            HelpChanges.count++
        }
    }
}

/** [said] with the names of the settings it is about. */
@Composable
internal fun saidText(said: Said): String =
    if (said.minutes != null) stringResource(said.text, said.minutes)
    else if (said.settings.isEmpty()) stringResource(said.text)
    else stringResource(said.text, said.settings.map { settingName(it) }.joinToString(", "))

@Composable
internal fun settingName(key: String): String = SettingsSchema.byKey[key]?.let { settingTitle(it) } ?: key.substringAfter('|')

/** One suggestion: what and how sure, up to two proofs, what weighs against, the change and the buttons. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdviceCard(
    f: Finding,
    review: SessionReview,
    writes: AdviceWrites,
    initial: Boolean,
    /** For the button the card comes up with; null where nothing comes up under a press. */
    guard: PressGuard?,
    onToggle: () -> Unit,
    onNotNow: (() -> Unit)?,
) {
    val c = Xd.colors
    val done = f.rule in writes.applied
    // One change at a time: another waits for the test to be decided.
    val offered = f.values.isNotEmpty() && (done || !review.testing)
    val said = writes.said?.takeIf { it.first == f.rule }?.second
    val tests = remember(f, review.facts) { review.tests(f) }
    // Apply and Undo take each other's place: the focus follows.
    val action = remember { FocusRequester() }
    val pressed = writes.last == f.rule
    // The one that takes the other's place waits too: the second press of a double one is not for it.
    val held = remember(done) { if (pressed) PressGuard() else guard }
    if (held != null && held !== guard) LaunchedEffect(held) {
        delay(PRESS_GUARD_MS)
        held.ready = true
    }
    val press = { if (held?.ready != false) onToggle() }
    val leaveTouchMode = rememberLeaveTouchMode()
    val keepsFocus = rememberKeepsFocus()
    if (offered && (initial || pressed)) LaunchedEffect(done, Xd.controller) {
        if (!keepsFocus()) return@LaunchedEffect
        leaveTouchMode()
        repeat(FOCUS_FRAMES) { withFrameNanos { } }
        runCatching { action.requestFocus() }
    }
    XdCard(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(adviceText(Evidence(SessionAdvice.title(f))) ?: stringResource(R.string.adv_option), Modifier.weight(1f),
                style = XdText.label, color = c.fg)
            // With no proof to show, how sure it is would be made up.
            if (f.evidence.isNotEmpty()) XdBadge(stringResource(certaintyText(f.certainty)), tone = certaintyTone(f.certainty))
        }
        for (line in f.evidence.take(2)) adviceText(line)?.let { Text(it, style = XdText.bodySm, color = c.fg2) }
        f.against?.let { e -> adviceText(e)?.let { Text(stringResource(R.string.adv_against, it), style = XdText.bodySm, color = c.fg2) } }
        val driver = review.run.driver?.takeIf { it.loader == "custom" }?.label?.substringBefore(" \u00b7 ")
        for (line in changeLines(f.values, { review.before[it] ?: review.facts.effective(it) }, driver, R.string.adv_change))
            Text(line, style = XdText.labelSm, color = c.fg)
        if (done) XdBadge(stringResource(R.string.adv_applied), tone = BadgeTone.OK)
        said?.let { Text(saidText(it), style = XdText.note, color = c.fg) }
        if (f.values.isNotEmpty() && !offered) Text(stringResource(R.string.adv_test_busy), style = XdText.note, color = c.fg2)
        // Without values it only explains.
        if (offered) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val place = TOUCH_HEIGHT.focusRequester(action).then(held?.keys ?: Modifier)
                if (!done) {
                    XdButton(stringResource(if (tests) R.string.adv_test else R.string.adv_apply), press, place, kind = XdButtonKind.PRIMARY, icon = XdIcons.check)
                    if (onNotNow != null) XdButton(stringResource(R.string.adv_not_now), onNotNow, TOUCH_HEIGHT, kind = XdButtonKind.GHOST)
                } else {
                    XdButton(stringResource(R.string.xd_undo), press, place, icon = XdIcons.reset)
                }
            }
        }
    }
}

/**
 * "Resolution scale: 2x → 1x", as [line] says it, one per setting of [values] (the two scales as
 * one). [driver]: the name of the installed driver among the "from" values.
 */
@Composable
internal fun changeLines(values: Map<String, String?>, before: (String) -> String?, driver: String?, @StringRes line: Int): List<String> {
    val out = mutableListOf<String>()
    val scale = SessionAdvice.SCALE_X in values && SessionAdvice.SCALE_Y in values
    if (scale) {
        out += stringResource(line, stringResource(R.string.adv_label_scale),
            scaleName(before(SessionAdvice.SCALE_X), before(SessionAdvice.SCALE_Y)),
            scaleName(values[SessionAdvice.SCALE_X], values[SessionAdvice.SCALE_Y]))
    }
    val rest = values.entries.filter { !scale || it.key != SessionAdvice.SCALE_X && it.key != SessionAdvice.SCALE_Y }
    for ((key, value) in rest.take(CHANGE_LINES)) {
        out += stringResource(line, settingName(key), shownValue(key, before(key), driver), shownValue(key, value, null))
    }
    if (rest.size > CHANGE_LINES) out += stringResource(R.string.adv_change_more, rest.size - CHANGE_LINES)
    return out
}

@Composable
private fun scaleName(x: String?, y: String?): String = when {
    x == null && y == null -> stringResource(R.string.adv_value_global)
    // One of the two follows the global value.
    x == null || y == null -> stringResource(R.string.adv_value_global).let { "${x?.plus("x") ?: it} / ${y?.plus("x") ?: it}" }
    x == y -> "${x}x"
    else -> "${x}x$y"
}

/** A setting's value as the settings screens show it; null is the global one. [driver]: the installed driver's name. */
@Composable
private fun shownValue(key: String, raw: String?, driver: String?): String {
    if (raw == null) return stringResource(R.string.adv_value_global)
    val s = SettingsSchema.byKey[key]
    return when {
        key == SessionAdvice.DRIVER ->
            if (raw.isEmpty()) stringResource(R.string.adv_value_system_driver)
            else driver ?: raw.substringBeforeLast('/').substringAfterLast('/')
        key == SessionAdvice.PIPELINE_THREADS && raw == "-1" -> stringResource(R.string.adv_value_auto)
        s is Setting.Bool -> stringResource(if (raw.toBoolean()) R.string.xd_on else R.string.xd_off)
        s is Setting.ListChoice -> optionLabel(s, raw, s.options.firstOrNull { it.value == raw }?.label ?: raw)
        else -> raw
    }
}

/** "42 min · 30 FPS (low 24) · ended normally" or how it failed. */
@Composable
private fun summary(run: SessionRun): String {
    val played = run.playedMs?.let { xendroid.compose.sessions.formatPlayTime(it) }
    val p = run.performance?.takeIf { it.sampledSeconds > 0 }
    val fps = p?.fpsPercentile(0.5)?.let { median -> p.fpsPercentile(0.05)?.let { low -> stringResource(R.string.adv_fps, median, low) } }
    return listOfNotNull(played, fps, stringResource(endingText(run))).joinToString(" \u00b7 ")
}

@StringRes
private fun certaintyText(certainty: Certainty): Int = when (certainty) {
    Certainty.PROVEN -> R.string.adv_sure_proven
    Certainty.LIKELY -> R.string.adv_sure_likely
    Certainty.POSSIBLE -> R.string.adv_sure_possible
    Certainty.UNKNOWN -> R.string.adv_sure_unknown
}

private fun certaintyTone(certainty: Certainty): BadgeTone = when (certainty) {
    Certainty.PROVEN -> BadgeTone.OK
    Certainty.LIKELY -> BadgeTone.ACCENT
    Certainty.POSSIBLE -> BadgeTone.WARN
    Certainty.UNKNOWN -> BadgeTone.NEUTRAL
}

/** [e] in the shown language; null for a line this version has no text for. */
@Composable
private fun adviceText(e: Evidence): String? = adviceString(e.text)?.let { id ->
    if (e.args.isEmpty()) stringResource(id) else stringResource(id, *e.args.toTypedArray())
}

/** The texts the rules name, by id: a lookup by name would let the resource shrinker drop them. */
@StringRes
internal fun adviceString(name: String): Int? = when (name) {
    "adv_t_system_driver" -> R.string.adv_t_system_driver
    "adv_t_reset_game" -> R.string.adv_t_reset_game
    "adv_t_reset_profile" -> R.string.adv_t_reset_profile
    "adv_t_not_opened" -> R.string.adv_t_not_opened
    "adv_t_pipelines" -> R.string.adv_t_pipelines
    "adv_t_scale" -> R.string.adv_t_scale
    "adv_t_steady" -> R.string.adv_t_steady
    "adv_t_audio" -> R.string.adv_t_audio
    "adv_t_audio_slow" -> R.string.adv_t_audio_slow
    "adv_t_heat" -> R.string.adv_t_heat
    "adv_t_hot" -> R.string.adv_t_hot
    "adv_t_memory" -> R.string.adv_t_memory
    "adv_t_killed" -> R.string.adv_t_killed
    "adv_t_crash" -> R.string.adv_t_crash
    "adv_r_driver_crash" -> R.string.adv_r_driver_crash
    "adv_r_driver_crash_unnamed" -> R.string.adv_r_driver_crash_unnamed
    "adv_r_driver_lost" -> R.string.adv_r_driver_lost
    "adv_r_driver_lost_unnamed" -> R.string.adv_r_driver_lost_unnamed
    "adv_r_crash_unknown" -> R.string.adv_r_crash_unknown
    "adv_r_crash_elsewhere" -> R.string.adv_r_crash_elsewhere
    "adv_r_reset_game" -> R.string.adv_r_reset_game
    "adv_r_reset_profile" -> R.string.adv_r_reset_profile
    "adv_r_guard" -> R.string.adv_r_guard
    "adv_r_guard_clears" -> R.string.adv_r_guard_clears
    "adv_r_memory" -> R.string.adv_r_memory
    "adv_r_memory_scale" -> R.string.adv_r_memory_scale
    "adv_r_memory_apps" -> R.string.adv_r_memory_apps
    "adv_r_killed" -> R.string.adv_r_killed
    "adv_r_crash_app" -> R.string.adv_r_crash_app
    "adv_r_crash_game" -> R.string.adv_r_crash_game
    "adv_r_crash_frozen" -> R.string.adv_r_crash_frozen
    "adv_r_scale" -> R.string.adv_r_scale
    "adv_r_scale_ran" -> R.string.adv_r_scale_ran
    "adv_r_scale_pixels" -> R.string.adv_r_scale_pixels
    "adv_r_steady" -> R.string.adv_r_steady
    "adv_r_pipelines" -> R.string.adv_r_pipelines
    "adv_r_pipelines_next" -> R.string.adv_r_pipelines_next
    "adv_r_pipelines_sync" -> R.string.adv_r_pipelines_sync
    "adv_r_pipelines_threads" -> R.string.adv_r_pipelines_threads
    "adv_r_audio" -> R.string.adv_r_audio
    "adv_r_audio_slow" -> R.string.adv_r_audio_slow
    "adv_r_heat_limit" -> R.string.adv_r_heat_limit
    "adv_r_heat" -> R.string.adv_r_heat
    "adv_r_driver_slower" -> R.string.adv_r_driver_slower
    "adv_a_driver_clean" -> R.string.adv_a_driver_clean
    "adv_a_cpu" -> R.string.adv_a_cpu
    "adv_a_slow_motion" -> R.string.adv_a_slow_motion
    "adv_a_pop_in" -> R.string.adv_a_pop_in
    "adv_a_bluetooth" -> R.string.adv_a_bluetooth
    "adv_a_scene" -> R.string.adv_a_scene
    "adv_a_charging" -> R.string.adv_a_charging
    else -> null
}
