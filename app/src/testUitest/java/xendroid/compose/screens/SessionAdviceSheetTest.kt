package xendroid.compose.screens

import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import xendroid.compose.R
import xendroid.compose.sessions.Applied
import xendroid.compose.sessions.Change
import xendroid.compose.sessions.GameHelp
import xendroid.compose.sessions.HelpEntry
import xendroid.compose.sessions.NotApplied
import xendroid.compose.sessions.State
import xendroid.compose.sessions.Certainty
import xendroid.compose.sessions.Evidence
import xendroid.compose.sessions.Finding
import xendroid.compose.sessions.OutsideKill
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionRun
import xendroid.compose.sessions.SessionStrip
import xendroid.compose.shots.Fixture
import xendroid.compose.shots.Phone
import xendroid.compose.shots.ShotApp
import xendroid.compose.shots.app
import xendroid.compose.shots.screen
import xendroid.compose.ui.advice.AdviceHost
import xendroid.compose.ui.advice.AdviceNotebook
import xendroid.compose.ui.advice.SessionAdvicePrefs
import xendroid.compose.ui.advice.SessionAdviceSheet
import xendroid.compose.ui.advice.SessionReview
import xendroid.compose.ui.advice.StripMark
import xendroid.compose.ui.advice.drawableStrip
import xendroid.compose.ui.advice.endingText
import xendroid.compose.ui.advice.stripMarks
import xendroid.compose.ui.design.InputMode
import xendroid.compose.ui.design.LocalInputMode
import xendroid.compose.ui.design.LocalXdToast
import xendroid.compose.ui.design.XdSkin
import xendroid.compose.ui.design.XdToastState
import xendroid.compose.ui.theme.xendroidTheme

/** The sheet after a session, in both looks, by touch and by controller (in pt-BR, as the phone qualifiers are). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = ShotApp::class, qualifiers = Phone.PORT)
class SessionAdviceSheetTest {
    @get:Rule val compose = createComposeRule()

    @After fun standard() {
        XdSkin.x360 = false
        SessionAdvicePrefs.quietUntilRestart = false
        RuntimeEnvironment.setFontScale(1f)
    }

    private val applied = mutableListOf<Finding>()
    private val undone = mutableListOf<String>()
    private var closed = 0

    private fun entry(state: State = State.KEPT, kept: List<String> = emptyList()) = HelpEntry(
        id = "e1", rule = "scale-1x", change = mapOf(SessionAdvice.SCALE_X to Change("2", "1")), state = state, kept = kept,
        appliedAt = 0, updatedAt = 0)

    private fun run(state: RunState = RunState.ENDED, reason: String? = "user exit") = SessionRun(
        runId = "r", state = state, launchSource = "library", gamePath = "/games/halo.iso", buildVersion = "v", pid = 1,
        startedAt = 0, titleId = "4D5307E6", runningAt = 1_000, lastSeenAt = 2_521_000, endedAt = 2_521_000, endReason = reason,
    )

    private val scale = Finding(
        SessionAdvice.Rule.SCALE_DOWN, Certainty.POSSIBLE,
        listOf(Evidence("adv_r_scale", listOf("41", "58", "2x")), Evidence("adv_r_scale_pixels", listOf("1/4"))),
        Evidence("adv_a_cpu"), mapOf(SessionAdvice.SCALE_X to "1", SessionAdvice.SCALE_Y to "1"),
    )
    private val audio = Finding(
        SessionAdvice.Rule.AUDIO_BUFFER, Certainty.LIKELY, listOf(Evidence("adv_r_audio", listOf("2.1"))),
        values = mapOf(SessionAdvice.AUDIO_BURSTS to "6"),
    )
    private val explains = Finding(SessionAdvice.Rule.CRASH, Certainty.PROVEN, listOf(Evidence("adv_r_crash_app")))
    private val before = mapOf<String, String?>(SessionAdvice.SCALE_X to "2", SessionAdvice.SCALE_Y to "2", SessionAdvice.AUDIO_BURSTS to "4")

    private fun notebook(write: (Finding) -> Applied, taken: () -> HelpEntry?, now: () -> SessionReview?) = object : AdviceNotebook {
        override fun apply(finding: Finding) = write(finding)
        override fun undo(entryId: String): HelpEntry? = taken().also { undone += entryId }
        override fun history(): GameHelp? = null
        override fun again() = now()
    }

    private fun sheet(
        vararg findings: Finding, mode: InputMode = InputMode.TOUCH, touchMode: Boolean = mode == InputMode.TOUCH,
        strip: SessionStrip? = null, run: SessionRun = run(), write: (Finding) -> Applied = { applied += it; Applied.Done(entry()) },
        taken: () -> HelpEntry? = { entry(State.UNDONE) }, again: List<Finding>? = null, testing: Boolean = false,
    ) {
        val review = SessionReview(run, "4D5307E6", "Halo 3", findings.toList(), strip = strip, before = before, testing = testing)
        val book = notebook(write, taken) { again?.let { SessionReview(run, "4D5307E6", "Halo 3", it, before = before) } }
        compose.app(mode, touchMode = touchMode) {
            SessionAdviceSheet(review, onDismiss = { closed++ }, notebook = book)
        }
    }

    private fun waitForText(id: Int, vararg args: Any) = compose.waitUntil(5_000) {
        compose.onAllNodes(androidx.compose.ui.test.hasText(text(id, *args))).fetchSemanticsNodes().isNotEmpty()
    }

    private fun text(id: Int, vararg args: Any) = Fixture.context.getString(id, *args)
    private fun others(count: Int) = Fixture.context.resources.getQuantityString(R.plurals.adv_more, count, count)
    private fun node(id: Int, vararg args: Any) = compose.onNodeWithText(text(id, *args))

    /** Past the 500 ms the main action waits, and the frames the focus waits. */
    private fun settle() {
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
    }

    private fun press(code: Int, action: Int, repeat: Int = 0) {
        compose.onNode(isFocused(), useUnmergedTree = true).performKeyPress(KeyEvent(NativeKeyEvent(0L, 0L, action, code, repeat)))
    }

    private fun tap(code: Int) {
        press(code, NativeKeyEvent.ACTION_DOWN)
        press(code, NativeKeyEvent.ACTION_UP)
        compose.waitForIdle()
    }

    private fun back() {
        compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private val scaleChange get() = text(R.string.adv_change, text(R.string.adv_label_scale), "2x", "1x")

    @Test fun oneRecommendationWithItsProofAndTheRestFolded() {
        sheet(scale, audio)
        node(R.string.adv_t_scale).assertExists()
        node(R.string.adv_sure_possible).assertExists()
        node(R.string.adv_r_scale, "41", "58", "2x").assertExists()
        node(R.string.adv_r_scale_pixels, "1/4").assertExists()
        node(R.string.adv_against, text(R.string.adv_a_cpu)).assertExists()
        compose.onNodeWithText(scaleChange).assertExists()
        node(R.string.adv_apply).assertHeightIsAtLeast(48.dp)
        node(R.string.adv_not_now).assertHeightIsAtLeast(48.dp)
        node(R.string.adv_q_report).assertHeightIsAtLeast(48.dp)
        node(R.string.common_close).assertHeightIsAtLeast(48.dp)
        node(R.string.adv_t_audio).assertDoesNotExist()
        node(R.string.adv_mute_game).assertDoesNotExist()
        compose.screen("advice/folha-retrato")

        compose.onNodeWithText(others(1)).assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        node(R.string.adv_t_audio).assertExists()
        node(R.string.adv_less_often).assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        listOf(R.string.adv_mute_here, R.string.adv_mute_rule, R.string.adv_quiet, R.string.adv_mute_game, R.string.adv_never)
            .forEach { node(it).assertHeightIsAtLeast(48.dp) }
    }

    @Test fun applyingCanBeUndone() {
        sheet(scale)
        settle()
        node(R.string.adv_apply).performScrollTo().performClick()
        compose.waitUntil(5_000) { applied.isNotEmpty() }
        compose.waitForIdle()
        node(R.string.adv_applied).assertExists()
        settle()
        node(R.string.xd_undo).assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        compose.waitUntil(5_000) { undone.isNotEmpty() }
        compose.waitForIdle()
        assertEquals(listOf("e1"), undone)
        node(R.string.adv_apply).assertExists()
    }

    @Test fun aRefusedChangeSaysWhyAndStaysToBeApplied() {
        sheet(scale, write = { Applied.Not(NotApplied.CHANGED) })
        settle()
        node(R.string.adv_apply).performScrollTo().performClick()
        waitForText(R.string.adv_not_applied)
        node(R.string.adv_applied).assertDoesNotExist()
        node(R.string.adv_apply).assertExists()
    }

    @Test fun whatThePlayerChangedLaterIsNamedAfterUndo() {
        sheet(scale, taken = { entry(State.UNDONE, kept = listOf(SessionAdvice.FPS_LIMIT)) })
        settle()
        node(R.string.adv_apply).performScrollTo().performClick()
        waitForText(R.string.adv_applied)
        settle()
        node(R.string.xd_undo).performScrollTo().performClick()
        compose.waitUntil(5_000) { undone.isNotEmpty() }
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.adv_undone_yours, "").substringBefore(':'), substring = true).assertExists()
    }

    /** The settings could not be written now: the game still has the change, and so does the card. */
    @Test fun anUndoNotFinishedStillShowsAsApplied() {
        sheet(scale, taken = { entry(State.UNDOING) })
        settle()
        node(R.string.adv_apply).performScrollTo().performClick()
        waitForText(R.string.adv_applied)
        settle()
        node(R.string.xd_undo).performScrollTo().performClick()
        waitForText(R.string.adv_undo_later)
        node(R.string.adv_applied).assertExists()
        node(R.string.xd_undo).assertExists()
        node(R.string.adv_apply).assertDoesNotExist()
    }

    /** It failed once, and looking at the game again finished it. */
    @Test fun anUndoFinishedByLookingAgainOffersToApply() {
        sheet(scale, taken = { entry(State.UNDOING) }, again = listOf(scale))
        settle()
        node(R.string.adv_apply).performScrollTo().performClick()
        waitForText(R.string.adv_applied)
        settle()
        node(R.string.xd_undo).performScrollTo().performClick()
        waitForText(R.string.adv_apply)
        node(R.string.adv_undo_later).assertDoesNotExist()
    }

    @Test fun theSessionIsSeenOnClosingNotOnShowing() {
        sheet(scale)
        assertNull(SessionAdvicePrefs.reviewed(Fixture.context))
        node(R.string.common_close).performClick()
        compose.waitForIdle()
        assertEquals("r", SessionAdvicePrefs.reviewed(Fixture.context))
        assertEquals(1, closed)
    }

    @Test fun applyingCountsAsDeciding() {
        sheet(scale)
        settle()
        node(R.string.adv_apply).performScrollTo().performClick()
        compose.waitUntil(5_000) { applied.isNotEmpty() }
        assertEquals("r", SessionAdvicePrefs.reviewed(Fixture.context))
    }

    @Test fun aRecreatedScreenBringsTheSameSheetBackOnce() {
        val asked = mutableListOf<String?>()
        val review = SessionReview(run(), "4D5307E6", "Halo 3", listOf(explains))
        val screen = StateRestorationTester(compose)
        screen.setContent {
            CompositionLocalProvider(LocalInputMode provides InputMode.TOUCH, LocalXdToast provides XdToastState()) {
                xendroidTheme(mode = InputMode.TOUCH) {
                    AdviceHost { keep -> asked += keep; review.takeIf { asked.size == 1 || keep == "r" } }
                }
            }
        }
        compose.waitForIdle()
        node(R.string.adv_r_crash_app).assertExists()
        screen.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onAllNodesWithText(text(R.string.adv_r_crash_app)).assertCountEquals(1)
        assertEquals(listOf(null, "r"), asked)
        settle()
        node(R.string.common_close).performClick()
        compose.waitForIdle()
        node(R.string.adv_r_crash_app).assertDoesNotExist()
    }

    @Test fun aFailedWriteIsSaidAndNothingShowsAsApplied() {
        sheet(scale, write = { throw java.io.IOException("malformed") })
        settle()
        node(R.string.adv_apply).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText(text(R.string.adv_save_failed))).fetchSemanticsNodes().isNotEmpty()
        }
        node(R.string.adv_applied).assertDoesNotExist()
    }

    @Test fun aTapAsTheSheetComesUpAppliesNothing() {
        compose.mainClock.autoAdvance = false
        sheet(scale)
        compose.mainClock.advanceTimeBy(100)
        node(R.string.adv_apply).performClick()
        compose.mainClock.advanceTimeBy(100)
        assertTrue(applied.isEmpty())
        compose.mainClock.autoAdvance = true
        settle()
        node(R.string.adv_apply).performClick()
        compose.waitUntil(5_000) { applied.isNotEmpty() }
    }

    @Test fun aButtonHeldAsTheSheetComesUpAppliesNothing() {
        compose.mainClock.autoAdvance = false
        sheet(scale, mode = InputMode.CONTROLLER)
        compose.mainClock.advanceTimeBy(200)
        node(R.string.adv_apply).assertIsFocused()
        press(NativeKeyEvent.KEYCODE_DPAD_CENTER, NativeKeyEvent.ACTION_DOWN)
        compose.mainClock.advanceTimeBy(600)
        // Still the same press: its repeats and its release do nothing.
        press(NativeKeyEvent.KEYCODE_DPAD_CENTER, NativeKeyEvent.ACTION_DOWN, repeat = 1)
        press(NativeKeyEvent.KEYCODE_DPAD_CENTER, NativeKeyEvent.ACTION_UP)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue(applied.isEmpty())
        tap(NativeKeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitUntil(5_000) { applied.isNotEmpty() }
    }

    /** O8: Undo comes up where Apply was, under the second press of a double one. */
    @Test fun aDoubleTapAppliesAndDoesNotUndo() {
        sheet(scale)
        settle()
        node(R.string.adv_apply).performClick()
        waitForText(R.string.adv_applied)
        node(R.string.xd_undo).performClick()
        compose.waitForIdle()
        assertTrue(undone.isEmpty())
        settle()
        node(R.string.xd_undo).performClick()
        compose.waitUntil(5_000) { undone.isNotEmpty() }
        // And the other way round.
        waitForText(R.string.adv_apply)
        node(R.string.adv_apply).performClick()
        compose.waitForIdle()
        assertEquals(1, applied.size)
    }

    @Test fun aSecondPressOfTheControllerDoesNotUndo() {
        sheet(scale, mode = InputMode.CONTROLLER)
        settle()
        tap(NativeKeyEvent.KEYCODE_DPAD_CENTER)
        waitForText(R.string.adv_applied)
        compose.waitUntil(5_000) { compose.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        node(R.string.xd_undo).assertIsFocused()
        tap(NativeKeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(undone.isEmpty())
        settle()
        tap(NativeKeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitUntil(5_000) { undone.isNotEmpty() }
    }

    /** A sheet that only explains starts on Close: the press it came up under does not close it unread. */
    @Test fun aButtonHeldAsAnExplanationComesUpDoesNotCloseIt() {
        compose.mainClock.autoAdvance = false
        sheet(explains, mode = InputMode.CONTROLLER)
        compose.mainClock.advanceTimeBy(200)
        node(R.string.common_close).assertIsFocused()
        press(NativeKeyEvent.KEYCODE_DPAD_CENTER, NativeKeyEvent.ACTION_DOWN)
        compose.mainClock.advanceTimeBy(600)
        press(NativeKeyEvent.KEYCODE_DPAD_CENTER, NativeKeyEvent.ACTION_DOWN, repeat = 1)
        press(NativeKeyEvent.KEYCODE_DPAD_CENTER, NativeKeyEvent.ACTION_UP)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(0, closed)
        tap(NativeKeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, closed)
    }

    /** A keyboard on the touch look: the focus follows from Apply to Undo and back. */
    @Test fun aKeyboardKeepsTheFocusWithoutTheControllerLook() {
        sheet(scale, touchMode = false)
        settle()
        node(R.string.adv_apply).assertIsFocused()
        tap(NativeKeyEvent.KEYCODE_ENTER)
        waitForText(R.string.adv_applied)
        settle()
        node(R.string.xd_undo).assertIsFocused()
        tap(NativeKeyEvent.KEYCODE_ENTER)
        waitForText(R.string.adv_apply)
        settle()
        node(R.string.adv_apply).assertIsFocused()
    }

    /** D6: with another driver the guard no longer goes back. The line saying so goes, and the focus stays with the change. */
    @Test fun whatTheRulesNoLongerSayGoesAfterApplying() {
        val guard = Finding(SessionAdvice.Rule.RESET_GAME, Certainty.POSSIBLE, listOf(Evidence("adv_r_guard")))
        sheet(guard, scale, mode = InputMode.CONTROLLER, touchMode = true, again = listOf(scale))
        settle()
        node(R.string.adv_r_guard).assertExists()
        compose.onNodeWithText(others(1)).performScrollTo().performClick()
        compose.waitForIdle()
        node(R.string.adv_apply).performScrollTo().performClick()
        waitForText(R.string.adv_applied)
        settle()
        node(R.string.adv_r_guard).assertDoesNotExist()
        node(R.string.xd_undo).assertIsFocused()
    }

    /** D3: a change half done is settled on every return, also with a sheet already up. */
    @Test fun everyReturnToTheAppIsToldOf() {
        var returns = 0
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        compose.app {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                AdviceHost(onReturn = { returns++ }) { SessionReview(run(), "4D5307E6", "Halo 3", listOf(explains)) }
            }
        }
        compose.runOnUiThread { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        compose.waitForIdle()
        node(R.string.adv_r_crash_app).assertExists()
        assertEquals(1, returns)
        compose.runOnUiThread {
            owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        compose.waitForIdle()
        assertEquals(2, returns)
    }

    /** With a session to compare the next ones with, the button says so, and what comes next is said after it. */
    @Test fun aChangeThatCanBeTestedSaysWhatItWaitsFor() {
        val driver = Finding(SessionAdvice.Rule.SYSTEM_DRIVER, Certainty.LIKELY, listOf(Evidence("adv_r_crash_app")), values = mapOf(SessionAdvice.DRIVER to ""))
        val fell = run(RunState.FAILED, "native crash").copy(buildVersion = xendroid.compose.BuildConfig.VERSION_NAME, moduleHashes = listOf("A"),
            patchesKey = "0", changedSettings = emptyList(), opened = true)
        sheet(driver, run = fell, write = { Applied.Done(entry(State.WAITING).copy(rule = "system-driver")) })
        settle()
        node(R.string.adv_apply).assertDoesNotExist()
        node(R.string.adv_test).performScrollTo().performClick()
        waitForText(R.string.adv_testing_left, 10)
    }

    /** One test at a time: what the session says is there, with nothing to press but Close. */
    @Test fun whileAnotherChangeIsTestedNothingIsOffered() {
        sheet(scale, mode = InputMode.CONTROLLER, touchMode = true, testing = true)
        settle()
        node(R.string.adv_test_busy).assertExists()
        node(R.string.adv_apply).assertDoesNotExist()
        node(R.string.adv_test).assertDoesNotExist()
        node(R.string.common_close).assertIsFocused()
    }

    @Test fun aControllerStartsOnTheMainActionFromTouchMode() {
        sheet(scale, mode = InputMode.CONTROLLER, touchMode = true)
        settle()
        node(R.string.adv_apply).assertIsFocused()
    }

    /** O4: what changes something comes before what only explains, and the focus is on it. */
    @Test fun aControllerStartsOnTheChangeWithAnExplanationBesideIt() {
        sheet(scale, explains, mode = InputMode.CONTROLLER, touchMode = true)
        settle()
        node(R.string.adv_apply).assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText(others(1)).assertExists()
    }

    @Test fun aControllerStartsOnTheMainActionInTheX360Look() {
        XdSkin.x360 = true
        sheet(scale, audio, mode = InputMode.CONTROLLER, touchMode = true)
        settle()
        node(R.string.adv_apply).assertIsFocused()
        compose.screen("advice/folha-x360-controle")
    }

    @Test fun withNothingToChangeItStartsOnCloseAndOffersNoApply() {
        sheet(explains, mode = InputMode.CONTROLLER, touchMode = true)
        settle()
        node(R.string.adv_apply).assertDoesNotExist()
        node(R.string.adv_not_now).assertDoesNotExist()
        node(R.string.common_close).assertIsFocused()
    }

    @Test fun theDPadWalksTheSheetInOrder() {
        sheet(scale, audio, mode = InputMode.CONTROLLER)
        settle()
        tap(NativeKeyEvent.KEYCODE_DPAD_RIGHT)
        node(R.string.adv_not_now).assertIsFocused()
        for (next in listOf(others(1), text(R.string.adv_q_report), text(R.string.adv_less_often), text(R.string.common_close))) {
            tap(NativeKeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithText(next).assertIsFocused()
        }
    }

    @Test fun backClosesTheOpenPartBeforeTheSheet() {
        sheet(scale, audio)
        node(R.string.adv_less_often).performScrollTo().performClick()
        node(R.string.adv_mute_game).assertExists()
        back()
        node(R.string.adv_mute_game).assertDoesNotExist()
        assertEquals(0, closed)
        back()
        assertEquals(1, closed)
    }

    /** The fold of the others went with the last of them: B has nothing left to close but the sheet. */
    @Test fun backAfterMutingWithTheOthersOpenClosesTheSheet() {
        sheet(scale, audio)
        compose.onNodeWithText(others(1)).performScrollTo().performClick()
        node(R.string.adv_less_often).performScrollTo().performClick()
        node(R.string.adv_mute_here).performScrollTo().performClick()
        compose.waitForIdle()
        back()
        node(R.string.adv_mute_game).assertDoesNotExist()
        assertEquals(0, closed)
        back()
        assertEquals(1, closed)
    }

    @Test fun mutingTheMainOneForThisGameShowsTheNext() {
        sheet(scale, audio)
        node(R.string.adv_less_often).performScrollTo().performClick()
        node(R.string.adv_mute_here).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("scale-1x@4D5307E6" in SessionAdvicePrefs.muted(Fixture.context))
        node(R.string.adv_t_scale).assertDoesNotExist()
        node(R.string.adv_t_audio).assertExists()
        assertEquals(0, closed)
        node(R.string.adv_mute_rule).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("audio-buffer" in SessionAdvicePrefs.muted(Fixture.context))
        assertEquals(1, closed)
    }

    @Test fun manySettingsGoingBackAreCounted() {
        val own = listOf("GPU|framerate_limit", "GPU|async_shader_compilation", "APU|apu_aaudio_buffer_bursts", "Vulkan|turnip_debug", "Console|widescreen")
        sheet(Finding(SessionAdvice.Rule.RESET_GAME, Certainty.POSSIBLE, listOf(Evidence("adv_r_reset_game", listOf("5"))),
            values = own.associateWith { null }))
        node(R.string.adv_change_more, 2).assertExists()
    }

    @Test fun theReportIsShownBeforeAnythingLeaves() {
        sheet(explains)
        node(R.string.adv_q_report).performScrollTo().performClick()
        waitForText(R.string.lib_share_report)
        node(R.string.lib_share_report).assertExists()
        node(R.string.report_note).assertExists()
    }

    private fun strip(slices: Int) = SessionStrip(
        fps = List(slices) { if (it == 2) -1 else if (it % 2 == 0) 30 else 60 },
        slow = List(slices) { if (it == 1) 4 else 0 }, slowCompiling = List(slices) { if (it == 1) 4 else 0 }, compileMs = List(slices) { if (it == 1) 900 else 0 },
        thermal = List(slices) { if (it == 4) 3 else 0 },
    )

    @Test fun theChartNeedsSixSlicesAndReadsAsOneSentence() {
        assertNull(drawableStrip(null))
        assertNull(drawableStrip(strip(5)))
        assertNull(drawableStrip(SessionStrip(fps = List(8) { -1 })))
        val drawn = drawableStrip(strip(6))!!
        assertEquals(mapOf(StripMark.SHADERS to listOf(1), StripMark.HEAT to listOf(4)), stripMarks(drawn))
        sheet(scale, strip = strip(6))
        val said = listOf(text(R.string.adv_strip_say, 30, 60), text(R.string.adv_strip_shaders), text(R.string.adv_strip_heat)).joinToString("; ")
        compose.onNodeWithContentDescription(said).assertExists()
    }

    @Test fun theEndOfTheSessionIsTranslated() {
        assertEquals(R.string.adv_ended, endingText(run()))
        assertEquals(R.string.adv_end_cancelled, endingText(run(reason = "cancelled while starting")))
        assertEquals(R.string.adv_end_crash, endingText(run(RunState.FAILED, "native crash: SIGSEGV in libx.so")))
        assertEquals(R.string.adv_end_crash, endingText(run(RunState.FAILED, "Java crash")))
        assertEquals(R.string.adv_end_frozen, endingText(run(RunState.FAILED, "not responding (ANR)")))
        assertEquals(R.string.adv_end_gpu, endingText(run(RunState.FAILED, "GPU device lost (VK_ERROR_DEVICE_LOST)")))
        assertEquals(R.string.adv_end_failed, endingText(run(RunState.FAILED, "initialization failure")))
        assertEquals(R.string.adv_end_file, endingText(run(RunState.FAILED, "The emulator could not open the game's file: -1")))
        assertEquals(R.string.adv_end_memory, endingText(run(RunState.INTERRUPTED, OutsideKill.MEMORY_REASON)))
        assertEquals(R.string.adv_end_outside, endingText(run(RunState.INTERRUPTED, OutsideKill.signalReason(9))))
        assertEquals(R.string.adv_end_unknown, endingText(run(RunState.INTERRUPTED, null)))
    }

    /** The smallest room there is: everything is reached by scrolling, and the focus starts on the main action. */
    private fun fits(fontScale: Float, x360: Boolean) {
        XdSkin.x360 = x360
        RuntimeEnvironment.setFontScale(fontScale)
        sheet(scale, audio, mode = InputMode.CONTROLLER, touchMode = true, strip = strip(12))
        settle()
        node(R.string.adv_apply).assertIsFocused()
        goTo(R.string.adv_less_often)
        tap(NativeKeyEvent.KEYCODE_DPAD_CENTER)
        goTo(R.string.adv_never)
        goTo(R.string.common_close)
    }

    /** Down with the controller until the line has the focus, all of it in view (performScrollTo ignores a page's fixed foot). */
    private fun goTo(id: Int) {
        var left = 15
        while (left-- > 0 && !node(id).fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false }) {
            tap(NativeKeyEvent.KEYCODE_DPAD_DOWN)
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
        }
        val line = node(id).assertIsFocused().assertIsDisplayed().fetchSemanticsNode()
        assertEquals(line.size.height.toFloat(), line.boundsInRoot.height, 1f)
    }

    @Test fun fitsPortraitLargeText() = fits(1.3f, x360 = false)
    @Test fun fitsPortraitHugeTextX360() = fits(2f, x360 = true)
    @Config(qualifiers = Phone.LAND) @Test fun fitsLandscapeLargeTextX360() = fits(1.3f, x360 = true)
    @Config(qualifiers = Phone.LAND) @Test fun fitsLandscapeHugeText() = fits(2f, x360 = false)
}
