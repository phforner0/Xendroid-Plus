package xendroid.compose.screens

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xendroid.compose.R
import xendroid.compose.sessions.Change
import xendroid.compose.sessions.HelpEntry
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionDigest
import xendroid.compose.sessions.State
import xendroid.compose.sessions.TrialEvent
import xendroid.compose.sessions.Verdict
import xendroid.compose.sessions.Why
import xendroid.compose.shots.Fixture
import xendroid.compose.shots.Phone
import xendroid.compose.shots.ShotApp
import xendroid.compose.shots.app
import xendroid.compose.ui.advice.TrialActs
import xendroid.compose.ui.advice.TrialResultSheet
import xendroid.compose.ui.advice.TrialReview
import xendroid.compose.ui.design.InputMode
import xendroid.compose.ui.design.XdSkin

/** The answer of a test: what it says, where the focus starts and what each choice does. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = ShotApp::class, qualifiers = Phone.PORT)
class TrialResultSheetTest {
    @get:Rule val compose = createComposeRule()

    private val done = mutableListOf<Any>()
    private var closed = 0

    @After fun standard() {
        XdSkin.x360 = false
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun digest(fps: Int, low: Int) = SessionDigest("r", 0, "v", medianFps = fps, lowFps = low, playedMs = 8 * 60_000)
    private fun SessionDigest.paced() = copy(sampledSeconds = 900, displayHz = listOf(120), fpsLimits = listOf(60))
    private fun entry(verdict: Verdict, vararg why: Why) = HelpEntry(id = "e", rule = "scale-1x",
        change = mapOf(SessionAdvice.SCALE_X to Change("2", "1"), SessionAdvice.SCALE_Y to Change("2", "1")), state = State.READY, verdict = verdict,
        why = why.toList(), base = listOf(digest(41, 28)), result = digest(52, 38), appliedAt = 0, updatedAt = 0)

    private fun sheet(entry: HelpEntry, mode: InputMode = InputMode.CONTROLLER, undone: HelpEntry? = entry.copy(state = State.UNDONE), left: HelpEntry? = null, canUndo: Boolean = true) {
        val acts = object : TrialActs {
            override fun decide(choice: TrialEvent): HelpEntry { done += choice; return left ?: entry.copy(state = if (choice == TrialEvent.Keep) State.KEPT else State.WAITING) }
            override fun undo(): HelpEntry? { done += "undo"; return undone }
        }
        compose.app(mode, keys = mode == InputMode.CONTROLLER, touchMode = mode == InputMode.TOUCH) {
            TrialResultSheet(TrialReview("4D5307E6", "Halo 3", entry, canUndo), { closed++ }, acts)
        }
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
    }

    private fun text(id: Int, vararg args: Any) = Fixture.context.getString(id, *args)
    private fun node(id: Int, vararg args: Any) = compose.onNodeWithText(text(id, *args))

    @Test fun itShowsBothSessionsAndThatItIsNoProof() {
        sheet(entry(Verdict.BETTER))
        node(R.string.adv_v_better).assertExists()
        node(R.string.adv_v_numbers, text(R.string.adv_fps, 41, 28), text(R.string.adv_fps, 52, 38)).assertExists()
        node(R.string.adv_v_scene).assertExists()
        compose.onNode(hasText("2x → 1x", substring = true)).assertExists()
        node(R.string.adv_keep).assertIsFocused().performClick()
        compose.waitUntil(5_000) { closed == 1 }
        assertEquals(listOf<Any>(TrialEvent.Keep), done)
    }

    @Test fun whatDidNotHelpStartsOnUndo() {
        sheet(entry(Verdict.NOT_OPEN))
        node(R.string.adv_v_not_open).assertExists()
        node(R.string.adv_v_scene).assertDoesNotExist()
        node(R.string.adv_undo_change).assertIsFocused().performClick()
        compose.waitUntil(5_000) { closed == 1 }
        assertEquals(listOf<Any>("undo"), done)
    }

    @Test fun whatCouldNotBeToldStartsOnKeepTesting() {
        // Changed in the game's menu: the next session has it back.
        sheet(entry(Verdict.INCONCLUSIVE, Why.TIME, Why.SETTINGS).copy(result = digest(52, 38).copy(changedInGame = listOf("GPU|vsync"))))
        node(R.string.adv_u_time).assertExists()
        node(R.string.adv_u_settings).assertExists()
        node(R.string.adv_test_more).assertIsFocused().performClick()
        compose.waitUntil(5_000) { closed == 1 }
        assertEquals(listOf<Any>(TrialEvent.GoOn), done)
    }

    /** Against another version of the app every session would end the same: going on is not offered. */
    @Test fun anotherAppHasNothingToGoOnWith() {
        sheet(entry(Verdict.INCONCLUSIVE, Why.APP))
        node(R.string.adv_test_more).assertDoesNotExist()
        node(R.string.adv_undo_change).assertExists()
        node(R.string.adv_keep).assertIsFocused()
    }

    @Test fun theHeatTestSpeaksOfTheHeat() {
        val hot = entry(Verdict.BETTER).copy(rule = "heat", base = listOf(digest(48, 40).copy(severeAtMinute = 12)), result = digest(30, 29).copy(sampledSeconds = 1200))
        sheet(hot)
        node(R.string.adv_v_numbers, text(R.string.adv_v_hot, 12), text(R.string.adv_v_cool, 20)).assertExists()
    }

    @Test fun theBatterySpeaksWhenThereWasNoWarning() {
        val cooler = entry(Verdict.BETTER).copy(rule = "heat", base = listOf(digest(48, 40).copy(batteryStartC = 34f, batteryMaxC = 44f)),
            result = digest(30, 29).copy(batteryStartC = 34f, batteryMaxC = 40f))
        sheet(cooler)
        node(R.string.adv_v_numbers, text(R.string.adv_v_rise, 10), text(R.string.adv_v_rise, 6)).assertExists()
    }

    @Test fun aSteady30ShowsItsPace() {
        sheet(entry(Verdict.BETTER).copy(rule = "fps-30", base = listOf(digest(41, 28).copy(shareNearMedian = 0.3)), result = digest(30, 29).copy(shareNearMedian = 0.95)))
        node(R.string.adv_v_numbers, text(R.string.adv_v_steady, 30, 28), text(R.string.adv_v_steady, 95, 29)).assertExists()
    }

    /** It no longer closes, at a price the player has to see. */
    @Test fun aSlowerDriverIsSaid() {
        sheet(entry(Verdict.BETTER).copy(rule = "system-driver", cleanMs = 20 * 60_000, base = listOf(digest(50, 40).paced()), result = digest(35, 25).paced()))
        node(R.string.adv_v_slower, text(R.string.adv_fps, 50, 40), text(R.string.adv_fps, 35, 25)).assertExists()
    }

    @Test fun aGameThatFellAgainSaysSo() {
        sheet(entry(Verdict.SAME).copy(rule = "system-driver"))
        node(R.string.adv_v_again).assertExists()
        node(R.string.adv_test_more).assertDoesNotExist()
        node(R.string.adv_undo_change).assertIsFocused()
    }

    /** The value was changed by hand with the sheet up: Keep had nothing to keep. */
    @Test fun aChoiceThatCameTooLateSaysSo() {
        val entry = entry(Verdict.BETTER)
        sheet(entry, left = entry.copy(state = State.CLOSED))
        node(R.string.adv_keep).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text(R.string.adv_test_over)).fetchSemanticsNodes().isNotEmpty() }
        node(R.string.adv_keep).assertDoesNotExist()
        assertEquals(0, closed)
    }

    /** Its driver was removed since: Undo would have nothing to put back. */
    @Test fun whatCannotBeUndoneStartsOnKeep() {
        sheet(entry(Verdict.NOT_OPEN), canUndo = false)
        node(R.string.adv_undo_change).assertDoesNotExist()
        node(R.string.adv_keep).assertIsFocused()
    }

    @Test fun aGameThatStillDoesNotOpenSaysSo() {
        sheet(entry(Verdict.SAME).copy(rule = "system-driver", result = digest(0, 0).copy(opened = false)))
        node(R.string.adv_v_no_open).assertExists()
        node(R.string.adv_v_again).assertDoesNotExist()
    }

    @Test fun aTestNobodyPlayedSaysSo() {
        sheet(entry(Verdict.INCONCLUSIVE, Why.TIME))
        node(R.string.adv_u_unplayed).assertExists()
        node(R.string.adv_u_time).assertDoesNotExist()
    }

    /** In the player's hands after a game opened with a finger, and on to the comparison. */
    @Test fun afterATouchTheFocusIsThereAndTheComparisonOpens() {
        var compared: String? = null
        val entry = entry(Verdict.BETTER)
        compose.app(InputMode.CONTROLLER, touchMode = true) { TrialResultSheet(TrialReview("4D5307E6", "Halo 3", entry), { closed++ }, onCompare = { compared = it }) }
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        node(R.string.adv_keep).assertIsFocused()
        node(R.string.adv_v_compare).performScrollTo().performClick()
        assertEquals("4D5307E6" to 1, compared to closed)
    }

    /** What stayed is said before the sheet goes, and nothing is left to press but Close. */
    @Test fun anUndoWithSomethingToSayStays() {
        val entry = entry(Verdict.WORSE)
        sheet(entry, undone = entry.copy(state = State.UNDONE, kept = listOf(SessionAdvice.SCALE_X)))
        node(R.string.adv_undo_change).performClick()
        val said = hasText(text(R.string.adv_undone_yours, "").substringBefore(':'), substring = true)
        compose.waitUntil(5_000) { compose.onAllNodes(said).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        assertEquals(0, closed)
        node(R.string.adv_undo_change).assertDoesNotExist()
        node(R.string.common_close).assertIsFocused()
    }

    /** The sheet comes up by itself: a press meant for the screen under it chooses nothing. */
    @Test fun aPressItCameUpUnderChoosesNothing() {
        compose.mainClock.autoAdvance = false
        val entry = entry(Verdict.BETTER)
        compose.app(InputMode.CONTROLLER, keys = true) {
            TrialResultSheet(TrialReview("4D5307E6", "Halo 3", entry), { closed++ }, object : TrialActs {
                override fun decide(choice: TrialEvent): HelpEntry { done += choice; return entry.copy(state = State.KEPT) }
                override fun undo(): HelpEntry? = null
            })
        }
        compose.mainClock.advanceTimeBy(300)
        node(R.string.adv_keep).assertIsFocused()
        for (action in listOf(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.ACTION_UP)) compose.onNode(isFocused(), useUnmergedTree = true)
            .performKeyPress(KeyEvent(NativeKeyEvent(0L, 0L, action, NativeKeyEvent.KEYCODE_DPAD_CENTER, 0)))
        compose.mainClock.advanceTimeBy(100)
        assertTrue(done.isEmpty())
    }

    @Config(qualifiers = Phone.LAND)
    @Test fun aControllerIsOnTheChoiceWithTheLargestTextInLandscape() {
        RuntimeEnvironment.setFontScale(2f)
        sheet(entry(Verdict.WORSE))
        node(R.string.adv_undo_change).assertIsDisplayed().assertIsFocused()
    }

    /** The largest text on both looks: every choice can be reached. */
    @Test fun theChoicesFitTheLargestText() {
        RuntimeEnvironment.setFontScale(2f)
        XdSkin.x360 = true
        sheet(entry(Verdict.BETTER), InputMode.TOUCH)
        for (id in listOf(R.string.adv_test_more, R.string.adv_undo_change, R.string.adv_keep)) node(id).performScrollTo().assertExists()
    }
}
