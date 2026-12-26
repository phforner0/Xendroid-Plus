package xendroid.compose.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xendroid.compose.core.ExitInfoFormatter
import xendroid.compose.sessions.SessionAdvice.Guard

class ProfileBootGuardTest {
    @get:Rule val folder = TemporaryFolder()

    private fun storeFile(): File = File(folder.root, ProfileBootGuard.FILE_NAME)

    @Test fun uiOnlyRepaintsNeverClearPendingBootState() {
        val file = storeFile()
        var now = 1_000L
        val guard = ProfileBootGuard(file, clock = { now })
        val overrides = mapOf("GPU|render_target_path" to "rtv", "Vulkan|turnip_debug" to "noconform")

        guard.markBootPending("4D5309C9", overrides)
        assertTrue(file.isFile)
        assertEquals(ProfileBootGuard.BootPhase.PENDING_BOOT, guard.recordFor("4D5309C9")?.phase)

        // 15 UI-only repaints: hostSubmissions advances, but guestFrameMs == 0 and averageFps == 0.
        for (i in 1..15) {
            now += 1_000L
            assertFalse(
                "UI-only repaint #$i must never mark boot healthy",
                guard.onFrameSample(
                    isRunning = true,
                    guestFrameMs = 0.0,
                    averageFps = 0.0,
                    hostSubmissions = i.toLong(),
                ),
            )
        }

        // Reload from disk (simulating process death) -> must still be PENDING_BOOT!
        val reloaded = ProfileBootGuard(file, clock = { now })
        assertEquals(ProfileBootGuard.BootPhase.PENDING_BOOT, reloaded.recordFor("4D5309C9")?.phase)
        assertTrue(reloaded.isPendingFor("4D5309C9"))
    }

    @Test fun tenHealthyGuestSamplesConfirmBootAndPersistLastKnownGood() {
        val file = storeFile()
        var now = 10_000L
        val guard = ProfileBootGuard(file, clock = { now })
        val goodOverrides = mapOf("GPU|framerate_limit" to "30", "CPU|a64_fast_vmx_estimates" to "true")

        guard.markBootPending("545407F2", goodOverrides)

        // Paused samples and stalled submissions must not count.
        assertFalse(guard.onFrameSample(isRunning = false, guestFrameMs = 16.6, averageFps = 60.0, hostSubmissions = 1))
        assertFalse(guard.onFrameSample(isRunning = true, guestFrameMs = 16.6, averageFps = 60.0, hostSubmissions = 0))

        // 9 advancing guest samples -> still pending.
        for (i in 1..9) {
            now += 1_000L
            assertFalse(
                guard.onFrameSample(
                    isRunning = true,
                    guestFrameMs = 33.3,
                    averageFps = 30.0,
                    hostSubmissions = i.toLong(),
                ),
            )
            // Repeat same submission count -> stalled tick must not increment count.
            assertFalse(
                guard.onFrameSample(
                    isRunning = true,
                    guestFrameMs = 33.3,
                    averageFps = 30.0,
                    hostSubmissions = i.toLong(),
                ),
            )
        }
        assertEquals(ProfileBootGuard.BootPhase.PENDING_BOOT, guard.recordFor("545407F2")?.phase)

        // 10th advancing guest sample transitions PENDING_BOOT -> IDLE and saves lastKnownGoodOverrides.
        now += 1_000L
        assertTrue(
            guard.onFrameSample(
                isRunning = true,
                guestFrameMs = 33.3,
                averageFps = 30.0,
                hostSubmissions = 10L,
            ),
        )
        // Subsequent samples are no-ops.
        assertFalse(
            guard.onFrameSample(
                isRunning = true,
                guestFrameMs = 33.3,
                averageFps = 30.0,
                hostSubmissions = 11L,
            ),
        )

        val reloaded = ProfileBootGuard(file, clock = { now })
        val rec = reloaded.recordFor("545407F2")!!
        assertEquals(ProfileBootGuard.BootPhase.IDLE, rec.phase)
        assertTrue(rec.hasLastKnownGood)
        assertEquals(goodOverrides, rec.lastKnownGoodOverrides)
    }

    @Test fun crashBeforeTenFramesTriggersSingleRollbackToLastKnownGood() {
        val file = storeFile()
        var now = 20_000L
        val goodOverrides = mapOf("GPU|framerate_limit" to "30")
        val brokenOverrides = mapOf("GPU|framerate_limit" to "30", "GPU|render_target_path" to "broken_mode")

        // Launch 1: boots cleanly with goodOverrides -> becomes lastKnownGood.
        val launch1 = ProfileBootGuard(file, clock = { now })
        launch1.markBootPending("5454082B", goodOverrides)
        for (i in 1..10) {
            launch1.onFrameSample(isRunning = true, guestFrameMs = 33.0, averageFps = 30.0, hostSubmissions = i.toLong())
        }

        // Launch 2: user applies brokenOverrides, only reaches 3 frames, then process crashes natively.
        now += 5_000L
        val launch2 = ProfileBootGuard(file, clock = { now })
        assertEquals(
            ProfileBootGuard.RollbackDecision.NoRollback,
            launch2.evaluateBeforeLaunch("5454082B", brokenOverrides),
        )
        launch2.markBootPending("5454082B", brokenOverrides)
        for (i in 1..3) {
            launch2.onFrameSample(isRunning = true, guestFrameMs = 33.0, averageFps = 30.0, hostSubmissions = i.toLong())
        }

        // Launch 3: same brokenOverrides -> must trigger RollbackTo(goodOverrides) and record rolledBackFingerprint.
        now += 5_000L
        val launch3 = ProfileBootGuard(file, clock = { now })
        val decision = launch3.evaluateBeforeLaunch(
            titleId = "5454082B",
            currentOverrides = brokenOverrides,
            recentExitReason = ExitInfoFormatter.REASON_CRASH_NATIVE,
        )
        assertTrue(decision is ProfileBootGuard.RollbackDecision.RollbackTo)
        val rollback = decision as ProfileBootGuard.RollbackDecision.RollbackTo
        assertEquals(goodOverrides, rollback.targetOverrides)
        assertEquals(ProfileBootGuard.computeFingerprint(brokenOverrides), rollback.failedFingerprint)
        assertTrue(rollback.reason.contains("CRASH_NATIVE"))

        val persisted = launch3.recordFor("5454082B")!!
        assertEquals(ProfileBootGuard.BootPhase.IDLE, persisted.phase)
        assertEquals(ProfileBootGuard.computeFingerprint(brokenOverrides), persisted.rolledBackFingerprint)
    }

    @Test fun repeatedCrashAfterRollbackOrOnDefaultsNeverEntersRollbackLoop() {
        val file = storeFile()
        var now = 30_000L
        val brokenOverrides = mapOf("Vulkan|vulkan_shader_object" to "true")

        // Launch 1 (no prior LKG): brokenOverrides crashes before 10 frames.
        val launch1 = ProfileBootGuard(file, clock = { now })
        launch1.markBootPending("4D5309C9", brokenOverrides)

        // Launch 2: reverts to empty defaults.
        now += 1_000L
        val launch2 = ProfileBootGuard(file, clock = { now })
        val d2 = launch2.evaluateBeforeLaunch("4D5309C9", brokenOverrides)
        assertTrue(d2 is ProfileBootGuard.RollbackDecision.RollbackTo)
        assertEquals(emptyMap<String, String>(), (d2 as ProfileBootGuard.RollbackDecision.RollbackTo).targetOverrides)

        // Caller applies empty defaults and marks boot pending, then Launch 2 ALSO crashes!
        launch2.markBootPending("4D5309C9", emptyMap())

        // Launch 3 (on defaults after crash): MUST NOT loop rollback!
        now += 1_000L
        val launch3 = ProfileBootGuard(file, clock = { now })
        assertEquals(
            ProfileBootGuard.RollbackDecision.NoRollback,
            launch3.evaluateBeforeLaunch("4D5309C9", emptyMap(), recentExitReason = ExitInfoFormatter.REASON_CRASH_NATIVE),
        )

        // Also test non-empty LKG crashing after rollback: must not loop!
        val good = mapOf("GPU|framerate_limit" to "30")
        val launchA = ProfileBootGuard(file, clock = { now })
        launchA.markBootPending("11223344", good)
        for (i in 1..10) {
            launchA.onFrameSample(isRunning = true, guestFrameMs = 33.0, averageFps = 30.0, hostSubmissions = i.toLong())
        }
        val bad = mapOf("GPU|framerate_limit" to "30", "GPU|readback_resolve" to "full")
        val launchB = ProfileBootGuard(file, clock = { now })
        launchB.markBootPending("11223344", bad) // crashes

        val launchC = ProfileBootGuard(file, clock = { now })
        val dC = launchC.evaluateBeforeLaunch("11223344", bad)
        assertTrue(dC is ProfileBootGuard.RollbackDecision.RollbackTo)
        assertEquals(good, (dC as ProfileBootGuard.RollbackDecision.RollbackTo).targetOverrides)
        // Launch C boots with `good` and ALSO crashes before 10 frames.
        launchC.markBootPending("11223344", good)

        // Launch D: target == current (`good`), so must return NoRollback instead of looping!
        val launchD = ProfileBootGuard(file, clock = { now })
        assertEquals(
            ProfileBootGuard.RollbackDecision.NoRollback,
            launchD.evaluateBeforeLaunch("11223344", good),
        )
    }

    @Test fun manualConfigChangeClearsStalePendingWithoutRevertingNewChoice() {
        val file = storeFile()
        val guard = ProfileBootGuard(file)
        val firstOverrides = mapOf("GPU|draw_resolution_scale_x" to "2")
        val userFixedOverrides = mapOf("GPU|draw_resolution_scale_x" to "1")

        // Previous launch crashed with firstOverrides.
        guard.markBootPending("545407F2", firstOverrides)

        // User manually changed the setting before relaunching -> must NOT revert user's new choice.
        val next = ProfileBootGuard(file)
        assertEquals(
            ProfileBootGuard.RollbackDecision.NoRollback,
            next.evaluateBeforeLaunch("545407F2", userFixedOverrides),
        )
        assertEquals(ProfileBootGuard.BootPhase.IDLE, next.recordFor("545407F2")?.phase)
    }

    @Test fun fingerprintIsOrderIndependentAndUserCancelClearsPending() {
        val fpA = ProfileBootGuard.computeFingerprint(linkedMapOf("a" to "1", "b" to "2"))
        val fpB = ProfileBootGuard.computeFingerprint(linkedMapOf("b" to "2", "a" to "1"))
        val fpC = ProfileBootGuard.computeFingerprint(linkedMapOf("a" to "1", "b" to "3"))
        assertEquals(fpA, fpB)
        assertNotEquals(fpA, fpC)

        val file = storeFile()
        val guard = ProfileBootGuard(file)
        val custom = mapOf("GPU|framerate_limit" to "60")
        guard.markBootPending("4D5309C9", custom)
        guard.clearPending("4D5309C9")
        assertEquals(
            ProfileBootGuard.RollbackDecision.NoRollback,
            ProfileBootGuard(file).evaluateBeforeLaunch("4D5309C9", custom),
        )
    }

    @Test fun pidPersistsAndIsolatesCrossGameExitReasons() {
        val file = storeFile()
        var now = 10_000L
        val customA = mapOf("GPU|render_target_path" to "rtv")
        val guardA = ProfileBootGuard(file, clock = { now })
        guardA.markBootPending("4D5309C9", customA, pid = 5001)

        // Reload from disk: PID must persist in PendingBoot.
        val reloaded = ProfileBootGuard(file, clock = { now })
        val pendingA = reloaded.recordFor("4D5309C9")?.pending!!
        assertEquals(5001, pendingA.pid)

        // Game A (pid 5001) crashed natively at t=12_000, then Game B (pid 5002) was
        // force-stopped by the user at t=20_000 (newest entry first, matching Android API).
        val exitsWithBoth = listOf(
            ExitInfoFormatter.ExitRecord(
                reasonCode = ExitInfoFormatter.REASON_USER_REQUESTED,
                processName = "xendroid.compose:emu",
                pid = 5002,
                timestampMs = 20_000L,
            ),
            ExitInfoFormatter.ExitRecord(
                reasonCode = ExitInfoFormatter.REASON_CRASH_NATIVE,
                processName = "xendroid.compose:emu",
                pid = 5001,
                timestampMs = 12_000L,
            ),
        )
        assertEquals(
            ExitInfoFormatter.REASON_CRASH_NATIVE,
            ProfileBootGuard.selectMatchingEmuExitReason(exitsWithBoth, pendingA),
        )

        // Even if Game A's pid rotated out leaving only Game B's USER_REQUESTED,
        // Game B must never cancel Game A's rollback.
        val exitsOnlyGameB = listOf(exitsWithBoth.first())
        assertNull(ProfileBootGuard.selectMatchingEmuExitReason(exitsOnlyGameB, pendingA))
        val decision = reloaded.evaluateBeforeLaunch(
            titleId = "4D5309C9",
            currentOverrides = customA,
            recentExitReason = ProfileBootGuard.selectMatchingEmuExitReason(exitsOnlyGameB, pendingA),
        )
        assertTrue(decision is ProfileBootGuard.RollbackDecision.RollbackTo)

        // Legacy PendingBoot without PID (pid == 0): ignores exits older than startedAtMs.
        val legacyPending = ProfileBootGuard.PendingBoot(
            titleId = "545407F2",
            configFingerprint = "fp",
            startedAtMs = 15_000L,
            hadCustomOverrides = true,
            pid = 0,
        )
        assertNull(
            ProfileBootGuard.selectMatchingEmuExitReason(
                listOf(
                    ExitInfoFormatter.ExitRecord(
                        reasonCode = ExitInfoFormatter.REASON_USER_REQUESTED,
                        processName = "xendroid.compose:emu",
                        pid = 6001,
                        timestampMs = 14_999L,
                    ),
                ),
                legacyPending,
            ),
        )
        assertEquals(
            ExitInfoFormatter.REASON_CRASH_NATIVE,
            ProfileBootGuard.selectMatchingEmuExitReason(
                listOf(
                    ExitInfoFormatter.ExitRecord(
                        reasonCode = ExitInfoFormatter.REASON_CRASH_NATIVE,
                        processName = "xendroid.compose:emu",
                        pid = 6002,
                        timestampMs = 15_500L,
                    ),
                ),
                legacyPending,
            ),
        )
    }

    /** The saved settings after an ordinary launch that never reached the game. */
    private fun failedLaunch(file: File, overrides: Map<String, String>) =
        ProfileBootGuard(file).markBootPending("4D5309C9", overrides, pid = 7001)

    @Test fun aOnceFixLeavesTheGamesSettingsAlone() {
        val custom = mapOf("GPU|draw_resolution_scale_x" to "3")
        // Every fix the failure screen offers, "without patches" included.
        for (fix in listOf("--vulkan_lib_path=", "--draw_resolution_scale_x=1", "--apply_patches=false")) {
            val file = storeFile().also { it.delete() }
            failedLaunch(file, custom)

            val fixed = ProfileBootGuard(file)
            assertEquals(
                fix,
                ProfileBootGuard.RollbackDecision.OnceLaunch,
                fixed.evaluateBeforeLaunch("4D5309C9", custom,
                    recentExitReason = ExitInfoFormatter.REASON_CRASH_NATIVE, launchArgs = listOf(fix), once = true),
            )
            assertFalse(fix, fixed.isPendingFor("4D5309C9"))
            assertFalse(fix, fixed.hasActivePending)

            // Whatever became of that start, the next ordinary one keeps the settings.
            assertEquals(
                fix,
                ProfileBootGuard.RollbackDecision.NoRollback,
                ProfileBootGuard(file).evaluateBeforeLaunch("4D5309C9", custom,
                    recentExitReason = ExitInfoFormatter.REASON_CRASH_NATIVE),
            )
        }
    }

    @Test fun startWithOptionsLeavesTheGamesSettingsAlone() {
        val file = storeFile()
        val custom = mapOf("GPU|draw_resolution_scale_x" to "3")
        failedLaunch(file, custom)
        assertEquals(
            ProfileBootGuard.RollbackDecision.OnceLaunch,
            ProfileBootGuard(file).evaluateBeforeLaunch("4D5309C9", custom,
                launchArgs = listOf("--launch_module=mgs2.xex", "--vulkan_lib_path=")),
        )
        assertEquals(
            ProfileBootGuard.RollbackDecision.NoRollback,
            ProfileBootGuard(file).evaluateBeforeLaunch("4D5309C9", custom),
        )
    }

    /** The same options picked in "Start with…" reach the guard with once: the person's own, so nothing is reverted. */
    @Test fun pickedOptionsTheAppCouldAddItselfLeaveTheSettingsAlone() {
        val custom = mapOf("GPU|draw_resolution_scale_x" to "3")
        for (arg in listOf("--apply_patches=false", "--launch_module=mgs2.xex")) {
            val file = storeFile().also { it.delete() }
            failedLaunch(file, custom)
            assertEquals(
                arg,
                ProfileBootGuard.RollbackDecision.OnceLaunch,
                ProfileBootGuard(file).evaluateBeforeLaunch("4D5309C9", custom, launchArgs = listOf(arg), once = true),
            )
        }
    }

    @Test fun optionsTheAppAddsByItselfKeepTheGuard() {
        val custom = mapOf("GPU|draw_resolution_scale_x" to "3")
        val ordinary = listOf(
            emptyList(),
            listOf("--launch_module=mgs2.xex"),   // executable picker
            listOf("--apply_patches=false"),      // multiplayer hub
        )
        for (args in ordinary) {
            val file = storeFile().also { it.delete() }
            failedLaunch(file, custom)
            assertTrue(
                "$args",
                ProfileBootGuard(file).evaluateBeforeLaunch("4D5309C9", custom, launchArgs = args)
                    is ProfileBootGuard.RollbackDecision.RollbackTo,
            )
        }
        // A once request whose options were all refused boots as configured, so it is watched too.
        assertFalse(ProfileBootGuard.isOnceLaunch(emptyList(), once = true))
    }

    @Test fun ordinaryLaunchAfterAOnceFixIsGuardedAgain() {
        val file = storeFile()
        val broken = mapOf("GPU|draw_resolution_scale_x" to "3")
        failedLaunch(file, broken)
        ProfileBootGuard(file).onOnceLaunch("4D5309C9")

        // The settings still break the ordinary launch: it fails once, then they are reverted.
        val again = ProfileBootGuard(file)
        assertEquals(ProfileBootGuard.RollbackDecision.NoRollback, again.evaluateBeforeLaunch("4D5309C9", broken))
        again.markBootPending("4D5309C9", broken)
        assertTrue(
            ProfileBootGuard(file).evaluateBeforeLaunch("4D5309C9", broken) is ProfileBootGuard.RollbackDecision.RollbackTo,
        )
    }

    @Test fun aGameFileFailureNeverRevertsTheSettings() {
        val file = storeFile()
        val custom = mapOf("GPU|draw_resolution_scale_x" to "3")
        val guard = ProfileBootGuard(file)
        guard.markBootPending("4D5309C9", custom)
        assertTrue(guard.onBootFailure("4D5309C9", "launch C000000F"))
        assertFalse(guard.hasActivePending)
        assertEquals(
            ProfileBootGuard.RollbackDecision.NoRollback,
            ProfileBootGuard(file).evaluateBeforeLaunch("4D5309C9", custom),
        )

        // The core or the driver not starting may be the settings' fault: still reverted.
        for (reason in listOf("graphics custom", "graphics", "setup C0000001")) {
            file.delete()
            val failed = ProfileBootGuard(file)
            failed.markBootPending("4D5309C9", custom)
            assertFalse(reason, failed.onBootFailure("4D5309C9", reason))
            assertTrue(
                reason,
                ProfileBootGuard(file).evaluateBeforeLaunch("4D5309C9", custom)
                    is ProfileBootGuard.RollbackDecision.RollbackTo,
            )
        }
    }

    @Test fun cleanQuitBeforeTenFramesClearsPendingSoSigkillNeverRollsBack() {
        val file = storeFile()
        var now = 50_000L
        val custom = mapOf("GPU|framerate_limit" to "60", "CPU|a64_fast_vmx_estimates" to "true")
        val guard = ProfileBootGuard(file, clock = { now })
        guard.markBootPending("4D5309C9", custom, pid = 7001)
        // Only 3 healthy samples observed before player selects Quit from in-game menu.
        for (i in 1..3) {
            now += 1_000L
            assertFalse(guard.onFrameSample(true, 16.6, 60.0, i.toLong()))
        }
        assertTrue(guard.hasActivePending)
        guard.clearPending("4D5309C9")
        assertFalse(guard.hasActivePending)

        // Process.killProcess(myPid()) records SIGNALED(2)/9; next launch must NOT roll back.
        val next = ProfileBootGuard(file, clock = { now + 5_000L })
        assertEquals(
            ProfileBootGuard.RollbackDecision.NoRollback,
            next.evaluateBeforeLaunch(
                titleId = "4D5309C9",
                currentOverrides = custom,
                recentExitReason = ExitInfoFormatter.REASON_SIGNALED,
            ),
        )
    }

    /** One decision for both: the sheet that says it after a session and the launch that does it. */
    @Test fun theSheetSaysWhatTheNextLaunchDoes() {
        val good = mapOf("GPU|framerate_limit" to "30")
        val bad = mapOf("GPU|framerate_limit" to "30", "GPU|readback_resolve" to "full")
        val opened = { guard: ProfileBootGuard, values: Map<String, String> -> guard.markBootPending("4D5309C9", values); guard.markBootHealthy(); Unit }
        val failed = { guard: ProfileBootGuard, values: Map<String, String> -> guard.markBootPending("4D5309C9", values) }
        class Case(val name: String, val says: Guard, val now: Map<String, String>, val exit: Int? = null, val before: (ProfileBootGuard) -> Unit)
        val cases = listOf(
            Case("nothing recorded", Guard.IDLE, bad) { },
            Case("failed, opened before with others", Guard.LAST_GOOD, bad) { opened(it, good); failed(it, bad) },
            Case("failed, never opened", Guard.CLEARS, bad) { failed(it, bad) },
            Case("failed, opened before with none", Guard.CLEARS, bad) { opened(it, emptyMap()); failed(it, bad) },
            Case("failed with the values that opened", Guard.OPENED_BEFORE, good) { opened(it, good); failed(it, good) },
            Case("failed on the global settings", Guard.IDLE, emptyMap()) { failed(it, emptyMap()) },
            Case("changed since", Guard.IDLE, good) { failed(it, bad) },
            Case("stopped by the player", Guard.IDLE, bad, ExitInfoFormatter.REASON_USER_REQUESTED) { failed(it, bad) },
            Case("reverted once already", Guard.IDLE, bad) { failed(it, bad); it.evaluateBeforeLaunch("4D5309C9", bad); failed(it, bad) },
            Case("a game file that did not open", Guard.IDLE, bad) { failed(it, bad); it.onBootFailure("4D5309C9", "launch C000000F") },
            Case("a start with other options", Guard.IDLE, bad) { failed(it, bad); it.onOnceLaunch("4D5309C9") },
        )
        for (c in cases) {
            val file = storeFile().also { it.delete() }
            c.before(ProfileBootGuard(file))
            val guard = ProfileBootGuard(file)
            assertEquals(c.name, c.says, ProfileBootGuard.nextLaunch(guard.recordFor("4D5309C9"), c.now, c.exit))
            val expected = when (c.says) { Guard.LAST_GOOD -> good; Guard.CLEARS -> emptyMap(); else -> null }
            val did = guard.evaluateBeforeLaunch("4D5309C9", c.now, recentExitReason = c.exit)
            assertEquals(c.name, expected, (did as? ProfileBootGuard.RollbackDecision.RollbackTo)?.targetOverrides)
        }
    }

    @Test fun whatARollbackTookIsKept() {
        val file = storeFile()
        val bad = mapOf("GPU|draw_resolution_scale_x" to "3")
        failedLaunch(file, bad)
        assertNull(ProfileBootGuard(file).recordFor("4D5309C9")!!.lastRollback)
        val guard = ProfileBootGuard(file, clock = { 5_000L })
        guard.evaluateBeforeLaunch("4D5309C9", bad)
        // The game opens again before anyone looks.
        guard.markBootPending("4D5309C9", emptyMap())
        guard.markBootHealthy()
        assertEquals(ProfileBootGuard.Rollback(5_000L, bad, emptyMap()), ProfileBootGuard(file).recordFor("4D5309C9")!!.lastRollback)
    }

    @Test fun aRecordFrom060StillWorks() {
        val bad = mapOf("GPU|draw_resolution_scale_x" to "3")
        val print = ProfileBootGuard.computeFingerprint(bad)
        storeFile().writeText("""{"version":1,"games":{"4D5309C9":{"titleId":"4D5309C9","phase":"PENDING_BOOT","pending":{"titleId":"4D5309C9",
            "configFingerprint":"$print","startedAtMs":1000,"hadCustomOverrides":true,"pid":7},"lastKnownGoodOverrides":{},
            "hasLastKnownGood":false,"rolledBackFingerprint":null,"updatedAtMs":1000}}}""")
        val guard = ProfileBootGuard(storeFile())
        assertEquals(Guard.CLEARS, ProfileBootGuard.nextLaunch(guard.recordFor("4D5309C9"), bad))
        assertTrue(guard.evaluateBeforeLaunch("4D5309C9", bad) is ProfileBootGuard.RollbackDecision.RollbackTo)
    }
}
