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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xendroid.compose.BuildConfig
import xendroid.compose.R
import xendroid.compose.core.diagnosticsShareIntent
import xendroid.compose.settings.ConfigHandle
import xendroid.compose.settings.ConfigStore
import xendroid.compose.settings.ConfigValueShape
import xendroid.compose.settings.ProfileBootGuard
import xendroid.compose.settings.Setting
import xendroid.compose.settings.SettingsSchema
import xendroid.compose.sessions.Certainty
import xendroid.compose.sessions.Evidence
import xendroid.compose.sessions.Finding
import xendroid.compose.sessions.OutsideKill
import xendroid.compose.sessions.RunEventLog
import xendroid.compose.sessions.RunReport
import xendroid.compose.sessions.RunReports
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionFacts
import xendroid.compose.sessions.SessionRun
import xendroid.compose.sessions.SessionRuns
import xendroid.compose.sessions.SessionStrip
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

    fun lastPerformanceShown(context: Context, titleId: String): Long = prefs(context).getLong("perf@${titleId.uppercase()}", 0L)
    fun performanceShown(context: Context, titleId: String, at: Long) = prefs(context).edit { putLong("perf@${titleId.uppercase()}", at) }

    /** "Not until the app opens again": this process only. */
    @Volatile var quietUntilRestart = false
}

/** A session worth suggesting something for: its run, the game and what is left to show. */
class SessionReview(
    val run: SessionRun,
    val titleId: String,
    val name: String,
    val advice: List<Finding>,
    /** What was recorded beside the run, for its chart and its report. */
    val strip: SessionStrip? = null,
    val events: RunEventLog? = null,
    /** What the next session would run with, for the settings [advice] writes: the "from" of each change. */
    val before: Map<String, String?> = emptyMap(),
)

/**
 * Round 2: back in the app after a session (closed, failed or crashed), "How did <game> go": up
 * to three suggestions from its log and numbers, each applied to the game right there (with
 * Undo). It shows only when there is something to do, once per session; a suggestion, the game
 * or every sheet can be told not to come back, and Settings → Interface sets when they show.
 */
@Composable
fun SessionAdviceHost(gameName: suspend (titleId: String?, path: String) -> Pair<String?, String?>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var review by remember { mutableStateOf<SessionReview?>(null) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME && review == null) scope.launch {
                review = withContext(Dispatchers.IO) { runCatching { SessionReviews.look(context, gameName) }.getOrNull() }
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    review?.let { r -> SessionAdviceSheet(r, onDismiss = { review = null }) }
}

/** Looking for a session to review, and applying a suggestion to its game. */
object SessionReviews {
    /** The newest finished session, if it is new, worth a look and has something left to say. */
    suspend fun look(context: Context, gameName: suspend (titleId: String?, path: String) -> Pair<String?, String?>): SessionReview? {
        if (SessionAdvicePrefs.quietUntilRestart) return null
        val mode = SessionAdvicePrefs.mode(context)
        if (mode == SessionAdvice.Mode.NEVER) return null
        val store = SessionRuns.store()
        // A game process that just died may have left its run open: close it first (as the
        // app does when it comes back), so its own session is the one looked at.
        runCatching { store.reconcile(SessionRuns.fates(context)) }
        val runs = store.runs()
        val run = runs.firstOrNull { it.state.final } ?: return null
        if (run.runId == SessionAdvicePrefs.reviewed(context)) return null
        SessionAdvicePrefs.setReviewed(context, run.runId)
        val facts = SessionFacts.of(run, runs, store::events, store::strip, SessionRuns.tellsMemoryKills())
        if (!SessionAdvice.worthALook(facts)) return null
        val (title, name) = gameName(run.titleId, run.gamePath)
        val titleId = (run.titleId ?: title)?.uppercase()?.takeIf { it.matches(Regex("[0-9A-F]{8}")) && it != "00000000" } ?: return null
        val all = advise(context, facts, titleId)
        val now = System.currentTimeMillis()
        val shown = SessionAdvice.shown(all, titleId, mode, SessionAdvicePrefs.muted(context),
            SessionAdvicePrefs.lastPerformanceShown(context, titleId), now)
        if (shown.isEmpty()) return null
        if (shown.any { !it.rule.error }) SessionAdvicePrefs.performanceShown(context, titleId, now)
        val before = runCatching { current(context, titleId, shown.flatMap { it.values.keys }.toSet()) }.getOrDefault(emptyMap())
        return SessionReview(run, titleId, name ?: java.io.File(run.gamePath).nameWithoutExtension, shown, facts.strip, facts.events, before)
    }

    /** The rules over [facts], with the game's values as its next session would read them. */
    fun advise(context: Context, facts: SessionFacts, titleId: String): List<Finding> = withConfigs(context, titleId) { game, global ->
        val own = SettingsSchema.allSettings.mapNotNull { s -> read(game, s.key)?.let { s.key to it } }.toMap()
        SessionAdvice.of(facts, SessionAdvice.Game(
            own = own.keys,
            saved = { key -> own[key] ?: read(global, key) ?: SettingsSchema.byKey[key]?.let(::defaultRaw) },
            guard = runCatching { guard(titleId, own) }.getOrDefault(SessionAdvice.Guard.IDLE),
        ))
    }

    /** The values the game's next session would read for [keys]. */
    fun current(context: Context, titleId: String, keys: Set<String>): Map<String, String?> = withConfigs(context, titleId) { game, global ->
        keys.associateWith { key -> read(game, key) ?: read(global, key) ?: SettingsSchema.byKey[key]?.let(::defaultRaw) }
    }

    private fun <T> withConfigs(context: Context, titleId: String, use: (game: ConfigHandle, global: ConfigHandle?) -> T): T {
        val store = ConfigStore(context)
        val game = store.openGameConfig(titleId)
        val global = runCatching { store.openLiveSnapshot() }.getOrNull()
        try {
            return use(game, global)
        } finally {
            game.closeDiscard()
            global?.closeDiscard()
        }
    }

    private fun read(h: ConfigHandle?, key: String): String? = h?.getString(key.substringBefore('|'), key.substringAfter('|'))

    /** What the boot guard's record says it will do with [own], the game's values ([ProfileBootGuard.evaluateBeforeLaunch]). */
    private fun guard(titleId: String, own: Map<String, String>): SessionAdvice.Guard {
        val file = java.io.File(xendroid.compose.Application.get_internal_data_dir(), ProfileBootGuard.FILE_NAME)
        val record = ProfileBootGuard(file).recordFor(titleId) ?: return SessionAdvice.Guard.IDLE
        val now = ProfileBootGuard.computeFingerprint(own)
        val good = record.lastKnownGoodOverrides
        return when {
            record.hasLastKnownGood && ProfileBootGuard.computeFingerprint(good) == now -> SessionAdvice.Guard.OPENED_BEFORE
            own.isEmpty() || record.pending?.configFingerprint != now || record.rolledBackFingerprint == now -> SessionAdvice.Guard.IDLE
            record.hasLastKnownGood && good.isNotEmpty() -> SessionAdvice.Guard.LAST_GOOD
            else -> SessionAdvice.Guard.CLEARS
        }
    }

    /** Writes [advice] to the game's config; returns the values it had, for Undo (null: none of its own). */
    fun apply(context: Context, titleId: String, advice: Finding): Map<String, String?> {
        val store = ConfigStore(context)
        val game = store.openGameConfig(titleId)
        val before = try {
            advice.values.keys.associateWith { key -> game.getString(key.substringBefore('|'), key.substringAfter('|')) }
        } finally { game.closeDiscard() }
        write(store, titleId, advice.values)
        return before
    }

    fun undo(context: Context, titleId: String, before: Map<String, String?>) = write(ConfigStore(context), titleId, before)

    private fun write(store: ConfigStore, titleId: String, values: Map<String, String?>) {
        store.editGameConfig(titleId) { h ->
            values.forEach { (key, value) ->
                val s = SettingsSchema.byKey[key]
                if (value == null || s == null) h.remove(key.substringBefore('|'), key.substringAfter('|')) else h.putSetting(s, value)
            }
        }
    }

    private fun defaultRaw(s: Setting): String = when (s) {
        is Setting.Bool -> ConfigValueShape.bool(s.default)
        is Setting.IntRange -> s.default.toString()
        is Setting.ListChoice -> s.default
        is Setting.Text -> s.default
        is Setting.Action -> s.default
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

private const val PRESS_GUARD_MS = 500L
private val CONFIRM_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.ButtonA, Key.Spacebar)

/**
 * The sheet comes up by itself, maybe under a press. The main action waits [PRESS_GUARD_MS]
 * ([ready]), and [keys] drop a press that did not start after that.
 */
private class PressGuard {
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
    /** Writes a suggestion to the game, returning what to undo it with (tests pass their own). */
    apply: ((Finding) -> Map<String, String?>)? = null,
    undo: ((Map<String, String?>) -> Unit)? = null,
) {
    val c = Xd.colors
    val context = LocalContext.current
    val app = context.applicationContext
    val doApply = apply ?: { a -> SessionReviews.apply(app, review.titleId, a) }
    val doUndo = undo ?: { before -> SessionReviews.undo(app, review.titleId, before) }
    val scope = rememberCoroutineScope()
    var left by remember { mutableStateOf(review.advice) }
    val applied = remember { mutableStateMapOf<SessionAdvice.Rule, Map<String, String?>>() }
    var busy by remember { mutableStateOf<SessionAdvice.Rule?>(null) }
    var failed by remember { mutableStateOf<SessionAdvice.Rule?>(null) }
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
    val facts = remember(review) { SessionFacts(review.run) }
    val strip = remember(review) { drawableStrip(review.strip) }
    val closeFocus = remember { FocusRequester() }
    val othersFocus = remember { FocusRequester() }
    val lessFocus = remember { FocusRequester() }
    val offersChange = review.advice.firstOrNull()?.values?.isNotEmpty() == true

    fun toggle(f: Finding) {
        // One write at a time: a second press would take the new values for the ones to undo to.
        if (busy != null) return
        busy = f.rule
        failed = null
        scope.launch {
            val done = applied[f.rule]
            runCatching {
                withContext(Dispatchers.IO) { if (done == null) doApply(f) else { doUndo(done); null } }
            }.onSuccess { before -> if (before == null) applied.remove(f.rule) else applied.put(f.rule, before) }
                .onFailure { failed = f.rule }
            busy = null
        }
    }

    fun mute(mutedKey: String, finding: Finding) {
        SessionAdvicePrefs.mute(context, mutedKey)
        left = left - finding
        if (left.isEmpty()) onDismiss()
    }

    @Composable
    fun Card(f: Finding, main: Boolean) {
        key(f.rule) {
            AdviceCard(
                f, review, facts, done = f.rule in applied, failed = failed == f.rule,
                // Only the one shown first takes the focus as the sheet opens.
                initial = f.rule == review.advice.firstOrNull()?.rule, guard = guard,
                onToggle = { toggle(f) }, onNotNow = onDismiss.takeIf { main },
            )
        }
    }

    XdSheet(onDismiss = onDismiss, title = stringResource(R.string.adv_title, review.name), subtitle = summary(review.run), page = true,
        actions = {
            XdButton(stringResource(R.string.common_close), onDismiss, TOUCH_HEIGHT.focusRequester(closeFocus),
                kind = if (offersChange) XdButtonKind.SECONDARY else XdButtonKind.PRIMARY)
        }) {
        // With nothing to change the sheet starts on Close.
        val leaveTouchMode = rememberLeaveTouchMode()
        if (Xd.controller && !offersChange) LaunchedEffect(Unit) {
            leaveTouchMode()
            repeat(FOCUS_FRAMES) { withFrameNanos { } }
            runCatching { closeFocus.requestFocus() }
        }
        // B closes what is open first, then the sheet.
        BackHandler(enabled = others || less) {
            val head = if (less) lessFocus else othersFocus
            if (less) less = false else others = false
            runCatching { head.requestFocus() }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (strip != null) SessionStripChart(strip)
            left.firstOrNull()?.let { Card(it, main = true) }
            val rest = left.drop(1)
            if (rest.isNotEmpty()) {
                Fold(stringResource(R.string.adv_more, rest.size), others, { others = !others }, Modifier.focusRequester(othersFocus))
                if (others) for (f in rest) Card(f, main = false)
            }
            SheetLine(stringResource(R.string.adv_q_report), {
                reportFailed = false
                runCatching {
                    RunReports.build(review.run, review.events, emptyList(), SessionRuns.reportDevice(BuildConfig.VERSION_NAME),
                        System.currentTimeMillis(), review.strip)
                }.onSuccess { report = it }.onFailure { reportFailed = true }
            }, icon = XdIcons.share)
            if (reportFailed) Text(stringResource(R.string.lib_report_failed), style = XdText.note, color = c.fg2)
            Fold(stringResource(R.string.adv_less_often), less, { less = !less }, Modifier.focusRequester(lessFocus))
            if (less) {
                left.firstOrNull()?.let { main ->
                    SheetLine(stringResource(R.string.adv_mute_here), { mute(SessionAdvice.ruleKey(main.rule, review.titleId), main) })
                    SheetLine(stringResource(R.string.adv_mute_rule), { mute(main.rule.id, main) })
                }
                SheetLine(stringResource(R.string.adv_quiet), { SessionAdvicePrefs.quietUntilRestart = true; onDismiss() })
                SheetLine(stringResource(R.string.adv_mute_game), { SessionAdvicePrefs.mute(context, SessionAdvice.gameKey(review.titleId)); onDismiss() })
                SheetLine(stringResource(R.string.adv_never), { SessionAdvicePrefs.setMode(context, SessionAdvice.Mode.NEVER); onDismiss() })
                Text(stringResource(R.string.adv_settings_hint), style = XdText.note, color = c.fg3)
            }
        }
    }

    report?.let { shown ->
        RunReportDialog(shown, reportBusy, onShare = {
            reportBusy = true
            scope.launch {
                runCatching {
                    val file = withContext(Dispatchers.IO) { SessionRuns.writeReport(context, shown) }
                    context.startActivity(diagnosticsShareIntent(context, file))
                }.onFailure { reportFailed = true }
                report = null
                reportBusy = false
            }
        }, onDismiss = { report = null })
    }
}

private val TOUCH_HEIGHT = Modifier.heightIn(min = 48.dp)
private const val FOCUS_FRAMES = 3
private const val CHANGE_LINES = 3

/** A line of the sheet that does something. */
@Composable
private fun SheetLine(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) =
    XdButton(text, onClick, modifier.fillMaxWidth().then(TOUCH_HEIGHT), kind = XdButtonKind.GHOST, icon = icon)

/** The head of a folded part. */
@Composable
private fun Fold(text: String, open: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) =
    SheetLine(text, onClick, modifier, icon = if (open) XdIcons.chevD else XdIcons.chevR)

/** One suggestion: what and how sure, up to two proofs, what weighs against, the change and the buttons. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdviceCard(
    f: Finding,
    review: SessionReview,
    facts: SessionFacts,
    done: Boolean,
    failed: Boolean,
    initial: Boolean,
    guard: PressGuard,
    onToggle: () -> Unit,
    onNotNow: (() -> Unit)?,
) {
    val c = Xd.colors
    // Apply and Undo take each other's place: the focus follows.
    val action = remember { FocusRequester() }
    var pressed by remember { mutableStateOf(false) }
    val leaveTouchMode = rememberLeaveTouchMode()
    if (Xd.controller && f.values.isNotEmpty() && (initial || pressed)) LaunchedEffect(done) {
        leaveTouchMode()
        repeat(FOCUS_FRAMES) { withFrameNanos { } }
        runCatching { action.requestFocus() }
    }
    XdCard(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(adviceText(Evidence(SessionAdvice.title(f))) ?: stringResource(R.string.adv_option), Modifier.weight(1f),
                style = XdText.label, color = c.fg)
            XdBadge(stringResource(certaintyText(f.certainty)), tone = certaintyTone(f.certainty))
        }
        for (line in f.evidence.take(2)) adviceText(line)?.let { Text(it, style = XdText.bodySm, color = c.fg2) }
        f.against?.let { e -> adviceText(e)?.let { Text(stringResource(R.string.adv_against, it), style = XdText.bodySm, color = c.fg2) } }
        for (line in changeLines(f, review, facts)) Text(line, style = XdText.labelSm, color = c.fg)
        if (done) XdBadge(stringResource(R.string.adv_applied), tone = BadgeTone.OK)
        if (failed) Text(stringResource(R.string.adv_save_failed), style = XdText.note, color = c.fg)
        // Without values it only explains.
        if (f.values.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val place = TOUCH_HEIGHT.focusRequester(action)
                if (!done) {
                    XdButton(stringResource(R.string.adv_apply), { if (guard.ready) { pressed = true; onToggle() } },
                        place.then(guard.keys), kind = XdButtonKind.PRIMARY, icon = XdIcons.check)
                    if (onNotNow != null) XdButton(stringResource(R.string.adv_not_now), onNotNow, TOUCH_HEIGHT, kind = XdButtonKind.GHOST)
                } else {
                    XdButton(stringResource(R.string.xd_undo), { pressed = true; onToggle() }, place, icon = XdIcons.reset)
                }
            }
        }
    }
}

/** "Resolution scale: 2x → 1x, only in this game", one line per setting [f] writes (the two scales as one). */
@Composable
private fun changeLines(f: Finding, review: SessionReview, facts: SessionFacts): List<String> {
    fun before(key: String) = review.before[key] ?: facts.effective(key)
    val driver = review.run.driver?.takeIf { it.loader == "custom" }?.label?.substringBefore(" \u00b7 ")
    val out = mutableListOf<String>()
    val scale = SessionAdvice.SCALE_X in f.values && SessionAdvice.SCALE_Y in f.values
    if (scale) {
        out += stringResource(R.string.adv_change, stringResource(R.string.adv_label_scale),
            scaleName(before(SessionAdvice.SCALE_X), before(SessionAdvice.SCALE_Y)),
            scaleName(f.values[SessionAdvice.SCALE_X], f.values[SessionAdvice.SCALE_Y]))
    }
    val rest = f.values.entries.filter { !scale || it.key != SessionAdvice.SCALE_X && it.key != SessionAdvice.SCALE_Y }
    for ((key, value) in rest.take(CHANGE_LINES)) {
        val label = SettingsSchema.byKey[key]?.let { settingTitle(it) } ?: key.substringAfter('|')
        out += stringResource(R.string.adv_change, label, shownValue(key, before(key), driver), shownValue(key, value, null))
    }
    if (rest.size > CHANGE_LINES) out += stringResource(R.string.adv_change_more, rest.size - CHANGE_LINES)
    return out
}

@Composable
private fun scaleName(x: String?, y: String?): String = when {
    x == null || y == null -> stringResource(R.string.adv_value_global)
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
