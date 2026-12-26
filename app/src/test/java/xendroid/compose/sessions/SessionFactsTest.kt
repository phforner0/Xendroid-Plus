package xendroid.compose.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xendroid.compose.driver.DriverIdentity

/** What a session's own records say, and what they do not. */
class SessionFactsTest {
    private val scale2x = listOf("GPU|draw_resolution_scale_x = 2 (default 1) · this game", "GPU|draw_resolution_scale_y = 2 (default 1)")

    private fun run(id: String = "r1", settings: List<String>? = emptyList(), perf: RunPerformance? = null, startedAt: Long = 1_000_000,
                    title: String? = "4D5307E6", path: String = "/games/a.iso", state: RunState = RunState.ENDED, reason: String? = null) =
        SessionRun(runId = id, state = state, launchSource = "library", gamePath = path, buildVersion = "v1", pid = 1, startedAt = startedAt,
            titleId = title, runningAt = startedAt, lastSeenAt = startedAt + 600_000, endedAt = startedAt + 600_000, endReason = reason,
            performance = perf, changedSettings = settings)

    /** [fps]: seconds at each FPS. */
    private fun perf(vararg fps: Pair<Int, Int>, limits: List<Int> = listOf(60), generation: Int = 0) = RunPerformance(
        fpsHistogram = fps.toMap().let { by -> List(by.keys.max() + 1) { by[it] ?: 0 } }, fpsLimits = limits, frameGenerationSeconds = generation)

    private fun log(vararg events: Pair<String, String>) =
        RunEventLog(events = events.mapIndexed { i, (kind, detail) -> RunEvent(i * 60_000L, kind, detail) })

    @Test fun whatRanWinsOverWhatIsSaved() {
        val facts = SessionFacts(run(settings = scale2x + listOf("GPU|framerate_limit = 0 (default 60)",
            "Vulkan|turnip_debug = \"sysmem,nolrz\" (default \"sysmem\") · this game", "Display|x = \"a \\\"b\\\"\" (default \"\")")))
        assertEquals("2", facts.effective(SessionAdvice.SCALE_X))
        assertEquals("2", facts.effective(SessionAdvice.SCALE_Y))
        assertEquals("0", facts.effective(SessionAdvice.FPS_LIMIT))
        assertEquals("sysmem,nolrz", facts.effective("Vulkan|turnip_debug"))
        assertEquals("a \"b\"", facts.effective("Display|x"))
    }

    @Test fun aMissingLineIsTheCoresDefault() {
        val facts = SessionFacts(run())
        assertEquals("1", facts.effective(SessionAdvice.SCALE_X))
        assertEquals("60", facts.effective(SessionAdvice.FPS_LIMIT))
        assertEquals("", facts.effective(SessionAdvice.DRIVER))
        assertEquals("true", facts.effective("GPU|async_shader_compilation"))
        // The core's, not the settings screen's (4): automatic.
        assertEquals("-1", facts.effective(SessionAdvice.PIPELINE_THREADS))
    }

    @Test fun whatTheListCannotSayIsNotRecorded() {
        assertNull(SessionFacts(run(settings = null)).effective(SessionAdvice.SCALE_X))
        val cut = SessionFacts(run(settings = scale2x + "(more settings changed, not listed)"))
        assertEquals("2", cut.effective(SessionAdvice.SCALE_X))
        assertNull(cut.effective(SessionAdvice.FPS_LIMIT))
        val facts = SessionFacts(run(settings = listOf("Vulkan|vulkan_lib_path = (a path)", "A|long = \"${"x".repeat(79)}... (default \"\")")))
        assertEquals(SessionFacts.A_PATH, facts.effective(SessionAdvice.DRIVER))
        assertNull(facts.effective("A|long"))
        assertNull(facts.effective("Storage|mount_cache"))      // that section is never listed
        assertNull(facts.effective("GPU|nobody_knows_this"))
    }

    @Test fun pixelShareForEveryScale() {
        assertEquals("1/4", SessionFacts.pixelShare(2, 2))
        assertEquals("1/9", SessionFacts.pixelShare(3, 3))
        assertEquals("1/2", SessionFacts.pixelShare(2, 1))
        assertEquals("1/6", SessionFacts.pixelShare(2, 3))
        assertNull(SessionFacts.pixelShare(1, 1))
    }

    @Test fun aSteady30GameHasATargetOf30() {
        val facts = SessionFacts(run(perf = perf(30 to 1700, 31 to 60, 60 to 40)))
        assertEquals(30, facts.naturalRate)
        assertEquals(30, facts.target)
        assertTrue(facts.steadyNear30)
        // A tenth of the time in menus at 60: the pace is that of the rest, and the 60 is not quoted.
        val menus = SessionFacts(run(perf = perf(30 to 900, 60 to 100)))
        assertEquals(30, menus.naturalRate)
        assertTrue(menus.steadyNear30)
        assertEquals(30, menus.sustainedFps)
        assertEquals(30, SessionFacts(run(perf = perf(27 to 700, 60 to 300))).sustainedFps ?: 30)
        // Slow for a third of the time is a 60 game all the same.
        assertEquals(60, SessionFacts(run(perf = perf(30 to 300, 45 to 600))).naturalRate)
    }

    @Test fun whatItDidAt1xSaysThePaceOfAGameSlowAt2x() {
        fun at(id: String, fps: Int, seconds: Int, settings: List<String>) = run(id, perf = perf(fps to seconds), startedAt = 1, settings = settings)
        val slow = run(perf = perf(26 to 1800), settings = scale2x)
        val before = List(3) { at("s$it", 26, 1800, scale2x) }
        assertEquals(30, SessionFacts.of(slow, before).naturalRate)
        assertEquals(60, SessionFacts.of(slow, before + at("one", 58, 900, emptyList())).naturalRate)
        assertEquals("nor are some minutes, mostly of menus", 30,
            SessionFacts.of(slow, listOf(run("one", perf = perf(60 to 250, 30 to 150), startedAt = 1))).naturalRate)
        assertEquals("a minute at 1x is a menu", 30, SessionFacts.of(slow, before + at("one", 58, 70, emptyList())).naturalRate)
        assertEquals(30, SessionFacts.of(slow, before + at("one", 30, 900, emptyList())).naturalRate)
    }

    @Test fun aSessionBeforeWithNoKnownLimitSaysNothingOfThePace() {
        val slow = run(perf = perf(28 to 600))
        fun before(settings: List<String>?) = List(3) { run("b$it", perf = perf(30 to 3600, limits = emptyList()), startedAt = 1L + it, settings = settings) }
        val fast = run("fast", perf = perf(58 to 900), startedAt = 9)
        assertEquals("held at 30, by what it booted with", 60, SessionFacts.of(slow, before(listOf("GPU|framerate_limit = 30 (default 60)")) + fast).naturalRate)
        assertEquals("not known", 60, SessionFacts.of(slow, before(null) + fast).naturalRate)
        assertEquals(30, SessionFacts.of(slow, before(emptyList()) + fast).naturalRate)
    }

    @Test fun aFilmsPaceIsAPlateau() {
        for (fps in listOf(24, 25, 30)) assertTrue("$fps", SessionFacts(run(perf = perf(60 to 800, fps - 1 to 200, fps to 700, fps + 1 to 200))).onAPlateau)
        assertTrue("23.976", SessionFacts(run(perf = perf(60 to 400, 23 to 100, 24 to 900))).onAPlateau)
        for (fps in listOf(20, 21, 27, 40, 46)) assertFalse("$fps", SessionFacts(run(perf = perf(fps - 1 to 300, fps to 400, fps + 1 to 300))).onAPlateau)
        assertFalse("around 26 is no pace", SessionFacts(run(perf = perf(*(22..30).map { it to 100 }.toTypedArray()))).onAPlateau)
    }

    @Test fun earlierSessionsShowWhatTheGameCanDo() {
        val slow = run(perf = perf(28 to 600))
        assertEquals(30, SessionFacts(slow).naturalRate)
        val fast = run("r0", perf = perf(58 to 600), startedAt = 1)
        val facts = SessionFacts.of(slow, listOf(slow, fast))
        assertEquals(60, facts.naturalRate)
        assertEquals(58, facts.sustainedFps)
        // Held at 30 by a limit: it says nothing of the game's own pace.
        val held = List(5) { run("h$it", perf = perf(30 to 3600, limits = listOf(30)), startedAt = 1L + it) }
        assertEquals(60, SessionFacts.of(run(perf = perf(45 to 600)), held).naturalRate)
    }

    @Test fun theTargetIsTheLowestLimitSeen() {
        assertEquals(30, SessionFacts(run(perf = perf(30 to 300, 60 to 300, limits = listOf(60, 30), generation = 300))).target)
        assertEquals(30, SessionFacts(run(perf = perf(30 to 300, 60 to 300, limits = listOf(30, 0)))).target)
        assertEquals(60, SessionFacts(run(perf = perf(45 to 600, limits = listOf(0)))).target)      // no limit: the console's own 60
        assertEquals(60, SessionFacts(run(perf = perf(45 to 600, limits = listOf(120)))).target)
        // A record from before the limits were measured: the one it booted with.
        assertEquals(40, SessionFacts(run(settings = listOf("GPU|framerate_limit = 40 (default 60)"), perf = perf(36 to 600, limits = emptyList()))).target)
    }

    @Test fun onlyTheLastLifecycleEventSaysWhereItWas() {
        assertEquals(true, SessionFacts(run(), log("lifecycle" to "foreground", "lifecycle" to "background", "memory" to "trim 80")).inBackground)
        assertEquals(false, SessionFacts(run(), log("lifecycle" to "background", "lifecycle" to "foreground", "surface" to "background")).inBackground)
        assertNull(SessionFacts(run(), log("thermal" to "light")).inBackground)
        assertNull(SessionFacts(run()).inBackground)
    }

    @Test fun signal9IsUnknownWhereThePhoneCannotTell() {
        val memory = run(state = RunState.INTERRUPTED, reason = "killed by the system for memory")
        assertEquals(OutsideKill.MEMORY, SessionFacts(memory).outsideKill)
        val nine = run(state = RunState.INTERRUPTED, reason = "killed (signal 9)")
        assertEquals(OutsideKill.UNTOLD, SessionFacts(nine, memoryKillsTold = false).outsideKill)
        assertNull(SessionFacts(nine, memoryKillsTold = true).outsideKill)
        assertNull(SessionFacts(nine).outsideKill)               // nobody asked the phone
        assertNull(SessionFacts(run(state = RunState.INTERRUPTED, reason = "killed (signal 15)"), memoryKillsTold = false).outsideKill)
        assertNull(SessionFacts(run(state = RunState.INTERRUPTED, reason = "stopped by the user"), memoryKillsTold = false).outsideKill)
    }

    @Test fun theDigestHoldsAllAComparisonNeeds() {
        val driver = DriverIdentity(vendorId = "0x5143", deviceId = "0x1", driverVersion = "1", api = "1.3", driverName = "Turnip",
            uuid = "00", loader = "custom", library = "libvulkan_freedreno.so")
        val p = perf(20 to 15, 31 to 100, 33 to 185, generation = 150).copy(
            frameTimeHistogramMs = List(41) { if (it == 40) 10L else if (it == 30) 90L else 0L },
            slowFrames = 12, audioBlocksAfterStart = 2000, audioConcealedAfterStart = 30, batteryStartC = 31f, batteryMaxC = 40f, displayHz = listOf(120))
        val r = run(settings = scale2x + "APU|volume = 50 (default 100)", perf = p)
            .copy(driver = driver, moduleHashes = listOf("AA", "BB"), patchesKey = "0123abcd", opened = true, changedInGame = listOf("GPU|framerate_limit"))
        val d = SessionFacts(r, log("lifecycle" to "foreground", "thermal" to "light", "thermal" to "severe", "lifecycle" to "background")).digest()
        assertEquals(listOf("r1", "v1", driver.key, "custom", driver.label, "AA", "0123abcd"),
            listOf(d.runId, d.build, d.driverKey, d.driverLoader, d.driverLabel, d.gameHash, d.patchesKey))
        assertEquals("2", d.tested[SessionAdvice.SCALE_X])
        assertEquals("60", d.tested[SessionAdvice.FPS_LIMIT])
        assertEquals(listOf<Int?>(33, 20, 41, 300), listOf(d.medianFps, d.lowFps, d.p99Ms, d.sampledSeconds))
        assertEquals(1.0, d.shareUpTo33!!, 1e-9)
        assertEquals(285 / 300.0, d.shareNearMedian!!, 1e-9)
        assertEquals(12 * 60 / 240.0, d.slowPerMinute!!, 1e-9)
        assertEquals(15.0, d.concealedPerThousand!!, 1e-9)
        assertEquals(0.5, d.generationShare, 1e-9)
        assertEquals(2, d.severeAtMinute)
        assertTrue(d.inBackground && d.opened == true && d.changedInGame == listOf("GPU|framerate_limit"))
        assertEquals("ten minutes open, half of them measured with a picture", 300_000L, d.playedMs)
        assertEquals("twenty more with the screen locked", 300_000L, SessionFacts(r.copy(endedAt = r.endedAt!! + 1_200_000), null).digest().playedMs)
        assertEquals("never measured", 1_800_000L, SessionFacts(r.copy(endedAt = r.endedAt!! + 1_200_000, performance = null), null).digest().playedMs)
    }

    @Test fun aRecordFromAnEarlierVersionIsNotMeasuredNeverZero() {
        val old = run(settings = null, perf = perf(30 to 600)).copy(changedInGame = null)
        val d = SessionFacts(old).digest()
        assertNull(d.otherSettings)
        assertNull(d.slowPerMinute)
        assertNull(d.concealedPerThousand)
        assertNull(d.opened)
        assertTrue(d.tested.values.all { it == null })
        val nothing = SessionFacts(old.copy(performance = null)).digest()
        assertNull(nothing.medianFps)
        assertNull(nothing.shareUpTo33)
        assertNull(SessionFacts(old.copy(performance = null)).sustainedFps)
    }

    @Test fun theOtherSettingsAreOneKeyThatVolumeControlsAndTestsLeaveAlone() {
        fun key(vararg lines: String) = SessionFacts(run(settings = lines.toList())).digest().otherSettings
        val base = key("Vulkan|turnip_debug = \"\" (default \"sysmem\")")
        assertEquals(base, key("Vulkan|turnip_debug = \"\" (default \"sysmem\") · this game", "APU|volume = 50 (default 100)",
            "HID|show_touch_overlay = false (default true)", "GPU|framerate_limit = 30 (default 60)"))
        assertNotEquals(base, key("Vulkan|turnip_debug = \"nolrz\" (default \"sysmem\")"))
        assertNotEquals(base, key())
        // Every setting a suggestion may write is compared by itself, never in this key.
        assertEquals(base, key("Vulkan|turnip_debug = \"\" (default \"sysmem\")", "GPU|async_shader_compilation = false (default true)"))
        assertEquals("false", SessionFacts(run(settings = listOf("GPU|async_shader_compilation = false (default true)"))).digest().tested[SessionAdvice.ASYNC_SHADERS])
        assertNull(key("A|b = 1 (default 0)", "(more settings changed, not listed)"))
        assertTrue(SessionFacts.neverMeasured("HID|left_stick_deadzone_percentage") && SessionFacts.neverMeasured("APU|volume"))
        assertFalse(SessionFacts.neverMeasured("APU|apu_aaudio_buffer_bursts"))
    }

    @Test fun theHeatWarningMayComeFromTheStripAlone() {
        val strip = SessionStrip(bucketSeconds = 20, fps = List(10) { 30 }, thermal = listOf(0, 0, 1, 2, 2, 2, 3, 3, 4, 0))
        assertEquals(2, SessionFacts(run(), RunEventLog(dropped = 90), strip).digest().severeAtMinute)
        assertNull(SessionFacts(run(), log("thermal" to "moderate")).digest().severeAtMinute)
    }

    @Test fun theDigestKeepsNoPath() {
        val d = SessionFacts(run(state = RunState.FAILED, reason = "fatal error: cannot open /storage/emulated/0/Games/Private.iso")).digest()
        assertFalse(d.toString(), "Private" in d.toString())
        assertEquals("killed by the system for memory",
            SessionFacts(run(state = RunState.INTERRUPTED, reason = "killed by the system for memory")).digest().endReason)
    }

    @Test fun earlierSessionsAreTheTitlesLastTenFinished() {
        val now = run("now", startedAt = 100)
        val runs = List(12) { run("r$it", startedAt = 50L - it) } + run("later", startedAt = 200) + now +
            run("open", startedAt = 99, state = RunState.RUNNING) + run("other", startedAt = 98, title = "00000001") + run("lower", startedAt = 97, title = "4d5307e6")
        val read = mutableListOf<String>()
        val facts = SessionFacts.of(now, runs, events = { read += it; null })
        assertEquals(listOf("lower") + List(9) { "r$it" }, facts.earlier.map { it.runId })
        assertEquals(listOf("now") + facts.earlier.map { it.runId }, read)
        // It died before the core named the title: the same file is the same game.
        val early = run("early", startedAt = 100, title = null, path = "/games/b.iso")
        assertEquals(listOf("b"), SessionFacts.of(early, runs + run("b", startedAt = 10, path = "/games/b.iso")).earlier.map { it.runId })
    }
}
