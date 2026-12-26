package xendroid.compose.ui.advice

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xendroid.compose.R
import xendroid.compose.compatibility.AppliedProfile
import xendroid.compose.compatibility.ProfileSource
import xendroid.compose.driver.DriverIdentity
import xendroid.compose.settings.FileGameValues
import xendroid.compose.settings.ProfileBootGuard
import xendroid.compose.sessions.Applied
import xendroid.compose.sessions.Certainty
import xendroid.compose.sessions.Change
import xendroid.compose.sessions.Evidence
import xendroid.compose.sessions.Finding
import xendroid.compose.sessions.GameHelp
import xendroid.compose.sessions.GameHelpStore
import xendroid.compose.sessions.HelpEntry
import xendroid.compose.sessions.NotApplied
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionFacts
import xendroid.compose.sessions.SessionRun
import xendroid.compose.sessions.Source
import xendroid.compose.sessions.State
import xendroid.compose.sessions.Tried
import xendroid.compose.sessions.Verdict
import xendroid.compose.sessions.Why

/** Looking for a session, marking it seen, and writing through the notebook; files stand for the phone. */
class SessionReviewsTest {
    @get:Rule val folder = TemporaryFolder()

    private val title = "4D5307E6"
    private val driver = "/data/drivers/turnip/libvulkan_freedreno.so"
    private val lostReason = "GPU device lost (VK_ERROR_DEVICE_LOST, exit 86)"

    private fun run(id: String = "r1", state: RunState = RunState.FAILED, reason: String = lostReason, started: Long = 0) = SessionRun(
        runId = id, state = state, launchSource = "library", gamePath = "/games/halo.iso", buildVersion = "v", pid = 1,
        startedAt = started, titleId = title, runningAt = started + 1_000, lastSeenAt = started + 600_000,
        endedAt = started + 600_000, endReason = reason, driver = DriverIdentity("0x5143", "0x1", "25", "1.3", loader = "custom", driverName = "Turnip", driverInfo = "25", uuid = "u"),
    )

    private class Memory : ReviewMemory {
        override var mode = SessionAdvice.Mode.ALWAYS
        override var quiet = false
        override var reviewed: String? = null
        override val muted = mutableSetOf<String>()
        val shownAt = mutableMapOf<String, Long>()
        override fun lastPerformanceShown(titleId: String) = shownAt[titleId] ?: 0L
        override fun performanceShown(titleId: String, at: Long) { shownAt[titleId] = at }
    }

    private val settings by lazy { FileGameValues(folder.newFolder("config")) }
    private val root by lazy { folder.newFolder("help") }
    private fun notebooks() = GameHelpStore(root, settings, "Xiaomi|SM8735")

    /** The real rules over the real notebook; the game's values are a file. */
    private inner class Phone(var history: List<SessionRun>, var fixed: List<Finding>? = null) : ReviewSources {
        var looks = 0
        var onRuns: () -> Unit = {}
        override fun runs(): List<SessionRun> { looks++; onRuns(); return history }
        override fun facts(run: SessionRun, runs: List<SessionRun>) = SessionFacts(run)
        override suspend fun game(titleId: String?, path: String) = titleId to "Halo 3"
        override fun shelf(titleId: String): HelpShelf = notebooks().let { HelpShelf(it.reconcile(titleId), it.undoable(titleId)) }
        override fun advise(facts: SessionFacts, titleId: String, asBefore: Map<String, String?>): List<Finding> =
            fixed ?: SessionAdvice.of(facts, gameOf(settings.all(titleId), { null }, null, notebooks().help(titleId).tried, null, asBefore))
        override fun current(titleId: String, keys: Set<String>): Map<String, String?> = settings.read(titleId, keys)
    }

    private val buffer = Finding(SessionAdvice.Rule.AUDIO_BUFFER, Certainty.LIKELY, listOf(Evidence("adv_r_audio", listOf("2.1"))),
        values = mapOf(SessionAdvice.AUDIO_BURSTS to "6"))
    private val explains = Finding(SessionAdvice.Rule.PIPELINES, Certainty.LIKELY, listOf(Evidence("adv_r_pipelines_next")))
    private val crashed = Finding(SessionAdvice.Rule.CRASH, Certainty.PROVEN, listOf(Evidence("adv_r_crash_app")))

    private fun look(phone: Phone, memory: Memory, keep: String? = null, now: Long = 1_000_000_000, pause: () -> Unit = {}) =
        runBlocking { lookForReview(phone, memory, keep, now) { pause() } }

    // ---- S10, R16 ----

    @Test fun aSessionIsSeenOnlyOnceShown() {
        val phone = Phone(listOf(run()), listOf(buffer))
        val memory = Memory()
        val first = look(phone, memory)!!
        assertNull("looked at, not yet seen", memory.reviewed)
        assertTrue(memory.shownAt.isEmpty())
        // The screen was lost before the player did anything: it comes back.
        assertNotNull(look(phone, memory))
        markSeen(memory, first, now = 5_000)
        assertEquals("r1", memory.reviewed)
        assertEquals(5_000L, memory.shownAt[title])
        assertNull(look(phone, memory))
    }

    @Test fun errorsDoNotSpendTheDaysPerformanceSheet() {
        val memory = Memory()
        markSeen(memory, look(Phone(listOf(run()), listOf(crashed)), memory)!!, now = 5_000)
        assertTrue(memory.shownAt.isEmpty())
    }

    @Test fun decidingNotToShowMarksItAtOnce() {
        // Nothing to say; a session not worth a look; a game muted.
        val quietRun = run("short", RunState.ENDED, "user exit").copy(lastSeenAt = 2_000, endedAt = 2_000)
        for (phone in listOf(Phone(listOf(run()), emptyList()), Phone(listOf(quietRun), listOf(buffer)))) {
            val memory = Memory()
            assertNull(look(phone, memory))
            assertEquals(phone.history.first().runId, memory.reviewed)
        }
        val muted = Memory().also { it.muted += SessionAdvice.gameKey(title) }
        assertNull(look(Phone(listOf(run()), listOf(buffer)), muted))
        assertEquals("r1", muted.reviewed)
    }

    @Test fun quietAndNeverLeaveTheSessionUnseen() {
        for (memory in listOf(Memory().also { it.quiet = true }, Memory().also { it.mode = SessionAdvice.Mode.NEVER })) {
            assertNull(look(Phone(listOf(run()), listOf(buffer)), memory))
            assertNull(memory.reviewed)
        }
    }

    @Test fun aPerformanceFindingWithNothingToChangeStaysForTheGamesPage() {
        assertFalse(opensByItself(listOf(explains)))
        assertTrue(opensByItself(listOf(crashed)))
        assertTrue(opensByItself(listOf(explains, buffer)))
        val phone = Phone(listOf(run()), listOf(explains))
        val memory = Memory()
        assertNull(look(phone, memory))
        assertEquals("r1", memory.reviewed)
        assertEquals(listOf(explains), reviewFor(phone, run(), phone.history, title, "Halo 3").advice)
    }

    @Test fun theGamesPageIgnoresMutesAndTheDay() {
        val phone = Phone(listOf(run()), listOf(buffer))
        val memory = Memory().also { it.muted += SessionAdvice.gameKey(title); it.reviewed = "r1" }
        assertNull(look(phone, memory))
        assertEquals(listOf(buffer), reviewFor(phone, run(), phone.history, title, "Halo 3").advice)
    }

    // ---- a recreated screen ----

    @Test fun aRecreatedScreenGetsItsSheetBackAfterTheDecision() {
        val phone = Phone(listOf(run()), listOf(buffer))
        val memory = Memory()
        val shown = look(phone, memory)!!
        markSeen(memory, shown, now = 1_000_000_000)
        val again = look(phone, memory, keep = "r1", now = 1_000_000_500)!!
        assertEquals(listOf(buffer), again.advice)
        assertNull("a run that is gone brings nothing", look(phone, memory, keep = "nope"))
    }

    // ---- R8 ----

    @Test fun theOpenNewestRunIsWaitedForAndNoOlderOneIsOffered() {
        val old = run("old", started = 0)
        val open = run("new", RunState.RUNNING, "", started = 10_000).copy(endReason = null, endedAt = null)
        val phone = Phone(listOf(open, old), listOf(crashed))
        var waited = 0
        val closed = look(phone, Memory(), pause = { if (++waited == 2) phone.history = listOf(run("new", started = 10_000), old) })!!
        assertEquals("new", closed.run.runId)
        assertEquals(2, waited)

        val stuck = Phone(listOf(open, old), listOf(crashed))
        val memory = Memory()
        var pauses = 0
        assertNull(look(stuck, memory, pause = { pauses++ }))
        assertNull("nothing marked while the game may still be running", memory.reviewed)
        assertEquals(6, pauses)
    }

    // ---- the notebook ----

    private fun notebook(review: SessionReview) = StoredNotebook(::notebooks, review.titleId, review.facts)

    @Test fun applyingAndUndoingGoThroughTheNotebookAndSurviveTheScreen() {
        settings.set(title, mapOf(SessionAdvice.DRIVER to driver))
        val phone = Phone(listOf(run()))
        val memory = Memory()
        val review = look(phone, memory)!!
        assertEquals(SessionAdvice.Rule.SYSTEM_DRIVER, review.advice.single().rule)
        val done = notebook(review).apply(review.advice.single()) as Applied.Done
        assertEquals(State.KEPT, done.entry.state)
        assertEquals("r1", done.entry.base.single().runId)
        assertEquals("", settings.all(title)[SessionAdvice.DRIVER])
        markSeen(memory, review, now = 1)

        // Recreated: the same suggestion, as applied, "from" what was there before it.
        val again = look(phone, memory, keep = "r1")!!
        assertEquals(mapOf(SessionAdvice.Rule.SYSTEM_DRIVER to done.entry.id), again.applied)
        assertEquals(SessionAdvice.Rule.SYSTEM_DRIVER, again.advice.single().rule)
        assertEquals(driver, again.before[SessionAdvice.DRIVER])

        assertEquals(State.UNDONE, notebook(again).undo(done.entry.id)!!.state)
        assertEquals(driver, settings.all(title)[SessionAdvice.DRIVER])
        assertTrue(look(phone, memory, keep = "r1")!!.applied.isEmpty())
    }

    @Test fun anAppliedSuggestionTheRulesNoLongerSayKeepsItsUndo() {
        settings.set(title, mapOf(SessionAdvice.AUDIO_BURSTS to "4"))
        val phone = Phone(listOf(run()), listOf(buffer))
        val review = look(phone, Memory())!!
        val done = notebook(review).apply(buffer) as Applied.Done
        phone.fixed = emptyList()
        val again = reviewFor(phone, run(), phone.history, title, "Halo 3")
        assertEquals(mapOf(SessionAdvice.Rule.AUDIO_BUFFER to done.entry.id), again.applied)
        assertEquals(mapOf<String, String?>(SessionAdvice.AUDIO_BURSTS to "6"), again.advice.single().values)
    }

    @Test fun aSuggestionWithNothingToWriteAppliesNothing() {
        val review = look(Phone(listOf(run()), listOf(crashed)), Memory())!!
        assertEquals(Applied.Not(NotApplied.ALREADY), notebook(review).apply(crashed))
        assertTrue(notebooks().help(title).entries.isEmpty())
    }

    // ---- what the rules are given ----

    private val facts get() = SessionFacts(run())
    private fun offered(game: SessionAdvice.Game) = SessionAdvice.of(facts, game).map { it.rule }
    private val own = mapOf(SessionAdvice.DRIVER to driver)

    @Test fun whatWasTriedReachesTheRules() {
        assertEquals(listOf(SessionAdvice.Rule.SYSTEM_DRIVER), offered(gameOf(own, { null }, null, emptyList(), null)))
        val failed = Tried("system-driver", SessionAdvice.wrote(mapOf(SessionAdvice.DRIVER to "")), Verdict.WORSE, build = "v")
        assertTrue(offered(gameOf(own, { null }, null, listOf(failed), null)).isEmpty())
    }

    @Test fun theRecommendedProfileToUndoReachesTheRules() {
        val profile = AppliedProfile(titleId = title, profileId = "p", profileName = "P", source = ProfileSource.BUNDLED, appliedAt = 0,
            written = mapOf(SessionAdvice.FPS_LIMIT to "30"), previous = mapOf(SessionAdvice.FPS_LIMIT to null))
        val values = mapOf(SessionAdvice.FPS_LIMIT to "30")
        assertEquals(mapOf<String, String?>(SessionAdvice.FPS_LIMIT to null), gameOf(values, { null }, null, emptyList(), profile).profileUndo)
        // Changed by the player since: theirs.
        assertTrue(gameOf(mapOf(SessionAdvice.FPS_LIMIT to "45"), { null }, null, emptyList(), profile).profileUndo.isEmpty())
        assertTrue(gameOf(values, { null }, null, emptyList(), null).profileUndo.isEmpty())
    }

    @Test fun theValuesAreTheGamesThenTheGlobalThenTheDefault() {
        val game = gameOf(mapOf(SessionAdvice.FPS_LIMIT to "30"), { if (it == SessionAdvice.AUDIO_BURSTS) "7" else null }, null,
            emptyList(), null, asBefore = mapOf(SessionAdvice.FPS_LIMIT to null, SessionAdvice.SCALE_X to "3"))
        assertEquals(setOf(SessionAdvice.SCALE_X), game.own)
        assertEquals("3", game.saved(SessionAdvice.SCALE_X))
        assertEquals("7", game.saved(SessionAdvice.AUDIO_BURSTS))
        assertNotNull("the schema's default", game.saved(SessionAdvice.FPS_LIMIT))
        assertNull(game.saved("Nope|nothing"))
        assertEquals(SessionAdvice.Guard.IDLE, game.guard)
    }

    @Test fun theGuardsRecordReachesTheRules() {
        val record = ProfileBootGuard.GameGuardRecord(title, lastKnownGoodOverrides = own, hasLastKnownGood = true)
        assertEquals(SessionAdvice.Guard.OPENED_BEFORE, gameOf(own, { null }, record, emptyList(), null).guard)
    }

    // ---- the game's page ----

    private fun entry(id: String, state: State, source: Source = Source.RULE, why: List<Why> = emptyList()) = HelpEntry(
        id = id, rule = "audio-buffer", source = source, change = mapOf(SessionAdvice.AUDIO_BURSTS to Change("4", "6")),
        state = state, why = why, appliedAt = 0, updatedAt = 0)

    @Test fun theHistorySaysWhatCameOfEachChangeAndWhatCanBeUndone() {
        val help = GameHelp(titleId = title, device = "", entries = listOf(
            entry("undone", State.UNDONE), entry("restored", State.UNDONE, Source.GUARD),
            entry("app", State.CLOSED, Source.GUARD, listOf(Why.AUTO_REVERTED)),
            entry("hand", State.CLOSED, why = listOf(Why.CHANGED_BY_HAND)), entry("closed", State.CLOSED, why = listOf(Why.DEVICE)),
            entry("since", State.KEPT), entry("half", State.UNDOING), entry("now", State.KEPT),
        ))
        val rows = helpRows(help, setOf("now", "app"))
        assertEquals(listOf("now"), rows.inEffect.map { it.entry.id })
        assertTrue(rows.inEffect.single().canUndo)
        assertEquals(listOf("half" to HelpLabel.PENDING, "since" to HelpLabel.CHANGED, "closed" to HelpLabel.UNSETTLED,
            "hand" to HelpLabel.CHANGED, "app" to HelpLabel.BY_APP, "restored" to HelpLabel.PUT_BACK, "undone" to HelpLabel.UNDONE),
            rows.history.map { it.entry.id to it.label })
        assertEquals(listOf("app"), rows.history.filter { it.canUndo }.map { it.entry.id })
        assertTrue(helpRows(GameHelp(titleId = title, device = ""), emptySet()).let { it.inEffect.isEmpty() && it.history.isEmpty() })
    }

    @Test fun whatAWriteCameToIsSaid() {
        assertEquals(R.string.adv_unfinished, notAppliedText(NotApplied.BUSY))
        assertEquals(R.string.adv_already, notAppliedText(NotApplied.ALREADY))
        assertEquals(R.string.adv_not_applied, notAppliedText(NotApplied.CHANGED))
        assertEquals(R.string.adv_newer, notAppliedText(NotApplied.NEWER))
        assertEquals(R.string.adv_save_failed, notAppliedText(NotApplied.FAILED))
        assertEquals(R.string.adv_undo_nothing, undoneSaid(null)!!.text)
        assertEquals(R.string.adv_undo_later, undoneSaid(entry("a", State.UNDOING))!!.text)
        val kept = undoneSaid(entry("a", State.UNDONE).copy(kept = listOf(SessionAdvice.AUDIO_BURSTS)))!!
        assertEquals(R.string.adv_undone_yours, kept.text)
        assertEquals(listOf(SessionAdvice.AUDIO_BURSTS), kept.settings)
        assertEquals(R.string.adv_undone_global, undoneSaid(entry("a", State.UNDONE).copy(toGlobal = listOf(SessionAdvice.DRIVER)))!!.text)
        assertNull(undoneSaid(entry("a", State.UNDONE)))
    }
}
