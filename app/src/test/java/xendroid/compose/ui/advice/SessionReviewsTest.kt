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
import xendroid.compose.compatibility.LoadedProfile
import xendroid.compose.compatibility.ProfileSource
import xendroid.compose.compatibility.SettingsProfile
import xendroid.compose.compatibility.SettingsProfileStore
import xendroid.compose.compatibility.SettingsProfiles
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
import xendroid.compose.sessions.TrialEvent
import xendroid.compose.sessions.TrialWatch
import xendroid.compose.sessions.HelpTrial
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
        val answers = mutableMapOf<String, String>()
        override fun answered(titleId: String) = answers[titleId]
        override fun answered(titleId: String, answer: String) { answers[titleId] = answer }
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
        var record: ProfileBootGuard.GameGuardRecord? = null
        var profile: () -> AppliedProfile? = { null }
        override val build = "v"
        var onRuns: () -> Unit = {}
        override fun runs(): List<SessionRun> { looks++; onRuns(); return history }
        override fun facts(run: SessionRun, runs: List<SessionRun>) = SessionFacts(run)
        override suspend fun game(titleId: String?, path: String) = titleId to "Halo 3"
        override fun shelf(titleId: String): HelpShelf = notebooks().let { HelpShelf(it.reconcile(titleId), it.standing(titleId)) }
        override fun follow(runs: List<SessionRun>) { TrialWatch(notebooks(), ::facts).followAll { runs } }
        override fun testing() = notebooks().testing()
        override fun advise(facts: SessionFacts, titleId: String, asBefore: Map<String, String?>, inForce: List<HelpEntry>): List<Finding> =
            fixed ?: SessionAdvice.of(facts, gameOf(settings.all(titleId), { null }, record, notebooks().help(titleId).tried, profile(), asBefore, inForce))
        override fun current(titleId: String, keys: Set<String>): Map<String, String?> = settings.read(titleId, keys)
    }

    private val buffer = Finding(SessionAdvice.Rule.AUDIO_BUFFER, Certainty.LIKELY, listOf(Evidence("adv_r_audio", listOf("2.1"))),
        values = mapOf(SessionAdvice.AUDIO_BURSTS to "6"))
    private val explains = Finding(SessionAdvice.Rule.PIPELINES, Certainty.LIKELY, listOf(Evidence("adv_r_pipelines_next")))
    private val crashed = Finding(SessionAdvice.Rule.CRASH, Certainty.PROVEN, listOf(Evidence("adv_r_crash_app")))

    private fun look(phone: Phone, memory: Memory, keep: String? = null, now: Long = 1_000_000_000, pause: () -> Unit = {}) =
        runBlocking { lookForReview(phone, memory, keep, now) { pause() } }

    // ---- the answer of a test ----

    private val game1x = mapOf(SessionAdvice.SCALE_X to "1", SessionAdvice.SCALE_Y to "1")

    private fun back(phone: Phone, memory: Memory, keep: String? = null) = runBlocking { lookBack(phone, memory, keep, 1_000_000_000) {} }

    /** A test whose game did not open after the change, the latest session of the phone. */
    private fun answered(): Phone {
        settings.set(title, mapOf(SessionAdvice.SCALE_X to "2", SessionAdvice.SCALE_Y to "2"))
        notebooks().apply(title, "scale-1x", game1x, listOf(SessionFacts(run("base").copy(moduleHashes = listOf("A"), changedSettings = emptyList())).digest()), trial = true)
        val at = System.currentTimeMillis() + 60_000
        return Phone(listOf(run("after", RunState.FAILED, "native crash", at).copy(opened = false)), listOf(buffer))
    }

    @Test fun theAnswerOfATestComesBeforeTheSession() {
        val phone = answered()
        val memory = Memory()
        val shown = back(phone, memory) as TrialReview
        assertEquals(Verdict.NOT_OPEN to "Halo 3", shown.entry.verdict to shown.name)
        assertEquals("not two sheets for one session", "after", memory.reviewed)
        assertEquals("the screen was recreated", shown.key, back(phone, memory, shown.key)?.key)
        assertEquals("lost with its screen: it comes back", shown.key, back(phone, memory)?.key)
        memory.answered(shown.titleId, shown.answer)
        memory.answered("58410001", "another game's")
        assertNull("closed: the game's page has it", back(phone, memory))
        assertEquals(State.READY, notebooks().testing().single().second.state)
    }

    /** What was just played comes first, whichever file the phone lists first. */
    @Test fun theAnswerOfTheLastSessionComesBeforeAnOlderOne() {
        val phone = answered()
        val memory = Memory()
        for (other in listOf("00000001", "FFFFFFFE")) {
            settings.set(other, mapOf(SessionAdvice.SCALE_X to "2", SessionAdvice.SCALE_Y to "2"))
            val done = notebooks().apply(other, "scale-1x", game1x, listOf(SessionFacts(run("base").copy(moduleHashes = listOf("A"), changedSettings = emptyList())).digest()), trial = true)
            notebooks().update(other, (done as Applied.Done).entry.id) { it.copy(state = State.READY, verdict = Verdict.INCONCLUSIVE, updatedAt = Long.MAX_VALUE - 1) }
        }
        val shown = back(phone, memory) as TrialReview
        assertEquals(title to true, shown.titleId to shown.canUndo)
    }

    /** The driver it replaced was removed during the test. */
    @Test fun anUndoWithNothingToPutBackIsNotOffered() {
        settings.set(title, mapOf(SessionAdvice.DRIVER to "/turnip.so"))
        notebooks().apply(title, "reset-game", mapOf(SessionAdvice.DRIVER to null), listOf(SessionFacts(run("base").copy(opened = false)).digest()), trial = true)
        settings.gone = setOf("/turnip.so")
        val failed = run("after", RunState.FAILED, "native crash", System.currentTimeMillis() + 60_000).copy(opened = false)
        val shown = back(Phone(listOf(failed), listOf(crashed)), Memory()) as TrialReview
        assertEquals(Verdict.NOT_OPEN to false, shown.entry.verdict to shown.canUndo)
    }

    /** The session after the one that answered has something of its own to say. */
    @Test fun aLaterSessionIsStillLookedAt() {
        val phone = answered()
        val memory = Memory()
        back(phone, memory)
        val later = Phone(listOf(run("later", RunState.FAILED, "native crash", System.currentTimeMillis() + 120_000)) + phone.history, listOf(crashed))
        val fresh = Memory()
        val shown = back(later, fresh) as TrialReview
        assertNull(fresh.reviewed)
        fresh.answered(title, shown.answer)
        assertEquals("later", (back(later, fresh) as SessionReview).run.runId)
    }

    @Test fun whoWantsNoSheetsGetsNoAnswerEither() {
        val phone = answered()
        for (quiet in listOf(Memory().apply { mode = SessionAdvice.Mode.NEVER }, Memory().apply { quiet = true })) assertNull(back(phone, quiet))
        assertNull(back(phone, Memory().apply { muted += SessionAdvice.gameKey(title); reviewed = "after" }))
        assertNull("decided meanwhile", back(phone, Memory(), "test:other"))
    }

    /** One test at a time: a sheet for what could not be applied would only get in the way. */
    @Test fun whileATestWaitsOnlyErrorsBringTheSheetUp() {
        settings.set(title, mapOf(SessionAdvice.SCALE_X to "2", SessionAdvice.SCALE_Y to "2"))
        notebooks().apply(title, "scale-1x", game1x, listOf(SessionFacts(run("base").copy(moduleHashes = listOf("A"), changedSettings = emptyList())).digest()), trial = true)
        val memory = Memory()
        assertNull(look(Phone(listOf(run(state = RunState.ENDED, reason = "user exit")), listOf(buffer)), memory))
        assertEquals("r1", memory.reviewed)
        assertEquals(listOf(crashed), look(Phone(listOf(run()), listOf(crashed, buffer)), Memory())!!.advice)
        assertEquals("the screen was recreated", listOf(crashed), look(Phone(listOf(run()), listOf(crashed, buffer)), Memory(), keep = "r1")!!.advice)
        assertEquals("the sheet the test was started from", listOf(crashed.rule, buffer.rule, SessionAdvice.Rule.SCALE_DOWN),
            look(Phone(listOf(run("base")), listOf(crashed, buffer)), Memory(), keep = "base")!!.advice.map { it.rule })
    }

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

    /** O5: an explanation beside a crash is no suggestion: a real one later the same day still shows. */
    @Test fun anExplanationDoesNotSpendTheDaysPerformanceSheet() {
        val memory = Memory()
        markSeen(memory, look(Phone(listOf(run()), listOf(crashed, explains)), memory)!!, now = 5_000)
        assertTrue(memory.shownAt.isEmpty())
    }

    /** D4: after an update nothing from the version before comes up by itself. */
    @Test fun aSessionFromAnotherVersionStaysForTheGamesPage() {
        val old = run().copy(buildVersion = "0.5.6")
        val phone = Phone(listOf(old), listOf(crashed))
        val memory = Memory()
        assertNull(look(phone, memory))
        assertEquals("r1", memory.reviewed)
        assertEquals(listOf(crashed), reviewFor(phone, old, phone.history, title, "Halo 3").advice)
        assertNotNull("one already up comes back", look(phone, Memory(), keep = "r1"))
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
        assertTrue(reviewFor(phone, run(), phone.history, title, "Halo 3").applied.isEmpty())
    }

    /** D6: it did not open, and the guard would go back; with another driver chosen it will not. */
    @Test fun whatTheGuardWillDoIsToldFromTheSettingsAsTheyAreNow() {
        val failed = mapOf(SessionAdvice.DRIVER to driver, SessionAdvice.FPS_LIMIT to "45")
        settings.set(title, failed)
        val phone = Phone(listOf(run().copy(opened = false)))
        phone.record = ProfileBootGuard(java.io.File(folder.root, "guard.json")).run {
            markBootPending(title, mapOf(SessionAdvice.FPS_LIMIT to "60")); markBootHealthy()
            markBootPending(title, failed)
            recordFor(title)
        }
        val shown = look(phone, Memory())!!
        fun SessionReview.says() = advice.flatMap { it.evidence }.map { it.text }
        assertTrue("${shown.says()}", "adv_r_guard" in shown.says())
        val book = StoredNotebook(::notebooks, title, shown.facts) { reviewAgain(phone, shown) }
        val change = shown.advice.first { it.rule == SessionAdvice.Rule.SYSTEM_DRIVER }
        val done = book.apply(change) as Applied.Done

        val open = refreshed(shown, book.again()!!, setOf(change.rule))
        assertFalse("${open.says()}", "adv_r_guard" in open.says())
        assertTrue("the one applied keeps its place and its Undo", change in open.advice)
        assertEquals(driver, open.before[SessionAdvice.DRIVER])
        assertEquals(mapOf(change.rule to done.entry.id), book.again()!!.applied)
        for (again in listOf(look(phone, Memory(), keep = "r1")!!, reviewFor(phone, run().copy(opened = false), phone.history, title, "Halo 3"))) {
            assertFalse("adv_r_guard" in again.says())
        }
        // Undone: the guard will act again, and it says so.
        book.undo(done.entry.id)
        assertTrue("adv_r_guard" in reviewAgain(phone, shown).says())
    }

    @Test fun askingAgainChangesOnlyWhatWasNotTouched() {
        val limit = Finding(SessionAdvice.Rule.STEADY_30, Certainty.POSSIBLE, listOf(Evidence("adv_r_steady")), values = mapOf(SessionAdvice.FPS_LIMIT to "30"))
        val again = Finding(SessionAdvice.Rule.RESET_GAME, Certainty.POSSIBLE, listOf(Evidence("adv_r_reset_game")), values = mapOf(SessionAdvice.AUDIO_BURSTS to null))
        fun review(vararg advice: Finding, before: Map<String, String?> = emptyMap()) = SessionReview(run(), title, "Halo 3", advice.toList(), before = before)
        val shown = review(buffer, limit, explains, before = mapOf(SessionAdvice.AUDIO_BURSTS to "4"))
        val now = refreshed(shown, review(limit.copy(certainty = Certainty.LIKELY), again, crashed, before = mapOf(SessionAdvice.AUDIO_BURSTS to "6")), setOf(buffer.rule))
        assertEquals("gone, changed, none new", listOf(buffer, limit.copy(certainty = Certainty.LIKELY)), now.advice)
        assertEquals("from what it was", "4", now.before[SessionAdvice.AUDIO_BURSTS])
        val reset = review(buffer, Finding(again.rule, Certainty.POSSIBLE, listOf(Evidence("adv_r_guard"))))
        assertEquals("never two about the same setting", listOf(buffer), refreshed(reset, review(again), setOf(buffer.rule)).advice)
    }

    /** D9: undone by self-help, the recommended profile is not on; undoing that has it on again. */
    @Test fun theProfileSelfHelpUndidIsNotOnUntilThatIsUndone() {
        val limit = SessionAdvice.FPS_LIMIT
        val profiles = SettingsProfileStore({ null }, java.io.File(folder.root, "none"), java.io.File(folder.root, "records"))
        val loaded = LoadedProfile(SettingsProfile(id = "p", name = "P", reason = "r", titleIds = listOf(title), settings = mapOf(limit to "30")), ProfileSource.LOCAL, "f")
        profiles.recordApplied(title, loaded, SettingsProfiles.Plan(emptyList(), mapOf(limit to null), mapOf(limit to "30")))
        settings.set(title, mapOf(limit to "30"))
        fun on() = profiles.inEffect(title, settings.all(title))?.profileId
        assertEquals("p", on())

        val phone = Phone(listOf(run(reason = "initialization failure").copy(opened = false, driver = null)))
        phone.profile = { profiles.applied(title) }
        val review = look(phone, Memory())!!
        assertEquals(listOf("adv_r_reset_profile"), review.advice.single().evidence.map { it.text })
        val done = notebook(review).apply(review.advice.single()) as Applied.Done
        assertTrue(settings.all(title).isEmpty())
        assertNull(on())
        notebook(review).undo(done.entry.id)
        assertEquals("p", on())
        settings.set(title, mapOf(limit to "45"))
        assertNull("the player's own value is not the profile's", on())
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

    /** Undone and applied again: the same suggestion, with its proof, as after the first time. */
    @Test fun applyingAgainWhatWasUndoneSaysTheSame() {
        settings.set(title, mapOf(SessionAdvice.DRIVER to driver))
        val phone = Phone(listOf(run()))
        fun shown() = reviewFor(phone, run(), phone.history, title, "Halo 3")
        val change = shown().advice.single { it.values.isNotEmpty() }
        val first = notebook(shown()).apply(change) as Applied.Done
        val once = shown().advice
        assertTrue(once.single { it.rule == change.rule }.evidence.isNotEmpty())
        notebook(shown()).undo(first.entry.id)
        assertTrue("not offered by itself again", shown().advice.none { it.rule == change.rule })
        val second = notebook(shown()).apply(change) as Applied.Done
        assertEquals(once, shown().advice)
        assertEquals(mapOf(change.rule to second.entry.id), shown().applied)
    }

    @Test fun whatTheRulesNoLongerSayComesAfterTheErrors() {
        settings.set(title, mapOf(SessionAdvice.AUDIO_BURSTS to "4"))
        val phone = Phone(listOf(run()), listOf(buffer))
        notebook(look(phone, Memory())!!).apply(buffer) as Applied.Done
        phone.fixed = listOf(crashed)
        val advice = reviewFor(phone, run(), phone.history, title, "Halo 3").advice
        assertEquals(listOf(crashed.rule, buffer.rule), advice.map { it.rule })
        assertTrue(advice.last().evidence.isEmpty())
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
