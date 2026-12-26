package xendroid.compose.ui.advice

import android.content.Context
import androidx.annotation.StringRes
import kotlinx.coroutines.delay
import xendroid.compose.Application
import xendroid.compose.BuildConfig
import xendroid.compose.R
import xendroid.compose.compatibility.AppliedProfile
import xendroid.compose.compatibility.SettingsProfileStore
import xendroid.compose.compatibility.SettingsProfiles
import xendroid.compose.settings.ConfigHandle
import xendroid.compose.settings.ConfigStore
import xendroid.compose.settings.ConfigValueShape
import xendroid.compose.settings.OpenGameEditors
import xendroid.compose.settings.ProfileBootGuard
import xendroid.compose.settings.Setting
import xendroid.compose.settings.SettingsSchema
import xendroid.compose.sessions.Applied
import xendroid.compose.sessions.Certainty
import xendroid.compose.sessions.Finding
import xendroid.compose.sessions.GameHelp
import xendroid.compose.sessions.GameHelpStore
import xendroid.compose.sessions.GameHelps
import xendroid.compose.sessions.HelpEntry
import xendroid.compose.sessions.NotApplied
import xendroid.compose.sessions.RunEventLog
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionCompare
import xendroid.compose.sessions.SessionFacts
import xendroid.compose.sessions.SessionRun
import xendroid.compose.sessions.SessionRuns
import xendroid.compose.sessions.SessionStrip
import xendroid.compose.sessions.Source
import xendroid.compose.sessions.State
import xendroid.compose.sessions.TrialEvent
import xendroid.compose.sessions.TrialWatch
import xendroid.compose.sessions.Tried
import xendroid.compose.sessions.Why

/** What a return to the app has to show. */
sealed interface Look {
    /** What brings the same sheet back when the screen is recreated. */
    val key: String
}

/** The answer of a test, waiting for the player to keep the change or not. */
class TrialReview(val titleId: String, val name: String, val entry: HelpEntry, val canUndo: Boolean = true) : Look {
    override val key: String get() = KEY + entry.id
    /** This answer; the same test may have another later. */
    internal val answer: String get() = "${entry.id}@${entry.updatedAt}"

    internal companion object {
        const val KEY = "test:"
    }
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
    /** What the rules read; the notebook keeps its digest with what is applied. */
    val facts: SessionFacts = SessionFacts(run, events, strip),
    /** Suggestions of this session already in the game: the rule and its notebook entry. */
    val applied: Map<SessionAdvice.Rule, String> = emptyMap(),
    /** A change is being tested in the game: no other until it is decided. */
    val testing: Boolean = false,
) : Look {
    override val key: String get() = run.runId

    /** The same session with [advice] to show instead. */
    internal fun with(advice: List<Finding>, before: Map<String, String?> = this.before, testing: Boolean = this.testing) =
        SessionReview(run, titleId, name, advice, strip, events, before, facts, applied, testing)

    /** Whether [f] would be tested when applied, not just kept. */
    internal fun tests(f: Finding): Boolean = SessionCompare.canTest(f.rule.id, SessionCompare.base(facts).first(), BuildConfig.VERSION_NAME)
}

/** What the sheet remembers between two looks; the app's is [SessionAdvicePrefs]. */
internal interface ReviewMemory {
    val mode: SessionAdvice.Mode
    val quiet: Boolean
    /** The newest run already dealt with: a session is offered once. */
    var reviewed: String?
    /** The last answer of a test of the game the player closed without deciding ([TrialReview.answer]): its page has it. */
    fun answered(titleId: String): String?
    fun answered(titleId: String, answer: String)
    val muted: Set<String>
    fun lastPerformanceShown(titleId: String): Long
    fun performanceShown(titleId: String, at: Long)
}

/** A game's notebook and which of its entries can still be undone. */
/** [stays]: [GameHelpStore.Standing.stays]. */
internal class HelpShelf(val help: GameHelp, val undoable: Set<String> = emptySet(), val stays: Set<String> = emptySet()) {
    constructor(help: GameHelp, now: GameHelpStore.Standing) : this(help, now.undoable, now.stays)

    /** The entries made from [runId] that the game still holds, oldest first; one whose undo is not finished is still there. */
    fun appliedFrom(runId: String): List<HelpEntry> =
        help.entries.filter { it.base.firstOrNull()?.runId == runId && (it.id in undoable && it.state in IN_THE_GAME || it.state == State.UNDOING) }

    private companion object {
        val IN_THE_GAME = setOf(State.WAITING, State.READY, State.KEPT)
    }
}

/** What looking for a session reads: files and the game's settings. Off the main thread. */
internal interface ReviewSources {
    /** The installed version, as [SessionRun.buildVersion] has it. */
    val build: String
    /** The runs, newest first, after closing the ones a dead process left open. */
    fun runs(): List<SessionRun>
    fun facts(run: SessionRun, runs: List<SessionRun>): SessionFacts
    /** The title ID and the name of the game at [path]. */
    suspend fun game(titleId: String?, path: String): Pair<String?, String?>
    /** The game's notebook, with what a dead process left half done settled. */
    fun shelf(titleId: String): HelpShelf
    /**
     * The rules over [facts], with [asBefore] in place of the game's own values (null: it had none),
     * whatever was tried before of what is [inForce] now.
     */
    fun advise(facts: SessionFacts, titleId: String, asBefore: Map<String, String?>, inForce: List<HelpEntry>): List<Finding>
    /** The values the game's next session would read. */
    fun current(titleId: String, keys: Set<String>): Map<String, String?>
    /** Judges the tests in progress by [runs]. */
    fun follow(runs: List<SessionRun>)
    /** The games with a test: [GameHelpStore.testing]. */
    fun testing(): List<Pair<String, HelpEntry>>
}

/** :emu may still be on its way out when the app comes back: waited for this long, never killed. */
private const val EXIT_TRIES = 6
private const val EXIT_PAUSE_MS = 500L

/** The runs once the one that just ended is closed, or null when it still is not. */
private suspend fun closedRuns(sources: ReviewSources, pause: suspend () -> Unit): List<SessionRun>? {
    var runs = sources.runs()
    var tries = EXIT_TRIES
    // An open newest run is the session that just ended: an older one is not offered in its place.
    while (runs.firstOrNull()?.state?.final == false) {
        if (tries-- == 0) return null
        pause()
        runs = sources.runs()
    }
    return runs
}

/** What to show on a return to the app: the answer of a test first, else the session ([lookForReview]). */
internal suspend fun lookBack(
    sources: ReviewSources,
    memory: ReviewMemory,
    keep: String? = null,
    now: Long = System.currentTimeMillis(),
    pause: suspend () -> Unit = { delay(EXIT_PAUSE_MS) },
): Look? {
    if (keep != null && !keep.startsWith(TrialReview.KEY)) return lookForReview(sources, memory, keep, now, pause)
    if (memory.quiet || memory.mode == SessionAdvice.Mode.NEVER) return null
    val runs = closedRuns(sources, pause) ?: return null
    sources.follow(runs)
    val ready = sources.testing().filter { (title, e) -> e.state == State.READY && SessionAdvice.gameKey(title) !in memory.muted }
        // What was just played first, then the newest answer.
        .sortedByDescending { (_, e) -> if (runs.isNotEmpty() && e.result?.runId == runs.first().runId) Long.MAX_VALUE else e.updatedAt }
        .map { (title, e) -> TrialReview(title, title, e) }
    val answer = if (keep != null) ready.firstOrNull { it.key == keep } else ready.firstOrNull { it.answer != memory.answered(it.titleId) }
    if (answer == null) return if (keep != null) null else lookForReview(sources, memory, null, now, pause)
    // The session that answered has nothing more to say: not two sheets for it. A later one has.
    runs.firstOrNull()?.takeIf { it.runId == answer.entry.result?.runId }?.let { memory.reviewed = it.runId }
    val path = runs.firstOrNull { titleIdOf(it.titleId) == answer.titleId }?.gamePath.orEmpty()
    val name = sources.game(answer.titleId, path).second ?: path.substringAfterLast('/').substringBeforeLast('.').ifEmpty { answer.titleId }
    // A driver removed since cannot be put back.
    return TrialReview(answer.titleId, name, answer.entry, answer.entry.id in sources.shelf(answer.titleId).undoable)
}

/**
 * The session to show a sheet for, or null. Nothing is marked as seen here when there is something
 * to show ([markSeen] does, once the player closes or decides); deciding not to show marks it at once.
 * [keep]: the run a sheet was showing when the screen was recreated, which comes back as it was.
 */
internal suspend fun lookForReview(
    sources: ReviewSources,
    memory: ReviewMemory,
    keep: String? = null,
    now: Long = System.currentTimeMillis(),
    pause: suspend () -> Unit = { delay(EXIT_PAUSE_MS) },
): SessionReview? {
    if (memory.quiet) return null
    val mode = memory.mode
    if (mode == SessionAdvice.Mode.NEVER) return null
    val runs = (if (keep != null) sources.runs() else closedRuns(sources, pause)) ?: return null
    val run = (if (keep != null) runs.firstOrNull { it.runId == keep }
        else runs.firstOrNull()?.takeIf { it.runId != memory.reviewed }) ?: return null
    fun nothing(): SessionReview? {
        memory.reviewed = run.runId
        return null
    }
    // A session from before an update: its game's page still has it.
    if (keep == null && run.buildVersion != sources.build) return nothing()
    var facts = sources.facts(run, runs)
    if (keep == null && !SessionAdvice.worthALook(facts)) return nothing()
    val (title, name) = sources.game(run.titleId, run.gamePath)
    val titleId = titleIdOf(run.titleId ?: title) ?: return nothing()
    // The earlier sessions of the title, for a run that died before naming it.
    if (run.titleId == null) facts = sources.facts(run.copy(titleId = titleId), runs)
    val found = found(sources, facts, titleId)
    // One test at a time: until it answers, only what stopped the game is worth interrupting for.
    // The sheet the test was started from comes back whole.
    val from = keep != null && found.mine.any { it.state == State.WAITING || it.state == State.READY }
    val findings = if (found.testing && !from) found.findings.filter { it.rule.error } else found.findings
    // A sheet coming back was already within its once a day.
    val shown = SessionAdvice.shown(findings, titleId, mode, memory.muted,
        if (keep == null) memory.lastPerformanceShown(titleId) else 0L, now)
    if (shown.isEmpty() || keep == null && !opensByItself(shown)) return nothing()
    return reviewOf(sources, facts, titleId, name ?: run.gamePath.substringAfterLast('/').substringBeforeLast('.'), shown, found.mine, found.testing)
}

/** The player closed the sheet or decided: the session is not offered again. */
internal fun markSeen(memory: ReviewMemory, review: SessionReview, now: Long = System.currentTimeMillis()) {
    memory.reviewed = review.run.runId
    if (review.advice.any { !it.rule.error && it.values.isNotEmpty() }) memory.performanceShown(review.titleId, now)
}

/** A performance finding with nothing to change does not bring the sheet up; the game's page shows it. */
internal fun opensByItself(shown: List<Finding>): Boolean = shown.any { it.rule.error || it.values.isNotEmpty() }

/** What the rules say of the session [run] for its game's page: no mute and no daily limit applies. */
internal fun reviewFor(sources: ReviewSources, run: SessionRun, runs: List<SessionRun>, titleId: String, name: String): SessionReview {
    val facts = sources.facts(if (run.titleId == null) run.copy(titleId = titleId) else run, runs)
    val found = found(sources, facts, titleId)
    return reviewOf(sources, facts, titleId, name, found.findings, found.mine, found.testing)
}

/** [review] after a write to its game: what the rules say now, by the session's own facts. */
internal fun reviewAgain(sources: ReviewSources, review: SessionReview): SessionReview {
    val found = found(sources, review.facts, review.titleId)
    return reviewOf(sources, review.facts, review.titleId, review.name, found.findings, found.mine, found.testing)
}

/**
 * [shown] once the rules were asked again ([now]): what they no longer say goes, and what they say
 * otherwise is said so. What was applied or undone here ([touched]) stays as it is, with its
 * button, and nothing else about the same settings beside it.
 */
internal fun refreshed(shown: SessionReview, now: SessionReview, touched: Set<SessionAdvice.Rule>): SessionReview {
    val stays = shown.advice.filter { it.rule in touched }.flatMap { it.values.keys }.toSet()
    val advice = shown.advice.mapNotNull { f ->
        if (f.rule in touched) f else now.advice.firstOrNull { it.rule == f.rule && it.values.keys.none(stays::contains) }
    }
    return shown.with(advice, now.before + shown.before.filterKeys { it in stays }, now.testing)
}

internal fun titleIdOf(raw: String?): String? = raw?.uppercase()?.takeIf { it.matches(Regex("[0-9A-F]{8}")) && it != "00000000" }

internal fun ruleOf(id: String): SessionAdvice.Rule? = SessionAdvice.Rule.entries.firstOrNull { it.id == id }

private class Found(val findings: List<Finding>, val mine: List<HelpEntry>, val testing: Boolean)

/** The rules see the game as it was before what was applied from this very session, so it says it again. */
private fun found(sources: ReviewSources, facts: SessionFacts, titleId: String): Found {
    val shelf = runCatching { sources.shelf(titleId) }.getOrNull()
    val mine = shelf?.appliedFrom(facts.run.runId).orEmpty()
    val asBefore = buildMap<String, String?> { for (e in mine.asReversed()) for ((key, c) in e.change) put(key, c.before) }
    val said = sources.advise(facts, titleId, asBefore, mine)
    // One the rules no longer say keeps its Undo, after what they do say and with nothing claimed of it.
    val lost = mine.mapNotNull { e ->
        ruleOf(e.rule)?.takeIf { rule -> said.none { it.rule == rule } }
            ?.let { Finding(it, Certainty.POSSIBLE, emptyList(), values = e.change.mapValues { c -> c.value.wrote }) }
    }
    return Found(said + lost, mine, testing = shelf?.help?.active != null)
}

private fun reviewOf(sources: ReviewSources, facts: SessionFacts, titleId: String, name: String, findings: List<Finding>,
                     mine: List<HelpEntry>, testing: Boolean): SessionReview {
    val keys = findings.flatMap { it.values.keys }.toSet()
    val before = runCatching { sources.current(titleId, keys) }.getOrDefault(emptyMap()).toMutableMap()
    for (e in mine.asReversed()) for ((key, c) in e.change) if (key in keys) before[key] = c.before ?: c.globalBefore
    val applied = mine.mapNotNull { e -> ruleOf(e.rule)?.let { it to e.id } }.toMap()
    return SessionReview(facts.run, titleId, name, findings, facts.strip, facts.events, before, facts, applied, testing)
}

/**
 * The game as the rules need it. [own]: its own values; [inherited]: the global one of a setting;
 * [asBefore]: values to see in place of the game's own (null: it had none). What the boot guard
 * does next depends on what the game holds now, not on those. What is [inForce] was applied again
 * after whatever came of it before.
 */
internal fun gameOf(
    own: Map<String, String>,
    inherited: (String) -> String?,
    guard: ProfileBootGuard.GameGuardRecord?,
    tried: List<Tried>,
    profile: AppliedProfile?,
    asBefore: Map<String, String?> = emptyMap(),
    inForce: List<HelpEntry> = emptyList(),
): SessionAdvice.Game {
    val mine = own.toMutableMap()
    asBefore.forEach { (key, value) -> if (value == null) mine.remove(key) else mine[key] = value }
    val profileUndo = profile
        ?.let { SettingsProfiles.restorePlan(it, mine, SettingsSchema.allSettings.associate { s -> s.key to inherited(s.key) }).writes }
        .orEmpty()
    return SessionAdvice.Game(
        own = mine.keys,
        saved = { key -> mine[key] ?: inherited(key) ?: SettingsSchema.byKey[key]?.let(::defaultRaw) },
        guard = ProfileBootGuard.nextLaunch(guard, own),
        tried = tried.filter { t -> inForce.none { it.rule == t.rule && SessionAdvice.wrote(it.change.mapValues { c -> c.value.wrote }) == t.wrote } },
        profileUndo = profileUndo,
    )
}

private fun defaultRaw(s: Setting): String = when (s) {
    is Setting.Bool -> ConfigValueShape.bool(s.default)
    is Setting.IntRange -> s.default.toString()
    is Setting.ListChoice -> s.default
    is Setting.Text -> s.default
    is Setting.Action -> s.default
}

/** Where a suggestion is written and taken back: the game's notebook ([GameHelpStore]). Off the main thread. */
interface AdviceNotebook {
    fun apply(finding: Finding): Applied
    /** The entry as it is left; null when nothing of ours is left to undo. */
    fun undo(entryId: String): HelpEntry?
    /** The notebook, for the report. */
    fun history(): GameHelp?
    /** What the rules say after a write; null when they are not asked. */
    fun again(): SessionReview? = null
}

/** [facts]: the session that gave the suggestions, kept with each change. */
internal class StoredNotebook(private val store: () -> GameHelpStore, private val titleId: String, private val facts: SessionFacts,
                              private val ask: () -> SessionReview? = { null }) : AdviceNotebook {
    override fun apply(finding: Finding): Applied =
        if (finding.values.isEmpty()) Applied.Not(NotApplied.ALREADY)
        // With nothing to compare a later session with, it is kept at once, with its Undo in the history.
        else SessionCompare.base(facts).let { base ->
            store().apply(titleId, finding.rule.id, finding.values, base, trial = SessionCompare.canTest(finding.rule.id, base.first(), BuildConfig.VERSION_NAME))
        }

    override fun undo(entryId: String): HelpEntry? = store().undo(titleId, entryId)

    override fun history(): GameHelp = store().help(titleId)

    override fun again(): SessionReview? = ask()
}

/** Looking for a session to review on this phone. */
object SessionReviews {
    /** The answer of a test, or the newest finished session if it is new, worth a look and has something left to say. */
    suspend fun look(context: Context, gameName: suspend (titleId: String?, path: String) -> Pair<String?, String?>,
                     keep: String? = null): Look? =
        lookBack(DeviceSources(context.applicationContext, gameName), SessionAdvicePrefs.memory(context), keep)

    fun seen(context: Context, review: SessionReview) = markSeen(SessionAdvicePrefs.memory(context), review)

    fun seen(context: Context, review: TrialReview) { SessionAdvicePrefs.memory(context).answered(review.titleId, review.answer) }

    fun notebook(context: Context, review: SessionReview): AdviceNotebook {
        val app = context.applicationContext
        return StoredNotebook({ GameHelps.store(app) }, review.titleId, review.facts) { reviewAgain(DeviceSources(app), review) }
    }

    /** Finishes what a dead process left half done and judges the tests, in any game; true when something changed. Off the main thread. */
    fun settle(context: Context): Boolean {
        val sources = DeviceSources(context.applicationContext)
        val settled = GameHelps.store(context.applicationContext).reconcileOpen()
        return sources.watch().followAll(sources::runs) || settled
    }
}

/** The app's own files. */
internal class DeviceSources(
    private val context: Context,
    private val gameName: suspend (titleId: String?, path: String) -> Pair<String?, String?> = { id, _ -> id to null },
) : ReviewSources {
    override val build: String get() = BuildConfig.VERSION_NAME

    override fun runs(): List<SessionRun> {
        val store = SessionRuns.store()
        // A game process that just died may have left its run open: close it first (as the
        // app does when it comes back), so its own session is the one looked at.
        runCatching { store.reconcile(SessionRuns.fates(context)) }
        return store.runs()
    }

    override fun facts(run: SessionRun, runs: List<SessionRun>): SessionFacts {
        val store = SessionRuns.store()
        return SessionFacts.of(run, runs, store::events, store::strip, SessionRuns.tellsMemoryKills())
    }

    override suspend fun game(titleId: String?, path: String): Pair<String?, String?> = gameName(titleId, path)

    fun watch() = TrialWatch(GameHelps.store(context), ::facts)

    override fun follow(runs: List<SessionRun>) { watch().followAll { runs } }

    override fun testing(): List<Pair<String, HelpEntry>> = GameHelps.store(context).testing()

    override fun shelf(titleId: String): HelpShelf {
        // The game's page may have edits not saved yet: the rules see the game as the player does.
        // One that cannot be saved now stays in its editor; the history is there to see all the same.
        runCatching { OpenGameEditors.save(titleId) }
        val store = GameHelps.store(context)
        if (store.help(titleId).active?.state == State.WAITING) runCatching { watch().follow(titleId, runs()) }
        val help = store.reconcile(titleId)
        return HelpShelf(help, store.standing(titleId))
    }

    override fun advise(facts: SessionFacts, titleId: String, asBefore: Map<String, String?>, inForce: List<HelpEntry>): List<Finding> =
        withConfigs(titleId) { game, global ->
            val own = SettingsSchema.allSettings.mapNotNull { s -> read(game, s.key)?.let { s.key to it } }.toMap()
            val data = Application.get_internal_data_dir()
            SessionAdvice.of(facts, gameOf(
                own = own,
                inherited = { key -> read(global, key) },
                guard = runCatching { ProfileBootGuard(java.io.File(data, ProfileBootGuard.FILE_NAME)).recordFor(titleId) }.getOrNull(),
                tried = runCatching { GameHelps.store(context).help(titleId).tried }.getOrDefault(emptyList()),
                profile = runCatching { appliedProfile(titleId) }.getOrNull(),
                asBefore = asBefore,
                inForce = inForce,
            ))
        }

    override fun current(titleId: String, keys: Set<String>): Map<String, String?> = withConfigs(titleId) { game, global ->
        keys.associateWith { key -> read(game, key) ?: read(global, key) ?: SettingsSchema.byKey[key]?.let(::defaultRaw) }
    }

    private fun appliedProfile(titleId: String): AppliedProfile? {
        val records = java.io.File(Application.get_internal_data_dir(), "settings-profiles-applied")
        // Only the record of what was applied is read: no profile is loaded.
        return SettingsProfileStore(bundled = { null }, localDir = records, recordsDir = records).applied(titleId)
    }

    private fun <T> withConfigs(titleId: String, use: (game: ConfigHandle, global: ConfigHandle?) -> T): T {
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
}

/** What a write came to, in the shown language; [settings] fill the text with their names. */
internal class Said(@StringRes val text: Int, val settings: List<String> = emptyList(), val minutes: Int? = null)

/** What a test still waits for. */
internal fun waitingSaid(entry: HelpEntry): Said {
    val left = SessionCompare.leftMs(entry) ?: return Said(R.string.adv_testing_open)
    return Said(if (SessionCompare.aboutClosing(entry.rule)) R.string.adv_testing_left else R.string.adv_testing_now,
        minutes = ((left + 59_999) / 60_000).toInt().coerceAtLeast(1))
}

@StringRes
internal fun notAppliedText(why: NotApplied): Int = when (why) {
    NotApplied.BUSY -> R.string.adv_unfinished
    NotApplied.TESTING -> R.string.adv_test_busy
    NotApplied.ALREADY -> R.string.adv_already
    NotApplied.CHANGED -> R.string.adv_not_applied
    NotApplied.NEWER -> R.string.adv_newer
    NotApplied.FAILED -> R.string.adv_save_failed
}

/** The setting may have been changed by hand behind the answer: then there was nothing left to decide. */
internal fun decidedSaid(choice: TrialEvent, left: HelpEntry?): Said? =
    if (left?.state == (if (choice == TrialEvent.Keep) State.KEPT else State.WAITING)) null else Said(R.string.adv_test_over)

/** What there is to say after an undo left [entry] so; null when all went back. */
internal fun undoneSaid(entry: HelpEntry?): Said? = when {
    entry == null -> Said(R.string.adv_undo_nothing)
    entry.state == State.UNDOING -> Said(R.string.adv_undo_later)
    entry.kept.isNotEmpty() -> Said(R.string.adv_undone_yours, entry.kept)
    entry.toGlobal.isNotEmpty() -> Said(R.string.adv_undone_global)
    else -> null
}

/** What a line of the history says of its change. */
internal enum class HelpLabel(@StringRes val text: Int) {
    KEPT(R.string.adv_h_kept),
    UNDONE(R.string.adv_h_undone),
    /** The player put back what the app had taken out. */
    PUT_BACK(R.string.adv_h_restored),
    BY_APP(R.string.adv_h_auto),
    /** Kept, and the game holds something else since. */
    CHANGED(R.string.adv_h_changed),
    UNSETTLED(R.string.adv_h_unclear),
    PENDING(R.string.adv_h_pending),
    TESTING(R.string.adv_h_testing),
    /** The test has an answer; the player decides. */
    ANSWERED(R.string.adv_h_answered),
}

internal class HelpRow(val entry: HelpEntry, val label: HelpLabel, val canUndo: Boolean)

/** [inEffect]: what self-help has in the game now; [history]: the rest. Both newest first. */
internal class HelpRows(val inEffect: List<HelpRow>, val history: List<HelpRow>)

internal fun helpRows(help: GameHelp, undoable: Set<String>, stays: Set<String> = emptySet()): HelpRows {
    val rows = help.entries.asReversed().map { entry ->
        val canUndo = entry.id in undoable
        val label = when (entry.state) {
            State.KEPT -> if (canUndo || entry.id in stays) HelpLabel.KEPT else HelpLabel.CHANGED
            State.UNDONE -> if (entry.source == Source.GUARD) HelpLabel.PUT_BACK else HelpLabel.UNDONE
            State.CLOSED -> when {
                Why.AUTO_REVERTED in entry.why -> HelpLabel.BY_APP
                Why.CHANGED_BY_HAND in entry.why -> HelpLabel.CHANGED
                else -> HelpLabel.UNSETTLED
            }
            State.WAITING -> HelpLabel.TESTING
            State.READY -> HelpLabel.ANSWERED
            State.APPLYING, State.UNDOING -> HelpLabel.PENDING
        }
        HelpRow(entry, label, canUndo)
    }
    val (inEffect, history) = rows.partition { it.label == HelpLabel.KEPT || it.label == HelpLabel.TESTING || it.label == HelpLabel.ANSWERED }
    return HelpRows(inEffect, history)
}

internal const val HISTORY_SHOWN = 5
