package xendroid.compose.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xendroid.compose.sessions.SessionAdvice.Game
import xendroid.compose.sessions.SessionAdvice.Guard
import xendroid.compose.sessions.SessionAdvice.Rule
import xendroid.compose.sessions.calibration.Play
import xendroid.compose.sessions.calibration.Sessions
import xendroid.compose.sessions.calibration.Sessions.asOf060
import xendroid.compose.sessions.calibration.Sessions.crash
import xendroid.compose.sessions.calibration.Sessions.saved
import xendroid.compose.sessions.calibration.Sessions.scale
import xendroid.compose.sessions.calibration.Sessions.session

/** The end-of-session suggestions, rule by rule, and what keeps them quiet. All together: calibration/. */
class SessionAdviceTest {
    private val turnip = mapOf(SessionAdvice.DRIVER to Sessions.TURNIP_PATH)
    private val limit60 = mapOf(SessionAdvice.FPS_LIMIT to "60")
    private fun game(vararg settings: Map<String, String>, guard: Guard = Guard.IDLE, tried: List<Tried> = emptyList()): Game {
        val own = settings.fold(emptyMap<String, String>()) { a, b -> a + b }
        return Game(own.keys, saved(own), guard, tried)
    }

    private fun rules(facts: SessionFacts, game: Game = game()) = SessionAdvice.of(facts, game).map { it.rule }
    private fun failed(play: Play?, reason: String = "native crash", stack: NativeBacktrace? = null, earlier: List<SessionDigest> = emptyList(), opened: Boolean = true) =
        session(play, turnip, RunState.FAILED, reason, Sessions.TURNIP, stack, opened, earlier = earlier)
    private val inDriver = crash("libc.so (memcpy+8)", "libvulkan_freedreno.so (tu_CmdDraw+4)")
    private val inCore = crash("libe.so (_ZN2xe3gpu6vulkan23VulkanCommandProcessor13IssueDrawEv+40) (BuildId: deadbeefcafe)", "libvulkan_freedreno.so (x+4)")
    private fun tenMinutes(fps: Int = 60) = Play().go(600, fps)

    // ---- errors ----

    @Test fun aCrashInsideTheDriverSuggestsThePhonesOwn() {
        val finding = SessionAdvice.of(failed(tenMinutes(), stack = inDriver), game(turnip)).single()
        assertEquals(Rule.SYSTEM_DRIVER, finding.rule)
        assertEquals(Certainty.LIKELY, finding.certainty)
        assertEquals(mapOf(SessionAdvice.DRIVER to ""), finding.values)
        assertEquals(listOf(Evidence("adv_r_driver_crash", listOf("Turnip Mesa 25.1.0"))), finding.evidence)
        // On the phone's own there is nothing to switch to, and it may have been left behind already.
        val own = session(tenMinutes(), state = RunState.FAILED, reason = "native crash", crash = crash("vulkan.adreno.so (x+4)"))
        assertTrue(rules(own).isEmpty())
        assertTrue(rules(failed(tenMinutes(), stack = inDriver), game()).isEmpty())
    }

    @Test fun aCrashInsideTheEmulatorDoesNotBlameTheDriver() {
        for (facts in listOf(failed(tenMinutes(), stack = inCore), failed(tenMinutes(), "native crash: SIGSEGV, fault address 0x0, pc libe.so+0x1234"),
            failed(tenMinutes(), stack = crash("memfd:xenia_code_cache_1 (deleted)")))) {
            val finding = SessionAdvice.of(facts, game(turnip)).single()
            assertEquals(Rule.CRASH, finding.rule)
            assertEquals(Certainty.PROVEN, finding.certainty)
            assertTrue(finding.values.isEmpty())
        }
    }

    @Test fun aCrashNobodyPlacedIsATestNotAnAccusation() {
        val finding = SessionAdvice.of(failed(tenMinutes()), game(turnip)).single()
        assertEquals(Rule.SYSTEM_DRIVER to Certainty.UNKNOWN, finding.rule to finding.certainty)
        assertEquals("adv_r_crash_unknown", finding.evidence.single().text)
    }

    @Test fun noDriverAnswersForMemoryThatRanOut() {
        for (message in listOf("internal map failure (error desc=Out of memory)", "internal map failure (NO MEMORY) requesting 72KB", "out of memory trying to allocate 80 bytes")) {
            val stack = NativeBacktrace(signal = "SIGABRT", abortMessage = "Scudo ERROR: $message")
            assertEquals(message, emptyList<Rule>(), rules(failed(tenMinutes(), stack = stack), game(turnip)))
        }
        // The allocator's own functions say it as well as its message.
        for (function in listOf("scudo::reportMapError(unsigned long)", "scudo::dieOnMapUnmapError(unsigned long)", "_ZN5scudo17reportOutOfMemoryEm",
            "__dl__ZN15BionicAllocator10alloc_mmapEmm")) {
            val stack = crash("libc.so (abort+168)", "libc.so ($function+4)", "libvulkan_freedreno.so (x+4)")
            assertEquals(function, emptyList<Rule>(), rules(failed(tenMinutes(), stack = stack), game(turnip)))
        }
    }

    @Test fun aBrokenHeapMayBeTheDriversAndTheTextDoesNotDenyTheStack() {
        val told = crash("libc.so (abort+168)", "libc.so (scudo::reportHeaderCorruption(scudo::AllocatorAction, void*)+4)", "libe.so (x+4)")
        for (stack in listOf(told, NativeBacktrace(abortMessage = "Scudo ERROR: corrupted chunk header at address 0x7a"), crash("libart.so (nterp_helper+4)"))) {
            val finding = SessionAdvice.of(failed(tenMinutes(), stack = stack), game(turnip)).single()
            assertEquals(Rule.SYSTEM_DRIVER to Certainty.UNKNOWN, finding.rule to finding.certainty)
            assertEquals("adv_r_crash_elsewhere", finding.evidence.single().text)
        }
        // Nothing in the stack says where: that is what the text says.
        for (stack in listOf(crash("libc.so (abort+168)"), crash("<unknown>"))) {
            assertEquals("adv_r_crash_unknown", SessionAdvice.of(failed(tenMinutes(), stack = stack), game(turnip)).single().evidence.single().text)
        }
    }

    @Test fun aJumpToNowhereIsNotProvenToBeTheGames() {
        val finding = SessionAdvice.of(failed(tenMinutes(), stack = crash("<unknown>", "libvulkan_freedreno.so (tu_CmdDraw+40)")), game(turnip)).single()
        assertEquals(Rule.SYSTEM_DRIVER to Certainty.LIKELY, finding.rule to finding.certainty)
    }

    @Test fun aLostGpuOnACustomDriverIsPossible() {
        for (reason in listOf("GPU device lost (VK_ERROR_DEVICE_LOST, exit 86)", GpuLossReport.REASON, "fatal error: GPU device lost")) {
            val finding = SessionAdvice.of(failed(tenMinutes(), reason), game(turnip)).single()
            assertEquals(Rule.SYSTEM_DRIVER to Certainty.POSSIBLE, finding.rule to finding.certainty)
        }
        assertTrue(rules(session(tenMinutes(), state = RunState.FAILED, reason = GpuLossReport.REASON)).isEmpty())
    }

    @Test fun aLostGpuOnACustomDriverIsLikelyTheSecondTime() {
        val before = failed(tenMinutes(), GpuLossReport.REASON).digest()
        val fine = session(tenMinutes(), turnip, driver = Sessions.TURNIP).digest()
        fun certainty(earlier: List<SessionDigest>) = SessionAdvice.of(failed(tenMinutes(), GpuLossReport.REASON, earlier = earlier), game(turnip)).single().certainty
        assertEquals(Certainty.LIKELY, certainty(listOf(fine, fine, fine, before)))
        assertEquals("six sessions ago", Certainty.POSSIBLE, certainty(listOf(fine, fine, fine, fine, before)))
        assertEquals("another driver's", Certainty.POSSIBLE, certainty(listOf(before.copy(driverKey = Sessions.TURNIP_NEWER.key))))
    }

    @Test fun whatWeighsForTheDriver() {
        val hour = session(Play().go(3600, 60), turnip, driver = Sessions.TURNIP).digest()
        val doubted = SessionAdvice.of(failed(tenMinutes(), stack = inDriver, earlier = listOf(hour)), game(turnip)).single()
        assertEquals(Certainty.POSSIBLE, doubted.certainty)
        assertEquals(Evidence("adv_a_driver_clean", listOf("60")), doubted.against)
        // Closed by Android once it had left the screen: it ran clean all the same. On screen it did not.
        fun half(play: Play) = session(play, turnip, RunState.INTERRUPTED, OutsideKill.MEMORY_REASON, Sessions.TURNIP).digest()
        fun with(earlier: List<SessionDigest>) = SessionAdvice.of(failed(tenMinutes(), stack = inDriver, earlier = earlier), game(turnip)).single().certainty
        assertEquals(Certainty.POSSIBLE, with(List(2) { half(Play().go(2400, 60).background()) }))
        assertEquals(Certainty.LIKELY, with(List(2) { half(Play().go(2400, 60)) }))
        // It fell on the phone's own driver too.
        val onOwn = session(tenMinutes(), state = RunState.FAILED, reason = "native crash").digest()
        assertTrue(rules(failed(tenMinutes(), stack = inDriver, earlier = listOf(onOwn)), game(turnip)).isEmpty())
        // A crash on the way out of a finished session is not one of the game's.
        assertTrue(rules(failed(tenMinutes(), stack = inDriver).let { it.copy(run = it.run.copy(state = RunState.ENDED)) }, game(turnip)).isEmpty())
    }

    @Test fun notOpeningWithValuesOfItsOwnSuggestsGoingWithoutThem() {
        val facts = session(null, state = RunState.FAILED, reason = "native crash", opened = false)
        val own = scale(2) + limit60
        val finding = SessionAdvice.of(facts, game(own)).single()
        assertEquals(Rule.RESET_GAME to Certainty.POSSIBLE, finding.rule to finding.certainty)
        assertEquals(own.keys.associateWith { null }, finding.values)
        assertEquals(listOf(Evidence("adv_r_reset_game", listOf("3"))), finding.evidence)
        assertTrue(SessionAdvice.of(facts, game()).isEmpty())
        // With a recommended profile on, that is what goes first.
        val undo = mapOf<String, String?>(SessionAdvice.SCALE_X to "1")
        assertEquals(undo, SessionAdvice.of(facts, game(own).copy(profileUndo = undo)).single().values)
    }

    @Test fun aCrashSecondsAfterOpeningIsNotTheSettings() {
        // 17 seconds drawn and no summary written yet: what counts is what the guard saw.
        val opened = session(null, state = RunState.FAILED, reason = "native crash", crash = inCore, opened = true, seconds = 17)
        assertEquals(listOf(Rule.CRASH), rules(opened, game(limit60)))
        val nobodyWatched = opened.copy(run = opened.run.copy(opened = null, nativeBacktrace = null))
        assertTrue(rules(nobodyWatched, game(limit60)).isEmpty())
    }

    @Test fun aFileThatDidNotOpenIsNotTheSettings() {
        val facts = session(null, state = RunState.FAILED, reason = "The emulator could not open the game's file: C000000F", opened = false)
        assertTrue(rules(facts, game(limit60)).isEmpty())
    }

    @Test fun givingUpOnABlackScreenIsNotOpening() {
        fun waited(seconds: Int) = session(null, reason = "cancelled while starting", opened = false, seconds = seconds)
        assertEquals(listOf(Rule.RESET_GAME), rules(waited(45), game(limit60)))
        assertTrue(rules(waited(12), game(limit60)).isEmpty())
        assertTrue(SessionAdvice.worthALook(waited(45)) && !SessionAdvice.worthALook(waited(12)))
    }

    @Test fun theGuardGoesFirst() {
        val facts = session(null, state = RunState.FAILED, reason = "native crash", opened = false, driver = Sessions.TURNIP)
        for ((guard, text) in listOf(Guard.LAST_GOOD to "adv_r_guard", Guard.CLEARS to "adv_r_guard_clears")) {
            val finding = SessionAdvice.of(facts, game(limit60, guard = guard)).first { it.rule == Rule.RESET_GAME }
            assertTrue("it will do it itself", finding.values.isEmpty())
            assertEquals(listOf("adv_r_reset_game", text), finding.evidence.map { it.text })
        }
        // These values opened before: only another driver since makes them suspects again.
        fun with(before: SessionDigest?) = rules(facts.copy(earlier = listOfNotNull(before)), game(limit60, guard = Guard.OPENED_BEFORE))
        assertFalse(Rule.RESET_GAME in with(null))
        assertFalse(Rule.RESET_GAME in with(session(tenMinutes(), driver = Sessions.TURNIP).digest()))
        assertTrue(Rule.RESET_GAME in with(session(tenMinutes(), driver = Sessions.QUALCOMM).digest()))
    }

    @Test fun aMemoryKillIsNamed() {
        fun killed(settings: Map<String, String>, seconds: Int = 600, earlier: List<SessionDigest> = emptyList()) =
            session(Play().go(seconds, 30), settings, RunState.INTERRUPTED, OutsideKill.MEMORY_REASON, earlier = earlier)
        val at2x = SessionAdvice.of(killed(scale(2)), game(scale(2))).single()
        assertEquals(Rule.MEMORY to Certainty.POSSIBLE, at2x.rule to at2x.certainty)
        assertEquals(mapOf(SessionAdvice.SCALE_X to "1", SessionAdvice.SCALE_Y to "1"), at2x.values)
        val at1x = SessionAdvice.of(killed(emptyMap(), seconds = 40), game()).single()
        assertEquals(Rule.MEMORY to Certainty.PROVEN, at1x.rule to at1x.certainty)
        assertTrue(at1x.values.isEmpty())
        assertTrue("however short", SessionAdvice.worthALook(killed(emptyMap(), seconds = 40)))
        // It ran out at 1x too: the scale is not offered.
        assertTrue(SessionAdvice.of(killed(scale(2), earlier = listOf(killed(emptyMap()).digest())), game(scale(2))).single().values.isEmpty())
    }

    @Test fun aMemoryKillInTheBackgroundIsNot() {
        val facts = session(Play().go(40, 30).background(), scale(2), RunState.INTERRUPTED, OutsideKill.MEMORY_REASON)
        assertTrue(rules(facts, game(scale(2))).isEmpty())
        assertFalse(SessionAdvice.worthALook(facts))
    }

    @Test fun signal9IsUnknownWhereThePhoneCannotTell() {
        fun killed(play: Play, tells: Boolean?) = session(play, state = RunState.INTERRUPTED, reason = "killed (signal 9)", tellsMemory = tells)
        val finding = SessionAdvice.of(killed(tenMinutes(), false), game()).single()
        assertEquals(Rule.MEMORY to Certainty.UNKNOWN, finding.rule to finding.certainty)
        assertEquals("adv_t_killed", SessionAdvice.title(finding))
        assertTrue(rules(killed(tenMinutes(), true)).isEmpty())
        assertTrue(rules(killed(tenMinutes().background(), false)).isEmpty())
    }

    // ---- performance ----

    @Test fun aSteady30GameAt2xIsLeftAlone() {
        for (limit in listOf("60", "0")) {
            val with = scale(2) + (SessionAdvice.FPS_LIMIT to limit)
            assertTrue(rules(session(Play(limit = limit.toInt()).go(2400, 30), with), game(with)).isEmpty())
            // Menus at 60 for 5 to 15% of the time do not make it a 60 FPS game.
            for (menus in listOf(120, 240, 360)) {
                assertTrue(rules(session(Play(limit = limit.toInt()).go(menus, 60).go(2400 - menus, 30), with), game(with)).isEmpty())
            }
        }
    }

    @Test fun aSlowGameWithNoLimitStillGetsTheScale() {
        val facts = session(Play(limit = 0).go(500, 58, spread = 0).go(1300, 41, spread = 4), scale(2))
        val finding = SessionAdvice.of(facts, game(scale(2))).single()
        assertEquals(Rule.SCALE_DOWN to Certainty.POSSIBLE, finding.rule to finding.certainty)
        assertEquals(mapOf(SessionAdvice.SCALE_X to "1", SessionAdvice.SCALE_Y to "1"), finding.values)
        // The best FPS is the one measured, never a constant.
        assertEquals(listOf(Evidence("adv_r_scale", listOf("43", "58", "2x")), Evidence("adv_r_scale_pixels", listOf("1/4"))), finding.evidence)
        val never = SessionAdvice.of(session(Play().go(1800, 40), scale(3)), game(scale(3))).single()
        assertEquals(listOf(Evidence("adv_r_scale_ran", listOf("40", "3x")), Evidence("adv_r_scale_pixels", listOf("1/9"))), never.evidence)
    }

    @Test fun theBestFpsIsNeverOnlyAMenus() {
        fun proof(facts: SessionFacts) = SessionAdvice.of(facts, game(scale(2))).single { it.rule == Rule.SCALE_DOWN }.evidence.first()
        // A tenth of the time at 60 may be nothing but menus.
        assertEquals("adv_r_scale_ran", proof(session(Play().go(180, 60).go(1620, 40), scale(2))).text)
        // In a 30 FPS game it is, however long they were.
        assertEquals("adv_r_scale_ran", proof(session(Play().go(600, 60).go(1200, 20), scale(2))).text)
        // A look at the menu and out is no session of the game.
        val look = session(Play().go(70, 60)).digest()
        assertEquals("adv_r_scale_ran", proof(session(Play().go(1800, 40), scale(2), earlier = listOf(look))).text)
        val played = session(Play().go(1200, 58), scale(2)).digest()
        assertEquals(listOf("40", "58", "2x"), proof(session(Play().go(1800, 40), scale(2), earlier = listOf(played))).args)
    }

    @Test fun aSessionBeforeWithNoKnownLimitProvesNothing() {
        val slow = Play(limit = 60).go(1800, 40, spread = 4)
        val held = session(Play(limit = 30).go(1800, 30), mapOf(SessionAdvice.FPS_LIMIT to "30")).digest().copy(fpsLimits = emptyList())
        // 0.5.6 kept no limits; what it booted with still says 30.
        assertTrue(Rule.SCALE_DOWN in rules(session(slow, scale(2) + limit60, earlier = listOf(held)), game(scale(2), limit60)))
        val at1x = session(Play().go(1800, 41, spread = 3)).digest().copy(fpsLimits = emptyList())
        fun with(d: SessionDigest) = Rule.SCALE_DOWN in rules(session(slow, scale(2) + limit60, earlier = listOf(d)), game(scale(2), limit60))
        assertFalse(with(at1x))
        assertTrue("held or not, nobody knows", with(at1x.copy(tested = at1x.tested - SessionAdvice.FPS_LIMIT)))
    }

    @Test fun theScaleIsTheSessionsNotTheSavedOne() {
        // Saved at 2x, started once at 1x: nothing to lower. Saved at 1x, started once at 2x: already done.
        val slow = { Play(limit = 60).go(200, 58).go(1600, 41, spread = 4) }
        assertFalse(Rule.SCALE_DOWN in rules(session(slow(), limit60), game(scale(2), limit60)))
        assertFalse(Rule.SCALE_DOWN in rules(session(slow(), scale(2) + limit60), game(limit60)))
    }

    @Test fun aScaleThatMadeNoDifferenceIsNotBlamed() {
        val slow = Play().go(200, 58).go(1600, 41, spread = 4)
        val at1x = session(Play().go(1800, 43, spread = 3)).digest()
        assertFalse(Rule.SCALE_DOWN in rules(session(slow, scale(2), earlier = listOf(at1x)), game(scale(2))))
        // Held at 30 by a limit, 1x proved nothing.
        val held = session(Play(limit = 30).go(1800, 30), mapOf(SessionAdvice.FPS_LIMIT to "30")).digest()
        assertTrue(Rule.SCALE_DOWN in rules(session(slow, scale(2), earlier = listOf(held)), game(scale(2))))
    }

    @Test fun swingingUnder60SuggestsASteady30() {
        val swinging = { limit: Int -> Play(limit = limit).go(600, 58).go(800, 45).go(400, 33) }
        for (limit in listOf(60, 0)) {
            val with = mapOf(SessionAdvice.FPS_LIMIT to "$limit")
            val finding = SessionAdvice.of(session(swinging(limit), with), game(with)).single()
            assertEquals(Rule.STEADY_30 to Certainty.POSSIBLE, finding.rule to finding.certainty)
            assertEquals(mapOf(SessionAdvice.FPS_LIMIT to "30"), finding.values)
            assertEquals("adv_a_slow_motion", finding.against?.text)
        }
        assertTrue(rules(session(Play().go(1800, 58))).isEmpty())
        // At a high scale, the scale first: one at a time.
        assertEquals(listOf(Rule.SCALE_DOWN), rules(session(swinging(0), scale(2)), game(scale(2))))
        // A few minutes are mostly loading.
        assertTrue(rules(session(Play().go(100, 58).go(130, 45).go(60, 33))).isEmpty())
    }

    private fun firstVisit() = Play().go(1800, 30, each = 60, hitches = 20, shaderMs = 400, pipelines = 60)

    @Test fun hitchesWhileShadersAreMadeAreExplained() {
        val finding = SessionAdvice.of(session(firstVisit()), game()).single()
        assertEquals(Rule.PIPELINES to Certainty.LIKELY, finding.rule to finding.certainty)
        assertTrue("nothing to change at the default", finding.values.isEmpty())
        assertEquals(listOf("580", "580"), finding.evidence.first().args)
        for (off in listOf(mapOf(SessionAdvice.ASYNC_SHADERS to "false"), mapOf(SessionAdvice.PIPELINE_THREADS to "0"), mapOf(SessionAdvice.PIPELINE_THREADS to "1"))) {
            val back = SessionAdvice.of(session(firstVisit(), off), game(off)).single()
            assertEquals(off.keys, back.values.keys)
            assertEquals(if (SessionAdvice.ASYNC_SHADERS in off) "true" else "4", back.values.values.single())
        }
    }

    @Test fun automaticThreadsAreNotLowered() {
        val automatic = mapOf(SessionAdvice.PIPELINE_THREADS to "-1")
        assertTrue(SessionAdvice.of(session(firstVisit(), automatic), game(automatic)).all { it.values.isEmpty() })
        val more = mapOf(SessionAdvice.PIPELINE_THREADS to "5")
        assertTrue(SessionAdvice.of(session(firstVisit(), more), game(more)).all { it.values.isEmpty() })
    }

    @Test fun cachedPipelinesAndUnrelatedStuttersSayNothing() {
        // 1,800 pipelines out of the cache as it opened; the hitches came later, from elsewhere.
        val cached = Play().go(50, 30, each = 5, shaderMs = 300, pipelines = 180).go(3100, 30, each = 25, hitches = 8)
        assertTrue(rules(session(cached)).isEmpty())
        // Both all along, never in the same second.
        assertTrue(rules(session(Play().go(1800, 30, each = 60, hitches = 4, shaderMs = 400, pipelines = 60, apart = true))).isEmpty())
        // A record from before they were joined: not known.
        assertTrue(rules(session(firstVisit()).asOf060()).isEmpty())
    }

    @Test fun lateAudioAtFullSpeedSuggestsADeeperBuffer() {
        val crackle = { Play().go(1800, 60, each = 2, late = 8) }
        val finding = SessionAdvice.of(session(crackle()), game()).single()
        assertEquals(mapOf(SessionAdvice.AUDIO_BURSTS to "6"), finding.values)
        assertEquals(listOf("2.1"), finding.evidence.single().args)
        val deepest = mapOf(SessionAdvice.AUDIO_BURSTS to "8")
        assertTrue(rules(session(crackle(), deepest), game(deepest)).isEmpty())
        assertTrue("OpenSL ES has no such buffer", rules(session(Play(audioBackend = 2).go(1800, 60, each = 2, late = 8))).isEmpty())
        assertTrue("without the strip nobody knows when", rules(session(crackle()).asOf060()).isEmpty())
        assertTrue("only while it opened", rules(session(Play().go(25, 60, each = 1, late = 180).go(900, 60))).isEmpty())
    }

    @Test fun lateAudioInASlowGameIsNotTheBuffers() {
        val facts = session(Play().go(1400, 60).go(400, 20, each = 2, late = 40))
        val finding = SessionAdvice.of(facts, game()).single { it.rule == Rule.AUDIO_BUFFER }
        assertTrue(finding.values.isEmpty())
        assertEquals("adv_r_audio_slow", finding.evidence.single().text)
    }

    @Test fun lateAudioWithNoFpsMeasuredIsNotOfASlowGame() {
        val facts = session(Play().go(1800, 60, each = 2, late = 8))
        // Two slices in three had no frame counted: nothing says the game was slow then.
        fun without(change: (SessionStrip) -> SessionStrip) = SessionAdvice.of(facts.copy(strip = change(facts.strip!!)), game())
        assertEquals(listOf(true), without { s -> s.copy(fps = s.fps.mapIndexed { i, fps -> if (i % 3 == 0) fps else -1 }) }.map { it.values.isNotEmpty() })
        assertEquals("a strip without its worst seconds", emptyList<Finding>(), without { it.copy(low = emptyList()) })
    }

    @Test fun aHotGameAlreadyAt30GetsNoLimit() {
        for (limit in listOf(60, 0)) {
            val with = mapOf(SessionAdvice.FPS_LIMIT to "$limit")
            val hot = Play(limit = limit).go(1200, 30, battery = 38f to 47f).go(600, 24, battery = 47f to 47f, heat = 3)
            assertTrue(SessionAdvice.of(session(hot, with), game(with)).none { SessionAdvice.FPS_LIMIT in it.values })
        }
        // Above 1x there is something to lower.
        val at2x = SessionAdvice.of(session(Play().go(1200, 30).go(600, 24, heat = 3), scale(2)), game(scale(2)))
        assertEquals(listOf(Rule.HEAT), at2x.map { it.rule })
        assertEquals("1", at2x.single().values[SessionAdvice.SCALE_X])
    }

    @Test fun heatIsNamedWhereTheGameSlowedDown() {
        val warned = SessionAdvice.of(session(Play().go(1200, 60).go(900, 47, heat = 3)), game()).single()
        assertEquals(Rule.HEAT to Certainty.LIKELY, warned.rule to warned.certainty)
        assertEquals(mapOf(SessionAdvice.FPS_LIMIT to "30"), warned.values)
        assertEquals(listOf(Evidence("adv_r_heat_limit", listOf("60", "47"))), warned.evidence)
        val battery = SessionAdvice.of(session(Play().go(1200, 60, battery = 35f to 44.9f).go(900, 48, battery = 45f to 46.4f)), game()).single()
        assertEquals(Rule.HEAT to Certainty.POSSIBLE, battery.rule to battery.certainty)
        assertEquals("adv_a_charging", battery.against?.text)
        // "The phone did not warn" is only said where a warning would have been heard.
        val deaf = session(Play().go(1200, 60, battery = 35f to 44.9f).go(900, 48, battery = 45f to 46.4f))
        assertTrue(rules(deaf.copy(events = null, strip = deaf.strip!!.let { it.copy(thermal = it.fps.map { -1 }) })).isEmpty())
        // Hot, warned or not, and just as fast: nothing to fix.
        assertTrue(rules(session(Play().go(1200, 60).go(900, 59, heat = 3))).isEmpty())
        assertTrue(rules(session(Play().go(2100, 60, battery = 38f to 48f))).isEmpty())
        assertTrue("no strip: not known", rules(session(Play().go(1200, 60).go(900, 47, heat = 3)).asOf060()).isEmpty())
    }

    @Test fun slownessThatCameWithTheHeatIsNotTheScales() {
        val facts = session(Play().go(700, 60).go(1400, 44, heat = 3), scale(2))
        assertEquals(listOf(Rule.HEAT), rules(facts, game(scale(2))))
    }

    /** The rule only yields to "severe": a warm battery, with no warning, may be the charger's. */
    @Test fun aHotBatteryAloneDoesNotSilenceTheScale() {
        val warm = session(Play().go(900, 60, battery = 38f to 44.9f).go(1200, 40, spread = 3, battery = 45f to 46f), scale(2))
        assertEquals(listOf(Rule.HEAT, Rule.SCALE_DOWN), rules(warm, game(scale(2))))
    }

    @Test fun aLimitThatFailedForTheHeatIsNotOfferedAsASteadyPace() {
        val facts = session(Play().go(600, 58).go(1200, 38, spread = 4, heat = 3))
        assertEquals(listOf(Rule.HEAT), rules(facts))
        val worse = Tried(Rule.HEAT.id, SessionAdvice.wrote(mapOf(SessionAdvice.FPS_LIMIT to "30")), Verdict.WORSE, Sessions.QUALCOMM.key, "0.6.1")
        assertEquals(emptyList<Rule>(), rules(facts, game(tried = listOf(worse))))
    }

    @Test fun aGameBackAtItsPaceWhileStillHotWasNotSlowedByTheHeat() {
        fun heat(play: Play) = SessionAdvice.of(session(play)).any { it.rule == Rule.HEAT }
        assertFalse("a film", heat(Play().go(1200, 60).go(180, 30, heat = 3).go(900, 60, heat = 3)))
        assertFalse("a heavy scene", heat(Play().go(1200, 60).go(300, 44, spread = 4, heat = 3).go(900, 60, heat = 3)))
        assertFalse("a film, and out", heat(Play().go(1200, 60).go(400, 30, heat = 3)))
        assertTrue("back once it cooled", heat(Play().go(1200, 60).go(400, 44, heat = 3).go(900, 60, heat = 1)))
        assertTrue("cooled, hot again, and slow again", heat(Play().go(900, 60).go(300, 44, heat = 3).go(300, 60, heat = 1).go(130, 60, heat = 3).go(600, 44, heat = 3)))
        assertTrue("a 30 FPS game out of a menu", heat(Play().go(1200, 30).go(180, 60).go(900, 24, heat = 3)))
        // A map or an inventory at 60, in the middle or at the end: the game is still slow with the heat.
        for (menu in listOf(80, 130, 180)) {
            assertTrue("$menu s of a menu", heat(Play().go(1200, 60).go(600, 44, heat = 3).go(menu, 60, heat = 3).go(600, 44, heat = 3)))
            assertTrue("$menu s of a menu at the end", heat(Play().go(1200, 60).go(2400, 44, heat = 3).go(menu, 60, heat = 3)))
        }
        // Many short menus, or a pace that comes and goes, are no way back either.
        for ((slow, other, fps) in listOf(Triple(120, 60, 60), Triple(120, 60, 53), Triple(90, 60, 53), Triple(60, 40, 53))) {
            val play = Play().go(1200, 60)
            repeat(1800 / (slow + other)) { play.go(slow, 44, heat = 3).go(other, fps, heat = 3) }
            assertTrue("$slow s at 44, $other s at $fps", heat(play))
        }
        assertTrue("it took two minutes to slow down", heat(Play().go(1200, 60).go(130, 60, heat = 3).go(900, 44, heat = 3)))
        // The same from the events alone, where the strip read no status.
        fun eventsOnly(play: Play) = session(play).let { f -> f.copy(strip = f.strip!!.let { it.copy(thermal = it.fps.map { -1 }) }) }
        assertTrue(rules(eventsOnly(Play().go(1200, 60).go(300, 44, spread = 4, heat = 3).go(900, 60, heat = 3))).isEmpty())
        assertEquals(listOf(Rule.HEAT), rules(eventsOnly(Play().go(1200, 60).go(400, 44, heat = 3).go(900, 60, heat = 1))))
        // Events past the end of the strip, or before its start, are of no slice.
        val stray = eventsOnly(Play().go(1200, 60))
        for (at in listOf(-5_000_000L, 90_000_000L)) assertTrue(rules(stray.copy(events = RunEventLog(events = listOf(RunEvent(at, "thermal", "severe"))))).isEmpty())
    }

    @Test fun noFpsAtAllDidNotDropWithTheHeat() {
        val facts = session(Play().go(1200, 60).go(600, 60, heat = 3))
        val stopped = facts.copy(strip = facts.strip!!.let { it.copy(fps = it.fps.map { 0 }, low = it.fps.map { 0 }) })
        assertTrue(rules(stopped).isEmpty())
    }

    // ---- all of them ----

    /** "There is nothing to change" is no headline for a sheet that opened for a change. */
    @Test fun whatChangesSomethingComesBeforeWhatOnlyExplains() {
        val play = Play().go(1800, 41, spread = 4, each = 60, hitches = 22, shaderMs = 500, pipelines = 40)
        val found = SessionAdvice.of(session(play, scale(2)), game(scale(2)))
        assertEquals(listOf(Rule.SCALE_DOWN, Rule.PIPELINES), found.map { it.rule })
        assertTrue("the explanation is the surer of the two", found[1].certainty < found[0].certainty && found[1].values.isEmpty())
        assertEquals(found, SessionAdvice.shown(found, Sessions.TITLE, SessionAdvice.Mode.ALWAYS, emptySet(), 0, SessionAdvice.DAY_MS * 9))
        // An error is still first, with or without a change.
        val fell = session(play, scale(2), RunState.FAILED, "Java crash")
        assertEquals(listOf(Rule.CRASH, Rule.SCALE_DOWN, Rule.PIPELINES), rules(fell, game(scale(2))))
    }

    @Test fun errorsComeFirstThenTheSurestAndNeverTwoOnOneSetting() {
        val play = Play().go(700, 58, each = 60, hitches = 4, shaderMs = 400, pipelines = 60).go(700, 45, each = 2, late = 9).go(400, 33, heat = 3)
        val all = SessionAdvice.of(failed(play, stack = inDriver), game(turnip), max = 9)
        assertEquals(Rule.SYSTEM_DRIVER, all.first().rule)
        val (change, explain) = all.drop(1).partition { it.values.isNotEmpty() }
        assertEquals(change + explain, all.drop(1))
        for (part in listOf(change, explain)) assertEquals(part.map { it.certainty }.sorted(), part.map { it.certainty })
        assertEquals(1, all.count { SessionAdvice.FPS_LIMIT in it.values })
        assertEquals(3, SessionAdvice.of(failed(play, stack = inDriver), game(turnip)).size)
        // Taking the game's values out would also write the driver.
        val notOpened = failed(null, stack = inDriver, opened = false)
        assertEquals(listOf(Rule.SYSTEM_DRIVER), rules(notOpened, game(turnip, limit60)))
    }

    @Test fun whatFailedIsNotOfferedAgain() {
        val facts = session(Play().go(1800, 40), scale(2))
        val change = SessionAdvice.wrote(mapOf(SessionAdvice.SCALE_X to "1", SessionAdvice.SCALE_Y to "1"))
        val worse = Tried(Rule.SCALE_DOWN.id, change, Verdict.WORSE, Sessions.QUALCOMM.key, "0.6.1", "00112233AABBCCDD")
        fun offered(vararg tried: Tried) = Rule.SCALE_DOWN in rules(facts, game(scale(2), tried = tried.toList()))
        assertTrue(offered())
        for (verdict in listOf(Verdict.WORSE, Verdict.SAME, Verdict.NOT_OPEN, Verdict.CLOSED_ITSELF, Verdict.BETTER)) assertFalse(verdict.name, offered(worse.copy(verdict = verdict)))
        assertTrue("another value", offered(worse.copy(wrote = SessionAdvice.SCALE_X + "=2")))
        assertTrue("no answer yet: once more", offered(worse.copy(verdict = Verdict.INCONCLUSIVE)))
        assertFalse("and only once", offered(worse.copy(verdict = Verdict.INCONCLUSIVE), worse.copy(verdict = Verdict.INCONCLUSIVE, at = 2)))
        // Undone by the player: an answer, even without a comparison. Another driver asks again.
        val undone = worse.copy(verdict = Verdict.INCONCLUSIVE, undone = true)
        assertFalse(offered(undone))
        assertTrue(offered(undone.copy(driverKey = Sessions.TURNIP.key)))
        assertTrue(offered(undone.copy(build = "0.6.0")))
        assertTrue(offered(undone.copy(gameHash = "FFFF")))
    }

    @Test fun aNewDriverReopensIt() {
        val facts = session(Play().go(1800, 40), scale(2))
        val change = SessionAdvice.wrote(mapOf(SessionAdvice.SCALE_X to "1", SessionAdvice.SCALE_Y to "1"))
        val tried = Tried(Rule.SCALE_DOWN.id, change, Verdict.SAME, Sessions.QUALCOMM.key, "0.6.1", "00112233AABBCCDD")
        fun offered(t: Tried) = Rule.SCALE_DOWN in rules(facts, game(scale(2), tried = listOf(t)))
        assertTrue(offered(tried.copy(driverKey = Sessions.TURNIP.key)))
        assertTrue(offered(tried.copy(build = "0.6.0")))
        assertTrue(offered(tried.copy(gameHash = "FFFF")))
        assertFalse("not recorded is not a change", offered(tried.copy(driverKey = null, gameHash = null)))
        assertEquals("a;b=1", SessionAdvice.wrote(mapOf("b" to "1", "a" to null)))
    }

    @Test fun recordsOfEarlierVersionsAreJudgedByWhatTheyHold() {
        assertEquals(listOf(Rule.SCALE_DOWN), rules(session(Play().go(1800, 40), scale(2)).asOf060(), game(scale(2))))
        val before = session(Play().go(1800, 40), scale(2)).asOf060()
        assertTrue("no list of settings: the scale is not known", rules(before.copy(run = before.run.copy(changedSettings = null)), game(scale(2))).none { it == Rule.SCALE_DOWN })
        assertNull(SessionAdvice.of(session(null, opened = null, reason = null)).firstOrNull())
    }

    @Test fun modesMutesAndTheDailyLimit() {
        val error = Finding(Rule.SYSTEM_DRIVER, Certainty.LIKELY, emptyList(), values = mapOf(SessionAdvice.DRIVER to ""))
        val perf = Finding(Rule.STEADY_30, Certainty.POSSIBLE, emptyList(), values = mapOf(SessionAdvice.FPS_LIMIT to "30"))
        val both = listOf(error, perf)
        val now = 10 * SessionAdvice.DAY_MS
        fun shown(mode: SessionAdvice.Mode = SessionAdvice.Mode.ALWAYS, muted: Set<String> = emptySet(), last: Long = 0) =
            SessionAdvice.shown(both, "4d5307e6", mode, muted, last, now).map { it.rule }
        assertEquals(listOf(Rule.SYSTEM_DRIVER, Rule.STEADY_30), shown())
        assertEquals(listOf(Rule.SYSTEM_DRIVER), shown(SessionAdvice.Mode.ERRORS))
        assertEquals(emptyList<Rule>(), shown(SessionAdvice.Mode.NEVER))
        assertEquals(emptyList<Rule>(), shown(muted = setOf(SessionAdvice.gameKey("4D5307E6"))))
        assertEquals(listOf(Rule.STEADY_30), shown(muted = setOf("system-driver")))
        assertEquals(listOf(Rule.SYSTEM_DRIVER), shown(muted = setOf(SessionAdvice.ruleKey(Rule.STEADY_30, "4D5307E6"))))
        assertEquals("another game's mute does not count", 2, shown(muted = setOf(SessionAdvice.ruleKey(Rule.STEADY_30, "4D5309C9"))).size)
        // Performance at most once a day per game; errors always.
        assertEquals(listOf(Rule.SYSTEM_DRIVER), shown(last = now - 3_600_000))
        fun alone(vararg f: Finding) = SessionAdvice.shown(f.toList(), "4d5307e6", SessionAdvice.Mode.ALWAYS, emptySet(), 0, now).map { it.rule }
        val explains = Finding(Rule.HEAT, Certainty.PROVEN, listOf(Evidence("adv_r_heat")))
        assertEquals("nothing to change is no reason to open", emptyList<Rule>(), alone(explains))
        assertEquals(listOf(Rule.STEADY_30, Rule.HEAT), alone(perf, explains))
        assertEquals("an error is explained", listOf(Rule.CRASH), alone(Finding(Rule.CRASH, Certainty.PROVEN, listOf(Evidence("adv_r_crash_app")))))
        assertEquals(2, shown(last = now - 2 * SessionAdvice.DAY_MS).size)
    }

    @Test fun theIdsSavedByEarlierVersionsStay() {
        // What a player muted is stored by these.
        assertEquals(setOf("system-driver", "reset-game", "pipelines", "scale-1x", "fps-30", "audio-buffer", "heat"),
            Rule.entries.map { it.id }.toSet() - setOf("memory", "crash"))
    }
}
