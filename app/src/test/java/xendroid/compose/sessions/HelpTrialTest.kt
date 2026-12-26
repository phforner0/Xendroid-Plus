package xendroid.compose.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xendroid.compose.sessions.calibration.Play
import xendroid.compose.sessions.calibration.Sessions
import xendroid.compose.settings.FileGameValues

/** Each line of the test's table, and the sessions reaching it through the notebook. */
class HelpTrialTest {
    @get:Rule val folder = TemporaryFolder()

    private val x = SessionAdvice.SCALE_X
    private val y = SessionAdvice.SCALE_Y
    private val before = Sessions.session(Play().go(600, 41), Sessions.scale(2), at = 0).digest()
    private val waiting = HelpEntry(id = "e", rule = SessionAdvice.Rule.SCALE_DOWN.id, change = mapOf(x to Change("2", "1"), y to Change("2", "1")),
        state = State.WAITING, base = listOf(before), appliedAt = 1_000, updatedAt = 1_000)

    private fun after(fps: Int = 55, at: Long = 2_000, seconds: Int = 600) = Sessions.session(Play().go(seconds, fps), Sessions.scale(1), at = at).digest()
    private fun HelpEntry.played(d: SessionDigest, didNotOpen: Boolean = false, outside: Boolean = false, byDriver: Boolean = false) =
        HelpTrial.next(this, TrialEvent.Session(d, didNotOpen, outside, byDriver), 9_000)
    private fun HelpEntry.said() = Triple(state, verdict, why)

    @Test fun aSessionThatComparesAnswers() {
        val ready = waiting.played(after())
        assertEquals(Triple(State.READY, Verdict.BETTER, emptyList<Why>()), ready.said())
        assertEquals(55, ready.result!!.medianFps)
        assertEquals(Verdict.WORSE, waiting.played(after(30)).verdict)
        assertEquals(Verdict.SAME, waiting.played(after(42)).verdict)
    }

    @Test fun eachSessionHasItsSayOnce() {
        assertSame("from before the change", waiting, waiting.played(after(at = 999)))
        val short = waiting.played(after(seconds = 200))
        assertEquals(1, short.ignored)
        assertSame(short, short.played(after(seconds = 200)))
        assertEquals(2, short.played(after(seconds = 200, at = 3_000)).ignored)
    }

    @Test fun whatDoesNotCompareIsSkippedOrEndsIt() {
        assertEquals("started with another value", 1, waiting.played(before.copy(startedAt = 2_000)).ignored)
        assertEquals("not measured", State.WAITING to 1, waiting.played(after().copy(medianFps = null)).let { it.state to it.ignored })
        assertEquals("another pace", 1, waiting.played(after().copy(displayHz = listOf(90))).ignored)
        assertEquals("much warmer", 1, waiting.played(after().copy(severeAtMinute = 3)).ignored)
        assertEquals(Triple(State.READY, Verdict.INCONCLUSIVE, listOf(Why.APP)), waiting.played(after().copy(build = "9")).said())
        assertEquals(listOf(Why.DRIVER, Why.SETTINGS), waiting.played(after().copy(driverKey = "z", otherSettings = "z")).why)
    }

    @Test fun itDoesNotWaitForever() {
        var entry = waiting
        for (i in 1..4) entry = entry.played(after(seconds = 100, at = 1_000L + i))
        assertEquals(State.WAITING to 4, entry.state to entry.ignored)
        assertEquals(Triple(State.READY, Verdict.INCONCLUSIVE, listOf(Why.TIME)), entry.played(after(seconds = 100, at = 5_000)).said())
        val fortnight = 1_000 + HelpTrial.MAX_AGE_MS
        assertSame(waiting, HelpTrial.next(waiting, TrialEvent.Look, fortnight - 1))
        assertEquals(Triple(State.READY, Verdict.INCONCLUSIVE, listOf(Why.TIME)), HelpTrial.next(waiting, TrialEvent.Look, fortnight).said())
    }

    @Test fun aGameThatStopsOpeningOrClosesSaysSoAtOnce() {
        val fell = after(seconds = 60).copy(endState = RunState.FAILED)
        assertEquals(Verdict.NOT_OPEN, waiting.played(fell.copy(opened = false), didNotOpen = true).verdict)
        assertEquals("started with 2x: not the test's doing", 1, waiting.played(fell.copy(opened = false, tested = before.tested), didNotOpen = true).ignored)
        assertEquals("it never named its settings", Verdict.NOT_OPEN, waiting.played(fell.copy(opened = false, otherSettings = null), didNotOpen = true).verdict)
        assertEquals(Verdict.CLOSED_ITSELF, waiting.played(fell).verdict)
        assertEquals("a file that did not open", 1, waiting.played(fell.copy(opened = null, otherSettings = null)).ignored)
        val alreadyFell = waiting.copy(base = listOf(before.copy(endState = RunState.FAILED)))
        assertEquals("it fell before the change too", 1, alreadyFell.played(fell).ignored)
        assertEquals("the phone closed it", 1, waiting.played(after(seconds = 60).copy(endState = RunState.INTERRUPTED), outside = true).ignored)
    }

    @Test fun aStartWithOptionsForOneTimeIsNotTheGame() {
        val once = waiting.played(after().copy(oneTime = true, otherSettings = "z"))
        assertEquals(Triple(State.WAITING, 1, false), Triple(once.state, once.ignored, once.openedWith))
        assertEquals(1, waiting.played(after(seconds = 60).copy(oneTime = true, endState = RunState.FAILED)).ignored)
    }

    /** Short of its time a cool session says nothing, and that is no "never closed". */
    @Test fun coolSessionsThatAreTooShortEndToo() {
        val limit = SessionAdvice.FPS_LIMIT
        var entry = waiting.copy(rule = SessionAdvice.Rule.HEAT.id, change = mapOf(limit to Change("0", "30")), base = listOf(before.copy(severeAtMinute = 20)))
        for (i in 1..5) entry = entry.played(before.copy(startedAt = 1_000L + i, sampledSeconds = 1200, tested = before.tested + (limit to "30")))
        assertEquals(Triple(State.READY, Verdict.INCONCLUSIVE, listOf(Why.TIME)), entry.said())
        assertEquals(0L, entry.cleanMs)
    }

    @Test fun openingOnceClearsTheChange() {
        assertTrue(waiting.played(after(seconds = 100)).openedWith)
        assertFalse("it ran at 2x", waiting.played(before.copy(startedAt = 2_000)).openedWith)
        assertFalse(waiting.played(after(seconds = 60).copy(opened = false, endState = RunState.FAILED), didNotOpen = true).openedWith)
    }

    /** What the player changed besides may be what closed it. */
    @Test fun aFallWithSomethingElseChangedIsNotTheTests() {
        val fell = after(seconds = 60).copy(endState = RunState.FAILED, driverKey = "z")
        assertEquals(Triple(State.READY, Verdict.INCONCLUSIVE, listOf(Why.DRIVER)), waiting.played(fell).said())
        assertEquals(listOf(Why.DRIVER), waiting.played(fell.copy(opened = false), didNotOpen = true).why)
        assertEquals("it ended before it could name its driver", Verdict.NOT_OPEN,
            waiting.played(fell.copy(opened = false, driverKey = null, gameHash = null, patchesKey = null), didNotOpen = true).verdict)
        assertEquals("another pace closes nothing", Verdict.CLOSED_ITSELF, waiting.played(fell.copy(driverKey = before.driverKey, displayHz = listOf(90))).verdict)
        val oneFell = waiting.copy(base = listOf(before, before.copy(endState = RunState.FAILED)))
        assertEquals("an earlier session like it had closed too", 1, oneFell.played(fell.copy(driverKey = before.driverKey)).ignored)
    }

    @Test fun theDriverIsJudgedByNotClosing() {
        val crash = Sessions.session(Play().go(480, 50), mapOf(SessionAdvice.DRIVER to Sessions.TURNIP_PATH), state = RunState.FAILED, driver = Sessions.TURNIP).digest()
        val test = waiting.copy(rule = SessionAdvice.Rule.SYSTEM_DRIVER.id, change = mapOf(SessionAdvice.DRIVER to Change(Sessions.TURNIP_PATH, "")), base = listOf(crash))
        fun now(at: Long, seconds: Int) = Sessions.session(Play().go(seconds, 50), at = at).digest()
        val once = test.played(now(2_000, 400))
        assertEquals(Triple(State.WAITING, 0, 400_000L), Triple(once.state, once.ignored, once.cleanMs))
        assertEquals("16 min in all", Verdict.BETTER, once.played(now(3_000, 600)).verdict)
        assertEquals("closed again: no better, no worse", Verdict.SAME, once.played(now(3_000, 60).copy(endState = RunState.FAILED), byDriver = true).verdict)
        val neverOpened = test.copy(base = listOf(crash.copy(opened = false)))
        assertEquals("it did not open before either", Verdict.SAME, neverOpened.played(now(2_000, 20).copy(opened = false, endState = RunState.FAILED), didNotOpen = true).verdict)
        assertEquals("closed for something else", 1, once.played(now(3_000, 60).copy(endState = RunState.FAILED)).ignored)
        assertEquals("the phone was out of memory", 1, once.played(now(3_000, 60).copy(endState = RunState.INTERRUPTED), outside = true).ignored)
    }

    @Test fun aCrashIsNewsToTheMemoryTest() {
        val killed = before.copy(endState = RunState.INTERRUPTED, playedMs = 600_000)
        val test = waiting.copy(rule = SessionAdvice.Rule.MEMORY.id, base = listOf(killed))
        assertEquals(Verdict.CLOSED_ITSELF, test.played(after(seconds = 60).copy(endState = RunState.FAILED)).verdict)
        assertEquals(Verdict.SAME, test.played(after(seconds = 60).copy(endState = RunState.INTERRUPTED), outside = true).verdict)
        val twice = test.copy(base = listOf(killed, before.copy(endState = RunState.FAILED)))
        val crash = twice.played(after(seconds = 2_400).copy(endState = RunState.FAILED))
        assertEquals("also when one before had crashed", Verdict.CLOSED_ITSELF to 0L, crash.verdict to crash.cleanMs)
        // Nobody knows what killed it on the screen; and one that falls behind another app did not close on the player.
        assertEquals("killed on the screen", 1 to 0L, test.played(after(seconds = 2_400).copy(endState = RunState.INTERRUPTED, inBackground = false)).let { it.ignored to it.cleanMs })
        assertEquals("swiped away", Verdict.BETTER, test.played(after(seconds = 2_400).copy(endState = RunState.INTERRUPTED, inBackground = true)).verdict)
        assertEquals("fell on its way out", 1 to 0L, test.played(after(seconds = 2_400).copy(endState = RunState.FAILED, inBackground = true)).let { it.ignored to it.cleanMs })
        assertEquals("and still says how fast it ran", Verdict.BETTER, waiting.played(after().copy(endState = RunState.FAILED, inBackground = true)).verdict)
        val minute = test.played(after(seconds = 60))
        assertEquals("a minute at a time proves nothing", 1 to 0L, minute.ignored to minute.cleanMs)
    }

    /** It closed for another reason halfway: what came before is not "without closing". */
    @Test fun anotherWayOfClosingStartsTheCountAgain() {
        val fell = before.copy(endState = RunState.FAILED, playedMs = 3_600_000)
        val test = waiting.copy(rule = SessionAdvice.Rule.SYSTEM_DRIVER.id, base = listOf(fell), change = mapOf(SessionAdvice.DRIVER to Change("/a.so", "")))
        fun ran(seconds: Int, at: Long) = after(seconds = seconds, at = at).copy(tested = fell.tested, driverLoader = "system")
        val half = test.played(ran(1_800, 2_000))
        assertEquals(1_800_000L, half.cleanMs)
        val other = half.played(ran(600, 3_000).copy(endState = RunState.FAILED))
        assertEquals(Triple(State.WAITING, 1, 0L), Triple(other.state, other.ignored, other.cleanMs))
    }

    @Test fun aGameThatDidNotOpenOpens() {
        val closed = before.copy(opened = false, endState = RunState.FAILED)
        val test = waiting.copy(rule = SessionAdvice.Rule.RESET_GAME.id, base = listOf(closed))
        assertEquals(Verdict.BETTER, test.played(after(seconds = 20)).verdict)
        assertEquals("the app was updated meanwhile", listOf(Why.APP), test.played(after(seconds = 20).copy(build = "9")).why)
        val unnamed = test.copy(base = listOf(closed.copy(gameHash = null, driverKey = null, patchesKey = null, otherSettings = null)))
        assertEquals("it fell before it could name anything", Verdict.BETTER, unnamed.played(after(seconds = 20)).verdict)
        assertEquals(Verdict.NOT_OPEN, test.played(after(seconds = 20).copy(opened = false, endState = RunState.FAILED), didNotOpen = true).verdict)
    }

    @Test fun thePlayerDecides() {
        val ready = waiting.played(after())
        assertEquals(State.KEPT to Verdict.BETTER, HelpTrial.next(ready, TrialEvent.Keep, 10_000).let { it.state to it.verdict })
        val on = HelpTrial.next(ready, TrialEvent.GoOn, 10_000)
        assertEquals(Triple(State.WAITING, 10_000L, 1_000L), Triple(on.state, on.testedFrom, on.appliedAt))
        val short = waiting.copy(state = State.READY, verdict = Verdict.INCONCLUSIVE, why = listOf(Why.TIME), cleanMs = 60_000)
        assertEquals("what it lasted still counts", 60_000L, HelpTrial.next(short, TrialEvent.GoOn, 10_000).cleanMs)
        assertNull(on.verdict)
        assertNull(on.result)
        assertSame("what answered has had its say", on, on.played(after()))
        for (event in listOf(TrialEvent.Keep, TrialEvent.GoOn)) assertSame(waiting, HelpTrial.next(waiting, event, 10_000))
        assertSame(ready, ready.played(after(at = 8_000)))
    }

    // ---- through the notebook ----

    private val settings by lazy { FileGameValues(folder.newFolder("config")) }
    private val root by lazy { folder.newFolder("help") }
    private var now = 1_000L
    private fun store() = GameHelpStore(root, settings, "Xiaomi|SM8735", clock = { now })
    private fun watch(runs: Map<SessionRun, SessionFacts>) = TrialWatch(store(), { run, _ -> runs.entries.first { it.key.runId == run.runId }.value }) { now }

    @Test fun theSessionsPlayedSinceAreJudgedInOrder() {
        settings.set(Sessions.TITLE, Sessions.scale(2))
        val id = (store().apply(Sessions.TITLE, "scale-1x", Sessions.scale(1), listOf(before)) as Applied.Done).entry.id
        fun facts(id: String, at: Long, seconds: Int, title: Boolean = true) =
            Sessions.session(Play().go(seconds, 55), Sessions.scale(1), at = at, id = id).let { f -> if (title) f else f.copy(run = f.run.copy(titleId = null)) }
        val short = facts("short", 2_000, 100, title = false)
        val good = facts("good", 3_000, 600)
        now = 4_000
        assertEquals(listOf(Sessions.TITLE to id), store().testing().map { it.first to it.second.id })
        val runs = listOf(good, short).associateBy { it.run }
        assertTrue(watch(runs).followAll { runs.keys.toList() })
        val ready = store().testing().single().second
        assertEquals(Triple(State.READY, Verdict.BETTER, 1), Triple(ready.state, ready.verdict, ready.ignored))
        assertFalse("nothing new", watch(runs).followAll { runs.keys.toList() })
        store().update(Sessions.TITLE, id) { HelpTrial.next(it, TrialEvent.Keep, now) }
        assertTrue(store().testing().isEmpty())
        assertEquals("1", settings.all(Sessions.TITLE)[x])
    }

    /** A game that never opened has no session with its title: the next one that fails goes by the file of the first. */
    @Test fun aGameThatNeverNamedItselfIsFollowed() {
        settings.set(Sessions.TITLE, Sessions.scale(2))
        fun failed(id: String, at: Long) = Sessions.session(null, state = RunState.FAILED, reason = "native crash", opened = false, at = at, id = id)
            .let { f -> f.copy(run = f.run.copy(titleId = null)) }
        val first = failed("first", 500)
        val second = failed("second", 2_000)
        store().apply(Sessions.TITLE, "reset-game", mapOf(x to null, y to null), listOf(first.digest()))
        now = 3_000
        val runs = listOf(second, first).associateBy { it.run }
        assertTrue(watch(runs).followAll { runs.keys.toList() })
        assertEquals(Verdict.NOT_OPEN, store().testing().single().second.verdict)
    }

    /** The time is up as the session that answers is still closing. */
    @Test fun theTimeIsNotUpWhileASessionCloses() {
        settings.set(Sessions.TITLE, Sessions.scale(2))
        store().apply(Sessions.TITLE, "scale-1x", mapOf(x to "1", y to "1"), listOf(before))
        val played = Sessions.session(Play().go(600, 55), Sessions.scale(1), at = 2_000, id = "last")
        val open = played.copy(run = played.run.copy(state = RunState.RUNNING, endedAt = null, endReason = null))
        now += HelpTrial.MAX_AGE_MS
        val closing = listOf(open).associateBy { it.run }
        assertFalse(watch(closing).followAll { closing.keys.toList() })
        val closed = listOf(played).associateBy { it.run }
        assertTrue(watch(closed).followAll { closed.keys.toList() })
        assertEquals(Verdict.BETTER, store().testing().single().second.verdict)
    }

    @Test fun anOpenSessionIsNotJudged() {
        settings.set(Sessions.TITLE, Sessions.scale(2))
        store().apply(Sessions.TITLE, "scale-1x", Sessions.scale(1), listOf(before))
        val open = Sessions.session(Play().go(600, 55), Sessions.scale(1), at = 2_000, state = RunState.RUNNING)
        assertFalse(watch(mapOf(open.run to open)).followAll { listOf(open.run) })
        assertEquals(State.WAITING, store().testing().single().second.state)
    }
}
