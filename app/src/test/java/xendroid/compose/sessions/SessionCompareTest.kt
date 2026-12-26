package xendroid.compose.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xendroid.compose.sessions.SessionAdvice.Rule
import xendroid.compose.sessions.calibration.Play
import xendroid.compose.sessions.calibration.Sessions

/** Which sessions compare, one test per dimension, and what each rule's numbers say. */
class SessionCompareTest {
    private val x = SessionAdvice.SCALE_X
    private val y = SessionAdvice.SCALE_Y
    private val limit = SessionAdvice.FPS_LIMIT

    private val before = Sessions.session(Play().go(600, 41), Sessions.scale(2)).digest()
    private val after = Sessions.session(Play().go(600, 55), Sessions.scale(1)).digest()
    private val scale: HelpEntry = entry(Rule.SCALE_DOWN, mapOf(x to Change("2", "1"), y to Change("2", "1")), before)

    private fun entry(rule: Rule, change: Map<String, Change>, vararg base: SessionDigest): HelpEntry = HelpEntry(
        id = "e", rule = rule.id, change = change, state = State.WAITING, base = base.toList(), appliedAt = 0, updatedAt = 0)

    private fun why(now: SessionDigest, entry: HelpEntry = scale): Set<Why> = SessionCompare.mismatches(entry.base.first(), now, entry)

    @Test fun onlyTheTestedSettingMayDiffer() {
        assertEquals(emptySet<Why>(), why(after))
        assertEquals(true, SessionCompare.ranWith(scale, after))
        assertEquals("started with 2x again", false, SessionCompare.ranWith(scale, before))
        assertNull(SessionCompare.ranWith(scale, after.copy(otherSettings = null)))
        assertEquals(setOf(Why.SETTINGS), why(after.copy(otherSettings = "x")))
        assertEquals(setOf(Why.SETTINGS), why(after.copy(otherSettings = null)))
        assertEquals(setOf(Why.SETTINGS), why(after.copy(tested = after.tested + (limit to "30"))))
        assertEquals(setOf(Why.SETTINGS), why(after.copy(changedInGame = listOf("GPU|vsync"))))
        assertEquals(emptySet<Why>(), why(after.copy(changedInGame = listOf("APU|volume", "HID|vibration"))))
    }

    @Test fun theGameTheAppAndTheDriverAreTheSame() {
        assertEquals(setOf(Why.GAME), why(after.copy(gameHash = "FF")))
        assertEquals(setOf(Why.GAME), why(after.copy(gameHash = null)))
        assertEquals(setOf(Why.GAME), why(after.copy(patchesKey = "89ABCDEF")))
        assertEquals(setOf(Why.APP), why(after.copy(build = "0.6.2")))
        assertEquals(setOf(Why.DRIVER), why(after.copy(driverKey = Sessions.TURNIP.key)))
        assertEquals(setOf(Why.DRIVER), why(after.copy(driverKey = null)))
    }

    @Test fun thePaceIsTheSame() {
        assertEquals(setOf(Why.PACE), why(after.copy(fpsLimits = listOf(30))))
        assertEquals(setOf(Why.PACE), why(after.copy(fpsLimits = before.fpsLimits + 45)))
        assertEquals(setOf(Why.PACE), why(after.copy(displayHz = listOf(90))))
        assertEquals(setOf(Why.PACE), why(after.copy(generationShare = 0.8)))
        assertEquals("neither on nor off", setOf(Why.PACE), why(after.copy(generationShare = 0.2)))
        val steady = entry(Rule.STEADY_30, mapOf(limit to Change("0", "30")), before)
        val held = before.copy(fpsLimits = listOf(30), tested = before.tested + (limit to "30"))
        assertEquals("the limit is what is tested", emptySet<Why>(), why(held, steady))
    }

    @Test fun thePhoneIsAsWarm() {
        val base = before.copy(batteryStartC = 34f)
        val entry = scale.copy(base = listOf(base))
        assertEquals(emptySet<Why>(), why(after.copy(batteryStartC = 37f), entry))
        assertEquals(setOf(Why.HEAT), why(after.copy(batteryStartC = 37.5f), entry))
        assertEquals("not read", emptySet<Why>(), why(after.copy(batteryStartC = null, batteryMaxC = null), entry))
        assertEquals(setOf(Why.HEAT), why(after.copy(severeAtMinute = 4)))
        val heat = entry(Rule.HEAT, mapOf(limit to Change("0", "30")), before.copy(severeAtMinute = 4))
        assertEquals("the heat is what is tested", emptySet<Why>(), why(before.copy(tested = before.tested + (limit to "30")), heat))
    }

    /** The change took the warning away: that is no reason not to compare, once it was played past its minute. */
    @Test fun aWarningThatIsGoneCompares() {
        val hot = scale.copy(base = listOf(before.copy(severeAtMinute = 4)))
        assertEquals(emptySet<Why>(), why(after, hot))
        assertEquals("too soon to know", setOf(Why.HEAT), why(after.copy(sampledSeconds = 350), hot))
        assertEquals(setOf(Why.HEAT), why(after.copy(severeAtMinute = 4)))
    }

    /** The commonest case: the driver is set for every game, and the test turns it off in one. */
    @Test fun theSystemDriverOverAGlobalOne() {
        val test = entry(Rule.SYSTEM_DRIVER, mapOf(SessionAdvice.DRIVER to Change(null, "", Sessions.TURNIP_PATH)), before.copy(driverKey = Sessions.TURNIP.key, driverLoader = "custom"))
        assertEquals(true, SessionCompare.ranWith(test, after))
        assertEquals("started with Turnip once", false, SessionCompare.ranWith(test, after.copy(driverLoader = "custom")))
        assertEquals("it did not say which one ran", true, SessionCompare.ranWith(test, after.copy(driverLoader = null)))
        val back = entry(Rule.SYSTEM_DRIVER, mapOf(SessionAdvice.DRIVER to Change("/b.so", null, Sessions.TURNIP_PATH)), before)
        assertEquals("back to the global one", false, SessionCompare.ranWith(back, after))
    }

    /** Only what asks less of the phone can take the credit for a warning that is gone. */
    @Test fun aGoneWarningIsNotTheSoundsDoing() {
        val base = before.copy(severeAtMinute = 4)
        val sound = entry(Rule.AUDIO_BUFFER, mapOf(SessionAdvice.AUDIO_BURSTS to Change("4", "6")), base)
        assertEquals(setOf(Why.HEAT), why(before.copy(tested = before.tested + (SessionAdvice.AUDIO_BURSTS to "6")), sound))
        val cold = Sessions.session(Play().go(600, 41), Sessions.scale(2), id = "cold")
        val hot = Sessions.session(Play().go(300, 41).go(300, 41, heat = 3), Sessions.scale(2), earlier = listOf(cold.digest()))
        assertEquals("one with the warning, one without", 1, SessionCompare.base(hot).size)
    }

    /** Said of the driver alone, and only of two sessions that tell a pace. */
    @Test fun slowerIsSaidOfTwoRealSessions() {
        val fell = before.copy(medianFps = 60, lowFps = 58)
        val test = entry(Rule.SYSTEM_DRIVER, mapOf(SessionAdvice.DRIVER to Change("/a.so", "")), fell).copy(verdict = Verdict.BETTER, result = before.copy(medianFps = 30, lowFps = 28))
        assertTrue(SessionCompare.slower(test))
        assertFalse("fell in the menus", SessionCompare.slower(test.copy(base = listOf(fell.copy(sampledSeconds = 40)))))
        assertFalse("another limit", SessionCompare.slower(test.copy(result = test.result!!.copy(fpsLimits = listOf(30)))))
        assertFalse("it did not open at all before", SessionCompare.slower(test.copy(rule = Rule.RESET_GAME.id)))
        assertFalse("it closed again", SessionCompare.slower(test.copy(verdict = Verdict.SAME)))
    }

    @Test fun theSessionShownIsTheOneTheAnswerWasHeldAgainst() {
        val test = entry(Rule.SCALE_DOWN, emptyMap(), before).copy(base = listOf(42, 45, 38).map { before.copy(medianFps = it) })
        assertEquals(listOf(45, 38), listOf(51, 30).map { SessionCompare.heldAgainst(test.copy(result = after.copy(medianFps = it)))!!.medianFps })
    }

    /** "Go on" is for what may come out another way. */
    @Test fun whatStaysDifferentIsNotWaitedFor() {
        fun stuck(why: Why, result: SessionDigest?) = SessionCompare.stuck(entry(Rule.SCALE_DOWN, emptyMap(), before).copy(why = listOf(why), result = result))
        assertEquals(listOf(true, true, true), listOf(stuck(Why.DRIVER, after), stuck(Why.SETTINGS, after.copy(otherSettings = "x")), stuck(Why.SETTINGS, null)))
        assertEquals(listOf(false, false), listOf(stuck(Why.SETTINGS, after.copy(changedInGame = listOf("GPU|vsync"))), stuck(Why.TIME, null)))
    }

    @Test fun aBaseOfTwoPacesIsNotTested() {
        val rule = Rule.SCALE_DOWN.id
        assertEquals("another version of the app", false, SessionCompare.canTest(rule, before.copy(build = "0.6.0"), "0.6.1"))
        assertEquals("its patches could not be read", false, SessionCompare.canTest(rule, before.copy(patchesKey = null), "0.6.1"))
        assertEquals("the driver is what changes", listOf(false, true), listOf(rule, Rule.SYSTEM_DRIVER.id).map { SessionCompare.canTest(it, before.copy(driverKey = null), "0.6.1") })
        assertEquals("from before the pace was recorded", false, SessionCompare.canTest(rule, before.copy(displayHz = emptyList()), "0.6.1"))
        assertEquals("started with options for one time", false, SessionCompare.canTest(rule, before.copy(oneTime = true), "0.6.1"))
        assertEquals(true, SessionCompare.canTest(rule, before, "0.6.1"))
        assertEquals(false, SessionCompare.canTest(rule, before.copy(displayHz = listOf(120, 60)), "0.6.1"))
        assertEquals(false, SessionCompare.canTest(rule, before.copy(fpsLimits = listOf(30, 60)), "0.6.1"))
        assertEquals(false, SessionCompare.canTest(rule, before.copy(generationShare = 0.3), "0.6.1"))
        assertEquals("closing has no pace", true, SessionCompare.canTest(Rule.SYSTEM_DRIVER.id, before.copy(displayHz = listOf(120, 60), playedMs = 60_000), "0.6.1"))
    }

    @Test fun howLongIsLeftDependsOnTheRule() {
        fun left(rule: Rule, base: SessionDigest, cleanMs: Long = 0) = SessionCompare.leftMs(entry(rule, emptyMap(), base).copy(cleanMs = cleanMs))?.div(60_000)
        assertEquals(5L, left(Rule.SCALE_DOWN, before))
        assertEquals(240L, left(Rule.SYSTEM_DRIVER, before.copy(playedMs = 120 * 60_000L)))
        assertEquals(4L, left(Rule.MEMORY, before.copy(playedMs = 60_000), cleanMs = 6 * 60_000))
        assertEquals(64L, left(Rule.HEAT, before.copy(severeAtMinute = 40)))
        assertEquals("under that a cool session is not compared", 32L, left(Rule.SCALE_DOWN, before.copy(severeAtMinute = 20)))
        assertNull(left(Rule.RESET_GAME, before))
    }

    @Test fun aDriverTestComparesWithAnotherDriver() {
        val crash = Sessions.session(Play().go(120, 50), mapOf(SessionAdvice.DRIVER to Sessions.TURNIP_PATH), state = RunState.FAILED, driver = Sessions.TURNIP).digest()
        val now = Sessions.session(Play().go(120, 50)).digest()
        val test = entry(Rule.SYSTEM_DRIVER, mapOf(SessionAdvice.DRIVER to Change(Sessions.TURNIP_PATH, "")), crash)
        assertEquals(emptySet<Why>(), why(now, test))
        assertEquals(true, SessionCompare.ranWith(test, now))
        assertEquals(false, SessionCompare.ranWith(test, crash))
    }

    @Test fun theScaleNeedsMoreThanChance() {
        fun judge(fps: Int, vararg base: Int) = SessionCompare.judge(scale.copy(base = base.map { before.copy(medianFps = it) }), after.copy(medianFps = fps))
        assertEquals(Verdict.BETTER, judge(48, 40))
        assertEquals("under 20%", Verdict.SAME, judge(47, 40))
        assertEquals("under 3 FPS", Verdict.SAME, judge(12, 10))
        assertEquals(Verdict.WORSE, judge(32, 40))
        assertEquals("the base itself varies by 10", Verdict.SAME, judge(48, 35, 40, 45))
        assertEquals(Verdict.BETTER, judge(54, 35, 40, 45))
        assertEquals("above the lucky ones, not above the session it came from", Verdict.SAME, judge(43, 42, 30, 31))
        assertEquals(Verdict.SAME, judge(29, 30, 41, 42))
    }

    @Test fun aSteady30IsCountedByItsSeconds() {
        val base = before.copy(shareNearMedian = 0.40, lowFps = 38)
        val test = entry(Rule.STEADY_30, mapOf(limit to Change("0", "30")), base)
        fun judge(share: Double, low: Int) = SessionCompare.judge(test, before.copy(shareNearMedian = share, lowFps = low))
        assertEquals("a low of 29 under a limit of 30 is not a fall from 38", Verdict.BETTER, judge(0.90, 29))
        assertEquals(Verdict.SAME, judge(0.60, 29))
        assertEquals(Verdict.BETTER, judge(0.72, 29))
        assertEquals(Verdict.WORSE, judge(0.90, 27))
        assertEquals(Verdict.WORSE, judge(0.08, 30))
    }

    @Test fun audioIsCountedByItsLosses() {
        val test = entry(Rule.AUDIO_BUFFER, mapOf(SessionAdvice.AUDIO_BURSTS to Change("4", "6")), before.copy(concealedPerThousand = 8.0))
        fun judge(lost: Double?) = SessionCompare.judge(test, before.copy(concealedPerThousand = lost))
        assertEquals(listOf(Verdict.BETTER, Verdict.SAME, Verdict.WORSE, null), listOf(judge(4.0), judge(5.0), judge(16.0), judge(null)))
    }

    @Test fun lessHeatNeedsALongerSession() {
        val hot = entry(Rule.HEAT, mapOf(limit to Change("0", "30")), before.copy(severeAtMinute = 10))
        fun judge(at: Int?, minutes: Int) = SessionCompare.judge(hot, before.copy(severeAtMinute = at, sampledSeconds = minutes * 60))
        assertNull("too short to say", judge(null, 12))
        assertEquals(Verdict.BETTER, judge(null, 16))
        assertEquals(listOf(Verdict.WORSE, Verdict.SAME, Verdict.BETTER), listOf(judge(6, 30), judge(12, 30), judge(16, 30)))
        assertEquals("a minute or two sooner is the same", Verdict.SAME, judge(8, 30))
        val early = hot.copy(base = listOf(before.copy(severeAtMinute = 2)))
        assertEquals("minutes are cut short: 2:59 and 3:00", Verdict.SAME, SessionCompare.judge(early, before.copy(severeAtMinute = 3, sampledSeconds = 1800)))
        val warm = entry(Rule.HEAT, hot.change, before.copy(severeAtMinute = null, batteryStartC = 34f, batteryMaxC = 44f))
        fun rise(to: Float, seconds: Int = 600) = SessionCompare.judge(warm, before.copy(severeAtMinute = null, batteryStartC = 34f, batteryMaxC = to, sampledSeconds = seconds))
        assertEquals(listOf(Verdict.BETTER, Verdict.SAME, null), listOf(rise(42f), rise(43f), rise(40f, 400)))
        fun late(at: Int) = SessionCompare.judge(warm, before.copy(severeAtMinute = at, batteryStartC = 33f, batteryMaxC = 45f, sampledSeconds = 3600))
        assertEquals("no warning in 10 min, then one at minute 3, 8 or 50", listOf(Verdict.WORSE, Verdict.SAME, Verdict.SAME), listOf(late(3), late(8), late(50)))
        assertEquals("it started warmer and ended hotter", Verdict.SAME,
            SessionCompare.judge(warm, before.copy(severeAtMinute = null, batteryStartC = 36.5f, batteryMaxC = 44.5f, sampledSeconds = 600)))
    }

    @Test fun notClosingNeedsTime() {
        val test = entry(Rule.SYSTEM_DRIVER, mapOf(SessionAdvice.DRIVER to Change("a", "")), before.copy(playedMs = 8 * 60_000))
        assertNull(SessionCompare.judge(test, after, cleanMs = 15 * 60_000))
        assertEquals(Verdict.BETTER, SessionCompare.judge(test, after, cleanMs = 16 * 60_000))
        assertNull("ten minutes at least", SessionCompare.judge(test.copy(base = listOf(before.copy(playedMs = 60_000))), after, cleanMs = 9 * 60_000))
    }

    @Test fun theBaseIsTheSessionAndThoseLikeIt() {
        val short = before.copy(runId = "short", sampledSeconds = 100)
        val other = before.copy(runId = "other", build = "0.6.0")
        val like = (1..3).map { before.copy(runId = "like$it") }
        val facts = Sessions.session(Play().go(600, 41), Sessions.scale(2), earlier = listOf(short, other) + like)
        assertEquals(listOf("now", "like1", "like2"), SessionCompare.base(facts).map { it.runId })
    }

    /** Without what it is judged by, a change is applied with no test. */
    @Test fun aTestNeedsABaseItCanBeComparedWith() {
        assertTrue(SessionCompare.canTest(Rule.SCALE_DOWN.id, before, "0.6.1"))
        for (d in listOf(before.copy(gameHash = null), before.copy(driverKey = null), before.copy(otherSettings = null), before.copy(sampledSeconds = 299),
            before.copy(medianFps = null), before.copy(changedInGame = listOf("GPU|vsync")))) assertFalse(SessionCompare.canTest(Rule.SCALE_DOWN.id, d, "0.6.1"))
        assertFalse(SessionCompare.canTest(Rule.PIPELINES.id, before, "0.6.1"))
        assertFalse(SessionCompare.canTest(Rule.AUDIO_BUFFER.id, before.copy(concealedPerThousand = 0.0), "0.6.1"))
        assertTrue(SessionCompare.canTest(Rule.RESET_GAME.id, before.copy(opened = false, gameHash = null), "0.6.1"))
        assertFalse("it opened: nothing to try", SessionCompare.canTest(Rule.RESET_GAME.id, before, "0.6.1"))
    }
}
