package xendroid.compose.sessions

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xendroid.compose.sessions.calibration.Play
import xendroid.compose.sessions.calibration.Sessions
import xendroid.compose.sessions.calibration.Sessions.asOf060
import xendroid.compose.settings.FileGameValues
import xendroid.compose.settings.ProfileBootGuard

/** The notebook against real files; every new store stands for a new process. */
class GameHelpStoreTest {
    @get:Rule val folder = TemporaryFolder()
    /** The process is gone: not an Exception, so nothing in the way can handle it. */
    private class Died : Error()

    private var now = 1_000_000L
    private val game = Sessions.TITLE
    private val x = SessionAdvice.SCALE_X
    private val y = SessionAdvice.SCALE_Y
    private val limit = SessionAdvice.FPS_LIMIT
    private val driver = SessionAdvice.DRIVER
    private val scaleRule = SessionAdvice.Rule.SCALE_DOWN.id
    private val to1x = mapOf<String, String?>(x to "1", y to "1")
    private val at2x = mapOf<String, String?>(x to "2", y to "2")

    private val help by lazy { File(folder.root, "session-help") }
    private val guardFile by lazy { File(folder.root, "guard.json") }
    private val settings by lazy { FileGameValues(folder.newFolder("config")) }
    private fun store(device: String = "Xiaomi POCO|SM8650", maxGames: Int = 300) = GameHelpStore(help, settings, device, { now }, maxGames) {
        ProfileBootGuard(guardFile).recordFor(it)?.lastRollback
    }
    private fun guard() = ProfileBootGuard(guardFile, { now })
    private fun page(title: String = game) = File(help, "$title.json")
    private fun onDisk() = Json.decodeFromString<GameHelp>(page().readText())

    private fun session(play: Play = Play().go(600, 40), driver: xendroid.compose.driver.DriverIdentity = Sessions.QUALCOMM) = Sessions.session(play, driver = driver)
    private val base = listOf(session().digest())
    private fun GameHelpStore.test1x(from: List<SessionDigest> = base, trial: Boolean = true) = apply(game, scaleRule, to1x, from, trial = trial)
    private fun Applied.entry() = (this as Applied.Done).entry
    private fun died(block: () -> Unit) {
        try { block() } catch (_: Died) { settings.beforeWrite = {}; settings.afterWrite = {}; settings.onRead = {}; return }
        fail("It should have died there")
    }
    private fun own() = settings.all(game)

    // ---- S9: the undo outlives the sheet ----

    @Test fun undoSurvivesTheProcess() {
        settings.set(game, at2x + (limit to "60"))
        val id = store().test1x().entry().id
        assertEquals("1", own()[x])
        now += 86_400_000
        assertEquals(setOf(id), store().undoable(game))
        val undone = store().undo(game, id)!!
        assertEquals(State.UNDONE to emptyList<String>(), undone.state to undone.kept)
        assertEquals(mapOf(x to "2", y to "2", limit to "60"), own())
        assertEquals(State.UNDONE, store().help(game).entries.single().state)
        assertNull("nothing of it is left", store().undo(game, id))
    }

    @Test fun resetGameCanBePutBack() {
        val had = mapOf(x to "3", y to "3", limit to "45", "CPU|a64_fast_vmx_estimates" to "true")
        settings.set(game, had)
        val id = store().apply(game, SessionAdvice.Rule.RESET_GAME.id, had.mapValues { null }, base).entry().id
        assertTrue(own().isEmpty())
        store().undo(game, id)
        assertEquals(had, own())
    }

    @Test fun withoutARecordTheSettingIsNotTouched() {
        settings.set(game, at2x)
        // The notebook cannot be replaced: what a full disk does.
        File(page(), "x").mkdirs()
        assertEquals(Applied.Not(NotApplied.FAILED), store().test1x())
        assertEquals(at2x, own())
    }

    @Test fun settingsThatCannotBeWrittenLeaveNoEntry() {
        settings.set(game, at2x)
        settings.beforeWrite = { error("the disk is full") }
        assertEquals("nothing else changed it", Applied.Not(NotApplied.FAILED), store().test1x())
        assertEquals(at2x, own())
        assertTrue(onDisk().entries.isEmpty())
    }

    @Test fun aValueChangedMeanwhileIsNotOverwritten() {
        settings.set(game, at2x)
        settings.beforeWrite = { settings.set(game, mapOf(x to "3")) }
        assertEquals(Applied.Not(NotApplied.CHANGED), store().test1x())
        assertEquals(mapOf(x to "3", y to "2"), own())
        assertTrue(onDisk().entries.isEmpty())
    }

    @Test fun oneChangeAtATime() {
        settings.set(game, at2x)
        val first = store().test1x().entry()
        assertEquals(Applied.Not(NotApplied.TESTING), store().apply(game, "fps-30", mapOf(limit to "30"), base))
        assertNull(own()[limit])
        store().update(game, first.id) { it.copy(state = State.KEPT) }
        assertEquals(Applied.Not(NotApplied.ALREADY), store().test1x())
        assertTrue(store().apply(game, "fps-30", mapOf(limit to "30"), base) is Applied.Done)
    }

    // ---- section 6: a process dead at every point ----

    @Test fun diedBeforeTheIntent() {
        settings.set(game, at2x)
        settings.onRead = { throw Died() }
        died { store().test1x() }
        assertTrue(store().reconcile(game).entries.isEmpty())
        assertEquals(at2x, own())
    }

    @Test fun diedBeforeTheSettingWasWritten() {
        settings.set(game, at2x)
        settings.beforeWrite = { throw Died() }
        died { store().test1x() }
        assertEquals("the intent came first", State.APPLYING, onDisk().entries.single().state)
        assertTrue(store().reconcile(game).entries.isEmpty())
        assertEquals(at2x, own())
        assertTrue("it can be asked for again", store().test1x() is Applied.Done)
    }

    @Test fun diedAfterTheSettingWasWritten() {
        for ((trial, state) in listOf(true to State.WAITING, false to State.KEPT)) {
            settings.replaceAll(game, mapOf(x to "2", y to "2"))
            page().delete()
            settings.afterWrite = { throw Died() }
            died { store().test1x(trial = trial) }
            assertEquals(State.APPLYING, onDisk().entries.single().state)
            val entry = store().reconcile(game).entries.single()
            assertEquals(state, entry.state)
            store().undo(game, entry.id)
            assertEquals(at2x, own())
        }
    }

    @Test fun diedWhileWaiting() {
        settings.set(game, at2x)
        val entry = store().test1x().entry()
        val before = page().readText()
        assertEquals(entry, store().reconcile(game).active)
        assertEquals("nothing to write", before, page().readText())
    }

    @Test fun diedBetweenComparingAndTheVerdict() {
        settings.set(game, at2x)
        val entry = store().test1x().entry()
        val result = session(Play().go(600, 55)).digest()
        val judge = { e: HelpEntry -> e.copy(state = State.READY, verdict = Verdict.BETTER, result = result, updatedAt = now) }
        died { store().update(game, entry.id) { judge(it); throw Died() } }
        assertEquals(entry, store().reconcile(game).active)
        assertEquals(judge(entry), store().update(game, entry.id, judge))
    }

    @Test fun diedWithTheSheetOpen() {
        settings.set(game, at2x)
        val entry = store().test1x().entry()
        store().update(game, entry.id) { it.copy(state = State.READY, verdict = Verdict.WORSE) }
        assertEquals("it is still there to answer", State.READY to Verdict.WORSE, store().reconcile(game).active!!.let { it.state to it.verdict })
    }

    @Test fun diedBeforeTheUndoWasWritten() {
        settings.set(game, at2x)
        val id = store().test1x().entry().id
        settings.beforeWrite = { throw Died() }
        died { store().undo(game, id) }
        assertEquals(State.UNDOING, onDisk().entries.single().state)
        assertEquals("1", own()[x])
        assertEquals(State.UNDONE, store().reconcile(game).entries.single().state)
        assertEquals(at2x, own())
        assertEquals("told once", 1, store().help(game).tried.size)
    }

    @Test fun diedAfterTheUndoWasWritten() {
        settings.set(game, at2x)
        val id = store().test1x().entry().id
        settings.afterWrite = { throw Died() }
        died { store().undo(game, id) }
        assertEquals(State.UNDOING, onDisk().entries.single().state)
        val entry = store().reconcile(game).entries.single()
        assertEquals(State.UNDONE to emptyList<String>(), entry.state to entry.kept)
        assertEquals(at2x, own())
    }

    @Test fun anUndoTheSettingsRefuseIsFinishedLater() {
        settings.set(game, at2x)
        val id = store().test1x().entry().id
        settings.beforeWrite = { error("malformed TOML") }
        assertEquals(State.UNDOING, store().undo(game, id)!!.state)
        assertEquals(State.UNDOING, store().reconcile(game).entries.single().state)
        assertEquals(Applied.Not(NotApplied.BUSY), store().apply(game, "fps-30", mapOf(limit to "30"), base))
        settings.beforeWrite = {}
        assertEquals(State.UNDONE, store().reconcile(game).entries.single().state)
        assertEquals(at2x, own())
    }

    // ---- what the player did since ----

    @Test fun thePersonsLaterValueStays() {
        settings.set(game, at2x)
        val id = store().test1x().entry().id
        settings.set(game, mapOf(y to "3"))
        val closed = store().reconcile(game).entries.single()
        assertEquals(State.CLOSED to listOf(Why.CHANGED_BY_HAND), closed.state to closed.why)
        assertEquals(listOf(Verdict.INCONCLUSIVE), store().help(game).tried.map { it.verdict })
        assertEquals("the other one is still ours", setOf(id), store().undoable(game))
        assertEquals(listOf(y), store().undo(game, id)!!.kept)
        assertEquals(mapOf(x to "2", y to "3"), own())
        assertEquals("told once", 1, store().help(game).tried.size)
    }

    @Test fun undoIsBackWhenABackupPutsTheValueBack() {
        settings.set(game, at2x)
        val id = store().test1x().entry().id
        val backup = own()
        store().undo(game, id)
        assertTrue(store().undoable(game).isEmpty())
        settings.replaceAll(game, backup)
        assertEquals(setOf(id), store().undoable(game))
        assertEquals(State.UNDONE, store().undo(game, id)!!.state)
        assertEquals(at2x, own())
        assertEquals(1, store().help(game).tried.size)
    }

    @Test fun aTestInProgressIsUndoneFromItsOwnEntry() {
        settings.set(game, at2x)
        val old = store().test1x().entry().id
        store().undo(game, old)
        val running = store().test1x().entry().id
        assertEquals(setOf(running), store().undoable(game))
        assertNull(store().undo(game, old))
        assertEquals(State.WAITING, store().reconcile(game).active!!.state)
    }

    /** null -> 1 (A), the player's 3, 3 -> 1 (B): the 1 in the game is B's. */
    @Test fun onlyTheNewestChangeOfASettingIsUndone() {
        val a = store().apply(game, scaleRule, mapOf(x to "1"), base, trial = false).entry().id
        settings.set(game, mapOf(x to "3"))
        val b = store().apply(game, scaleRule, mapOf(x to "1"), base, trial = false).entry().id
        assertEquals(setOf(b), store().undoable(game))
        assertNull(store().undo(game, a))
        assertEquals("the player's 3 is still to be had", mapOf(x to "1"), own())
        assertEquals(State.UNDONE to emptyList<String>(), store().undo(game, b)!!.let { it.state to it.kept })
        assertEquals(mapOf(x to "3"), own())
        assertTrue(store().undoable(game).isEmpty())
    }

    @Test fun changesOnTopOfEachOtherAreUndoneOneByOne() {
        settings.set(game, mapOf(limit to "60"))
        val ids = listOf("45", "30").map { store().apply(game, "fps-30", mapOf(limit to it), base, trial = false).entry().id }
        assertEquals(setOf(ids[1]), store().undoable(game))
        store().undo(game, ids[1])
        assertEquals("45" to setOf(ids[0]), own()[limit] to store().undoable(game))
        store().undo(game, ids[0])
        assertEquals("60", own()[limit])
    }

    /** An entry with a setting of its own and one the test in progress holds: also when the undo is finished later. */
    @Test fun anUndoLeavesWhatATestInProgressHolds() {
        for (dies in listOf(false, true)) {
            settings.replaceAll(game, mapOf(x to "2", limit to "45"))
            page().delete()
            val reset = store().apply(game, "reset-game", mapOf(x to null, limit to null), base, trial = false).entry().id
            settings.set(game, mapOf(x to "3"))
            val test = store().apply(game, scaleRule, mapOf(x to null), base).entry().id
            assertEquals(setOf(reset, test), store().undoable(game))
            if (dies) {
                settings.beforeWrite = { throw Died() }
                died { store().undo(game, reset) }
                store().reconcile(game)
            } else store().undo(game, reset)
            assertEquals(mapOf(limit to "45"), own())
            val entries = store().help(game).entries
            assertEquals(State.UNDONE to listOf(x), entries.first().let { it.state to it.kept })
            assertEquals("the test goes on", test to State.WAITING, entries.last().let { it.id to it.state })
            store().undo(game, test)
            assertEquals(mapOf(x to "3", limit to "45"), own())
        }
    }

    @Test fun aDriverThatIsGoneGoesBackToTheGlobalOne() {
        settings.set(game, mapOf(driver to Sessions.TURNIP_PATH))
        val id = store().apply(game, "system-driver", mapOf(driver to ""), base).entry().id
        settings.gone = setOf(Sessions.TURNIP_PATH)
        val undone = store().undo(game, id)!!
        assertEquals(listOf(driver) to emptyList<String>(), undone.toGlobal to undone.kept)
        assertTrue(own().isEmpty())
    }

    @Test fun aDriverTakenOutAndSinceDeletedHasNoUndoLeft() {
        settings.set(game, mapOf(driver to Sessions.TURNIP_PATH, limit to "45"))
        val both = store().apply(game, "reset-game", mapOf(driver to null, limit to null), base).entry().id
        settings.gone = setOf(Sessions.TURNIP_PATH)
        val undone = store().undo(game, both)!!
        assertEquals(mapOf(limit to "45"), own())
        assertEquals(listOf(driver) to emptyList<String>(), undone.toGlobal to undone.kept)
        assertTrue(store().undoable(game).isEmpty())
        assertNull(store().undo(game, both))
    }

    @Test fun whatHasNoUndoIsNotSaidToHaveChanged() {
        settings.set(game, mapOf(driver to Sessions.TURNIP_PATH, limit to "45"))
        val out = store().apply(game, "system-driver", mapOf(driver to null), base, trial = false).entry().id
        val other = store().apply(game, "fps-30", mapOf(limit to "30"), base, trial = false).entry().id
        settings.gone = setOf(Sessions.TURNIP_PATH)
        fun now() = store().standing(game).let { it.undoable to it.stays }
        assertEquals("the driver is still out, with nothing to go back to", setOf(other) to setOf(out), now())
        settings.onRead = { error("malformed TOML") }
        assertEquals("not known: as it was", emptySet<String>() to setOf(out, other), now())
        settings.onRead = {}
        settings.set(game, mapOf(driver to "/another.so", limit to "40"))
        assertEquals("the player changed both", emptySet<String>() to emptySet<String>(), now())
    }

    @Test fun anUndoFinishedByTheNextPressIsReturned() {
        settings.set(game, at2x)
        val id = store().test1x(trial = false).entry().id
        settings.beforeWrite = { error("no space") }
        assertEquals(State.UNDOING, store().undo(game, id)!!.state)
        settings.beforeWrite = {}
        assertEquals(State.UNDONE, store().undo(game, id)!!.state)
        assertEquals(at2x, own())
        assertNull("nothing left", store().undo(game, id))
    }

    @Test fun settingsThatCannotBeReadStillShowTheHistory() {
        settings.set(game, at2x)
        store().test1x(trial = false)
        settings.onRead = { error("malformed TOML") }
        assertTrue(store().undoable(game).isEmpty())
        assertEquals(1, store().reconcile(game).entries.size)
    }

    @Test fun aRemovedValueRemembersTheGlobalOne() {
        settings.global = mapOf(x to "2", y to "1")
        settings.set(game, mapOf(x to "3"))
        val entry = store().apply(game, "reset-game", mapOf(x to null), base).entry()
        assertEquals(Change("3", null, "2"), entry.change[x])
        assertEquals("2", entry.expected(x))
        assertNull(entry.expected(limit))
    }

    // ---- what was tried ----

    /** The rules over a slow 2x session, with what the notebook remembers. */
    private fun offers1x(facts: SessionFacts): Boolean = SessionAdvice.of(facts,
        SessionAdvice.Game(own().keys, Sessions.saved(own()), tried = store().help(game).tried)).any { it.rule == SessionAdvice.Rule.SCALE_DOWN }

    private fun slowAt2x(driver: xendroid.compose.driver.DriverIdentity = Sessions.QUALCOMM) =
        Sessions.session(Play().go(120, 60).go(600, 41), Sessions.scale(2), driver = driver)

    @Test fun whatFailedIsNotOfferedAgain() {
        settings.set(game, at2x)
        val facts = slowAt2x()
        assertTrue(offers1x(facts))
        val finding = SessionAdvice.of(facts, SessionAdvice.Game(own().keys, Sessions.saved(own()))).first { it.rule == SessionAdvice.Rule.SCALE_DOWN }
        val id = store().apply(game, finding.rule.id, finding.values, listOf(facts.digest())).entry().id
        store().update(game, id) { it.copy(state = State.READY, verdict = Verdict.WORSE) }
        store().undo(game, id)
        assertEquals("back at 2x", "2", own()[x])
        assertFalse(offers1x(facts))
        assertTrue("aNewDriverReopensIt", offers1x(slowAt2x(Sessions.TURNIP_NEWER)))
    }

    @Test fun whatThePlayerUndidIsNotOfferedAgain() {
        settings.set(game, at2x)
        val facts = slowAt2x()
        assertTrue(offers1x(facts))
        store().undo(game, store().test1x(listOf(facts.digest()), trial = false).entry().id)
        assertEquals(listOf(Verdict.INCONCLUSIVE to true), store().help(game).tried.map { it.verdict to it.undone })
        assertFalse(offers1x(facts))
        assertTrue("another driver", offers1x(slowAt2x(Sessions.TURNIP_NEWER)))
    }

    @Test fun aTestWithoutAnAnswerMayBeOfferedOnceMore() {
        val facts = slowAt2x()
        repeat(2) {
            settings.set(game, at2x)
            assertTrue("$it", offers1x(facts))
            val id = store().test1x(listOf(facts.digest())).entry().id
            store().update(game, id) { e -> e.copy(state = State.CLOSED, why = listOf(Why.TIME)) }
        }
        assertEquals(listOf(false, false), store().help(game).tried.map { it.undone })
        settings.set(game, at2x)
        assertFalse(offers1x(facts))
    }

    /** It ended without an answer, and only later the player undid it. */
    @Test fun undoingAnEndedTestIsRememberedOnTheSameLine() {
        settings.set(game, at2x)
        val id = store().test1x().entry().id
        store().update(game, id) { it.copy(state = State.CLOSED, why = listOf(Why.TIME)) }
        assertFalse(store().help(game).tried.single().undone)
        store().undo(game, id)
        assertTrue(store().help(game).tried.single().undone)
    }

    @Test fun triedIsOfTheSessionThatSuggestedIt() {
        settings.set(game, mapOf(driver to Sessions.TURNIP_PATH))
        val suggested = session(driver = Sessions.TURNIP).digest()
        val earlier = session(driver = Sessions.TURNIP_NEWER).digest().copy(build = "0.6.0")
        val id = store().apply(game, "system-driver", mapOf(driver to ""), listOf(suggested, earlier)).entry().id
        val result = session().digest()
        store().update(game, id) { it.copy(state = State.READY, verdict = Verdict.CLOSED_ITSELF, result = result) }
        store().undo(game, id)
        assertEquals(Tried("system-driver", "$driver=", Verdict.CLOSED_ITSELF, Sessions.TURNIP.key, "0.6.1", "00112233AABBCCDD", now, undone = true), store().help(game).tried.single())
    }

    @Test fun aBadChangeThatWasKeptIsRememberedOnce() {
        settings.set(game, at2x)
        val id = store().test1x().entry().id
        store().update(game, id) { it.copy(state = State.READY, verdict = Verdict.SAME) }
        assertTrue("it is the player's turn", store().help(game).tried.isEmpty())
        store().update(game, id) { it.copy(state = State.KEPT) }
        assertEquals(listOf(Verdict.SAME), store().help(game).tried.map { it.verdict })
        store().undo(game, id)
        assertEquals(1, store().help(game).tried.size)
    }

    // ---- the boot guard ----

    /** The next launch after one that never drew the game, as the host does it. */
    private fun launchAfterAFailure(applies: Boolean = true) {
        guard().markBootPending(game, own())
        now += 60_000
        val decision = guard().evaluateBeforeLaunch(game, own()) as ProfileBootGuard.RollbackDecision.RollbackTo
        if (applies) settings.replaceAll(game, decision.targetOverrides)
    }

    @Test fun aRollbackEndsTheTestAndIsRemembered() {
        settings.set(game, at2x + ("CPU|a64_fast_vmx_estimates" to "true"))
        guard().run { markBootPending(game, own()); markBootHealthy() }
        val id = store().test1x().entry().id
        launchAfterAFailure()
        store().reconcile(game)
        // One write: what is on disk has both.
        val help = onDisk()
        val entry = help.entries.single()
        assertEquals(id, entry.id)
        assertEquals(Triple(State.CLOSED, Verdict.NOT_OPEN, listOf(Why.AUTO_REVERTED)), Triple(entry.state, entry.verdict, entry.why))
        assertEquals(listOf(scaleRule to Verdict.NOT_OPEN), help.tried.map { it.rule to it.verdict })
        assertFalse(offers1x(slowAt2x()))
        // The player's own values were not lost, so there is no copy to keep.
        assertEquals(mapOf(x to "2", y to "2", "CPU|a64_fast_vmx_estimates" to "true"), own())
    }

    @Test fun aRollbackThatClearsTheGameKeepsACopy() {
        settings.set(game, at2x + (limit to "45"))
        store().test1x()
        launchAfterAFailure()
        assertTrue(own().isEmpty())
        val help = store().reconcile(game)
        val copy = help.entries.last()
        assertEquals(Source.GUARD to listOf(Why.AUTO_REVERTED), copy.source to copy.why)
        assertEquals("only the test's own is taught", 1, help.tried.size)
        assertEquals("written once", help, store().reconcile(game))
        assertEquals(setOf(copy.id), store().undoable(game))
        store().undo(game, copy.id)
        assertEquals("the player's scale, not the one that did not open", mapOf(x to "2", y to "2", limit to "45"), own())
        assertEquals(1, store().help(game).tried.size)
    }

    @Test fun aRollbackWithNoTestKeepsACopyToo() {
        settings.set(game, mapOf(limit to "45"))
        launchAfterAFailure()
        val copy = store().reconcile(game).entries.single()
        assertEquals(mapOf(limit to Change("45", null)), copy.change)
        assertTrue(store().help(game).tried.isEmpty())
    }

    /** The clock went back after a rollback already written down: what the player changes next is the player's. */
    @Test fun anOldRollbackSaysNothingOfALaterTest() {
        val fast = "CPU|a64_fast_vmx_estimates"
        settings.set(game, mapOf(fast to "true"))
        launchAfterAFailure()
        assertEquals(Source.GUARD, store().reconcile(game).entries.single().source)
        now -= 3_600_000
        val id = store().apply(game, "x", mapOf(fast to "true"), base).entry().id
        settings.replaceAll(game, emptyMap())
        val entry = store().reconcile(game).entries.single { it.id == id }
        assertEquals(State.CLOSED to listOf(Why.CHANGED_BY_HAND), entry.state to entry.why)
        assertNull(entry.verdict)
    }

    /** The rollback of a clock an hour behind the last one written down is another one. */
    @Test fun aNewRollbackCountsAlsoWhenTheClockWentBack() {
        settings.set(game, at2x + ("CPU|a64_fast_vmx_estimates" to "true"))
        guard().run { markBootPending(game, own()); markBootHealthy() }
        store().test1x()
        launchAfterAFailure()
        store().reconcile(game)
        now -= 3_600_000
        guard().run { markBootPending(game, own()); markBootHealthy() }
        val id = store().test1x().entry().id
        launchAfterAFailure()
        val entry = store().reconcile(game).entries.single { it.id == id }
        assertEquals(State.CLOSED to listOf(Why.AUTO_REVERTED), entry.state to entry.why)
    }

    @Test fun aRollbackNotAppliedClaimsNothing() {
        settings.set(game, at2x)
        store().test1x()
        launchAfterAFailure(applies = false)
        assertEquals(State.WAITING, store().reconcile(game).entries.single().state)
    }

    @Test fun aKeptChangeThatNeverOpenedIsRemembered() {
        settings.set(game, at2x)
        store().test1x(trial = false)
        launchAfterAFailure()
        val help = store().reconcile(game)
        assertEquals(State.CLOSED to Verdict.NOT_OPEN, help.entries.first().let { it.state to it.verdict })
        assertEquals(listOf(Verdict.NOT_OPEN), help.tried.map { it.verdict })
    }

    // ---- back in the app ----

    @Test fun whatIsHalfDoneIsFinishedForEveryGame() {
        val other = "4D530002"
        settings.set(game, at2x)
        settings.set(other, at2x)
        store().apply(other, scaleRule, to1x, base, trial = false)
        val id = store().test1x(trial = false).entry().id
        settings.beforeWrite = { throw Died() }
        died { store().undo(game, id) }
        File(help, "notes.json").writeText("\"state\":\"UNDOING\"")
        assertTrue(store().reconcileOpen())
        assertEquals(at2x, own())
        assertEquals(State.UNDONE, onDisk().entries.single().state)
        assertEquals("1", settings.all(other)[x])
        assertFalse("nothing left to do", store().reconcileOpen())
    }

    @Test fun lookingForWhatIsHalfDoneTouchesNoSettingsWhenThereIsNone() {
        assertFalse(store().reconcileOpen())
        assertFalse("no folder is made for it", help.exists())
        settings.set(game, at2x)
        store().test1x(trial = false)
        settings.onRead = { fail("read") }
        assertFalse(store().reconcileOpen())
    }

    // ---- two at once ----

    @Test fun nobodySeesAChangeHalfDone() {
        settings.set(game, at2x)
        val inside = CountDownLatch(1)
        val go = CountDownLatch(1)
        val back = CountDownLatch(1)
        settings.beforeWrite = {
            // The other process cannot come in either.
            RandomAccessFile(File(help, ".lock"), "rw").use { file ->
                try { file.channel.tryLock(); fail("the file lock is free") } catch (_: OverlappingFileLockException) { }
            }
            inside.countDown()
            assertTrue(go.await(20, TimeUnit.SECONDS))
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val writer = pool.submit<Applied> { store().test1x() }
            assertTrue(inside.await(20, TimeUnit.SECONDS))
            val reader = pool.submit<GameHelp> { store().reconcile(game) }
            Thread.sleep(200)
            assertFalse("it waits for the change to be done", reader.isDone)
            go.countDown()
            val entry = writer.get(20, TimeUnit.SECONDS).entry()
            assertEquals(State.WAITING, reader.get(20, TimeUnit.SECONDS).entries.single().state)
            // The same on the way back.
            val undoing = CountDownLatch(1)
            settings.beforeWrite = {
                RandomAccessFile(File(help, ".lock"), "rw").use { file ->
                    try { file.channel.tryLock(); fail("the file lock is free") } catch (_: OverlappingFileLockException) { }
                }
                undoing.countDown()
                assertTrue(back.await(20, TimeUnit.SECONDS))
            }
            val undo = pool.submit<HelpEntry?> { store().undo(game, entry.id) }
            assertTrue(undoing.await(20, TimeUnit.SECONDS))
            val late = pool.submit<GameHelp> { store().help(game) }
            Thread.sleep(200)
            assertFalse("it waits for the undo to be done", late.isDone)
            back.countDown()
            assertEquals(State.UNDONE, late.get(20, TimeUnit.SECONDS).entries.single().state)
            assertEquals(State.UNDONE, undo.get(20, TimeUnit.SECONDS)!!.state)
        } finally {
            go.countDown()
            back.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun twoTouchesAreOneChange() {
        settings.set(game, at2x)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val all = (1..8).map { pool.submit<Applied> { store().test1x() } }.map { it.get(30, TimeUnit.SECONDS) }
            assertEquals(1, all.count { it is Applied.Done })
            assertEquals(1, store().help(game).entries.size)
        } finally { pool.shutdownNow() }
    }

    // ---- the file ----

    @Test fun aCutFileIsSetAsideAndStartsOver() {
        settings.set(game, at2x)
        store().test1x()
        val cut = page().readText().let { it.take(it.length / 2) }
        page().writeText(cut)
        assertTrue(store().help(game).entries.isEmpty())
        assertEquals(cut, File(help, "$game.bad").readText())
        assertTrue(store().apply(game, "fps-30", mapOf(limit to "30"), base) is Applied.Done)
        page().writeText("x".repeat(65 * 1024))
        assertTrue("too big", store().help(game).entries.isEmpty())
        assertFalse(page().exists())
    }

    @Test fun aDamagedEntryDoesNotTakeTheOthers() {
        page().parentFile!!.mkdirs()
        val good = """{"id":"b","rule":"fps-30","change":{"$limit":{"before":null,"wrote":"30"}},"state":"KEPT","appliedAt":5,"updatedAt":6}"""
        val text = """{"version":1,"titleId":"$game","device":"","mood":"new field","entries":[{"id":"a","rule":7},$good,42],
            "tried":[{"rule":"fps-30"},{"rule":"heat","wrote":"$limit=30","verdict":"WORSE","colour":"blue"}]}"""
        page().writeText(text)
        settings.set(game, at2x + (limit to "30"))
        val read = store().help(game)
        assertEquals(listOf("b"), read.entries.map { it.id })
        assertEquals(listOf("heat"), read.tried.map { it.rule })
        assertTrue("fields not there yet have their meaning", read.entries.single().let { it.trial && it.toGlobal.isEmpty() && it.change[limit]!!.globalBefore == null })
        // What could not be read is copied before the file is replaced.
        store().test1x()
        assertEquals(text, File(help, "$game.bad").readText())
        assertEquals(2, store().help(game).entries.size)
    }

    @Test fun aWordFromALaterVersionEndsTheEntryWithoutAnAnswer() {
        settings.set(game, at2x)
        val id = store().test1x().entry().id
        val text = page().readText()
        for ((from, to) in listOf("\"WAITING\"" to "\"DREAMING\"", "\"state\":\"WAITING\"" to "\"state\":\"READY\",\"verdict\":\"FUNNY\"",
            "\"state\":\"WAITING\"" to "\"state\":\"CLOSED\",\"why\":[\"TIME\",\"MOON\"]")) {
            assertTrue(from in text)
            page().writeText(text.replace(from, to))
            val entry = store().help(game).entries.single()
            assertEquals(to, State.CLOSED to Verdict.INCONCLUSIVE, entry.state to entry.verdict)
            assertEquals("its values can still be undone", setOf(id), store().undoable(game))
        }
        assertTrue("\"ENDED\"" !in text)       // defaults are left out: a digest stays small
        page().writeText(text.replace("\"runId\":\"now\"", "\"runId\":\"now\",\"endState\":\"EXPLODED\""))
        assertEquals("one unreadable session is not the entry", 0 to State.WAITING, store().help(game).entries.single().let { it.base.size to it.state })
    }

    @Test fun aNotebookFromANewerAppIsOnlyRead() {
        settings.set(game, at2x)
        val entry = store().test1x().entry()
        val text = page().readText().replace("\"version\":1", "\"version\":2")
        page().writeText(text)
        assertEquals(listOf(entry), store().help(game).entries)
        assertTrue(store().help(game).readOnly)
        settings.set(game, mapOf(x to "3"))
        store("another|phone").reconcile(game)
        assertEquals(Applied.Not(NotApplied.NEWER), store().apply(game, "fps-30", mapOf(limit to "30"), base))
        assertNull(store().undo(game, entry.id))
        assertEquals(entry, store().update(game, entry.id) { it.copy(state = State.KEPT) })
        assertTrue(store().undoable(game).isEmpty())
        assertEquals(text, page().readText())
        assertNull(own()[limit])
    }

    @Test fun theOldestGoAndWhatWasTriedStays() {
        settings.set(game, mapOf(x to "2", y to "2"))
        val facts = slowAt2x().digest()
        val first = store().test1x(listOf(facts)).entry().id
        store().update(game, first) { it.copy(state = State.READY, verdict = Verdict.WORSE) }
        store().undo(game, first)
        repeat(30) { i ->
            val id = store().apply(game, "fps-30", mapOf(limit to "${100 + i}"), List(5) { facts }, trial = false).entry().id
            assertEquals("three sessions at most", 3, store().help(game).entries.first { it.id == id }.base.size)
        }
        val help = store().help(game)
        assertEquals(24, help.entries.size)
        assertEquals("129", help.entries.last().change[limit]!!.wrote)
        assertTrue(help.entries.none { it.id == first })
        assertEquals(listOf(scaleRule), help.tried.map { it.rule })
        assertTrue("${page().length()}", page().length() <= 64 * 1024)
        assertFalse(offers1x(slowAt2x()))
    }

    @Test fun aTestIsNeverTheOneThatGoes() {
        settings.set(game, at2x)
        val id = store().test1x().entry().id
        val disk = onDisk()
        fun full(padding: Int): String {
            val old = disk.entries.single().copy(state = State.KEPT, base = emptyList(), change = mapOf(limit to Change(null, "9".repeat(3000))))
            return Json.encodeToString(disk.copy(tried = (1..40).map { Tried("r$it", "w", Verdict.SAME) },
                entries = disk.entries + (1..18).map { old.copy(id = "k$it") } + old.copy(id = "k19", rule = "r".repeat(padding))))
        }
        page().writeText(full(64 * 1024 - full(0).toByteArray().size))
        assertEquals("full to the last byte", 64 * 1024L, page().length())
        store().update(game, id) { it.copy(ignored = 1, base = List(3) { base.first() }, result = base.first()) }
        val help = store().help(game)
        assertEquals(id to 1, help.active!!.let { it.id to it.ignored })
        assertEquals("the oldest one made room", listOf("k2", "k19"), help.entries.filter { it.state == State.KEPT }.let { listOf(it.first().id, it.last().id) })
        assertEquals(32 to "r40", help.tried.size to help.tried.last().rule)
        assertTrue(page().length() <= 64 * 1024)
    }

    @Test fun theOldestGamesGoButNotOneBeingTested() {
        val titles = (1..5).map { "4D53000$it" }
        for ((i, title) in titles.withIndex()) {
            settings.set(title, at2x)
            store(maxGames = 3).apply(title, scaleRule, to1x, base, trial = i == 0)
            page(title).setLastModified(1_000_000_000L + i * 10_000)
        }
        assertEquals(listOf(titles[0], titles[3], titles[4]), titles.filter { page(it).exists() })
    }

    // ---- another phone, older records, reports ----

    @Test fun onAnotherPhoneNothingWasTriedYet() {
        settings.set(game, at2x)
        store().undo(game, store().test1x().entry().id)
        val id = store().test1x().entry().id
        val there = store("Samsung S25|SM8750")
        assertTrue("already before anything is written", there.help(game).let { it.tried.isEmpty() && it.active == null })
        val help = there.reconcile(game)
        assertEquals(State.CLOSED to listOf(Why.DEVICE), help.entries.last().let { it.state to it.why })
        assertTrue(help.tried.isEmpty())
        assertEquals("Samsung S25|SM8750", onDisk().device)
        assertNotNull(there.undo(game, id))
        assertTrue(there.help(game).tried.isEmpty())
        assertEquals(at2x, own())
    }

    @Test fun anAndroidUpdateIsNotAnotherPhone() {
        settings.set(game, at2x)
        store(GameHelpStore.deviceOf("Xiaomi POCO", null)).test1x()
        assertNotNull(store(GameHelpStore.deviceOf("Xiaomi POCO", "SM8650")).reconcile(game).active)
        assertEquals("Xiaomi POCO|SM8650", onDisk().device)
    }

    @Test fun aSessionFrom060CanBeTheBase() {
        // As 0.6.0 wrote it, read by this version's store.
        val runs = File(folder.root, "session-runs").apply { mkdirs() }
        val run = slowAt2x().asOf060().run.copy(runId = "00000000-0000-0000-0000-000000000001")
        File(runs, "${run.runId}.json").writeText(Json { encodeDefaults = true }.encodeToString(run)
            .replace(Regex(",\"(patchesKey|opened|changedInGame|slowFrames|slowFramesCompiling|compilingSeconds|audioBlocksAfterStart|audioConcealedAfterStart)\":null"), ""))
        val digest = SessionFacts(SessionRunStore(runs).runs().single()).digest()
        settings.set(game, at2x)
        store().test1x(listOf(digest))
        // The session itself may go: what the notebook needs of it is in the notebook.
        runs.deleteRecursively()
        val kept = store().reconcile(game).active!!.base.single()
        assertEquals(digest, kept)
        assertNull("not recorded, never zero", kept.slowPerMinute)
        assertNull(kept.opened)
    }

    @Test fun historyOutlivesTheSessions() {
        settings.set(game, at2x)
        val entry = store().test1x().entry()
        store().update(game, entry.id) { it.copy(state = State.KEPT, verdict = Verdict.BETTER, result = session(Play().go(600, 55)).digest()) }
        val kept = store().help(game).entries.single()
        assertEquals(40 to 55, kept.base.single().medianFps to kept.result!!.medianFps)
        assertEquals(setOf(entry.id), store().undoable(game))
    }

    @Test fun noPathLeavesThePhone() {
        settings.set(game, mapOf(driver to Sessions.TURNIP_PATH))
        settings.global = mapOf(driver to "/storage/other/libvulkan.so")
        store().undo(game, store().apply(game, "system-driver", mapOf(driver to ""), base).entry().id)
        store().apply(game, "reset-game", mapOf(driver to "/data/x;y/lib.so", limit to "30"), base).entry().let { store().undo(game, it.id) }
        val shared = Json.encodeToString(store().help(game).withoutPaths())
        assertFalse(shared, "/data" in shared || "/storage" in shared || "lib.so" in shared)
        assertTrue(SessionFacts.A_PATH in shared && "$limit=30" in shared)
    }

    @Test fun theSystemDriverIsNotAPath() {
        val wrote = "$driver=;Vulkan|vulkan_validation=false"
        val kept = GameHelp(titleId = game, device = "d", tried = listOf(Tried("x", wrote, Verdict.WORSE))).withoutPaths()
        assertEquals(wrote, kept.tried.single().wrote)
    }

    @Test fun onlyApplyAndUndoTouchTheSettings() {
        settings.set(game, at2x)
        val id = store().test1x().entry().id
        for (bad in listOf<(HelpEntry) -> HelpEntry>({ it.copy(state = State.UNDOING) }, { it.copy(change = emptyMap()) }, { it.copy(id = "other") })) {
            try { store().update(game, id, bad); fail("refused") } catch (_: IllegalArgumentException) { }
        }
        assertEquals(State.WAITING, store().help(game).active!!.state)
        assertNull("forgotten", store().update(game, id) { null })
        assertTrue(store().help(game).entries.isEmpty())
        assertEquals("1", own()[x])
    }
}
