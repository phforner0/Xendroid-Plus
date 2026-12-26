package xendroid.compose.screens

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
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
import xendroid.compose.sessions.Applied
import xendroid.compose.sessions.Certainty
import xendroid.compose.sessions.Change
import xendroid.compose.sessions.Evidence
import xendroid.compose.sessions.Finding
import xendroid.compose.sessions.GameHelp
import xendroid.compose.sessions.HelpEntry
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionRun
import xendroid.compose.sessions.Source
import xendroid.compose.sessions.State
import xendroid.compose.sessions.Why
import xendroid.compose.shots.Fixture
import xendroid.compose.shots.Phone
import xendroid.compose.shots.ShotApp
import xendroid.compose.shots.app
import xendroid.compose.shots.screen
import xendroid.compose.ui.advice.AdviceNotebook
import xendroid.compose.ui.advice.GameHelpCard
import xendroid.compose.ui.advice.GameHelpSource
import xendroid.compose.ui.advice.HelpShelf
import xendroid.compose.ui.advice.SessionReview
import xendroid.compose.ui.design.InputMode
import xendroid.compose.ui.design.XdSkin

/** "Help for this game" on the game's page, over a notebook the test keeps (in pt-BR, as the phone qualifiers are). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = ShotApp::class, qualifiers = Phone.PORT)
class GameHelpCardTest {
    @get:Rule val compose = createComposeRule()

    @After fun standard() {
        XdSkin.x360 = false
        RuntimeEnvironment.setFontScale(1f)
    }

    private val title = "4D5307E6"
    private val run = SessionRun(runId = "r", state = RunState.ENDED, launchSource = "library", gamePath = "/games/halo.iso",
        buildVersion = "v", pid = 1, startedAt = 0, titleId = title, lastSeenAt = 600_000, endedAt = 600_000, endReason = "user exit")

    private fun entry(id: String, state: State = State.KEPT, source: Source = Source.RULE, why: List<Why> = emptyList()) = HelpEntry(
        id = id, rule = "audio-buffer", source = source, change = mapOf(SessionAdvice.AUDIO_BURSTS to Change("4", "6")),
        state = state, why = why, appliedAt = 1_700_000_000_000, updatedAt = 1_700_000_000_000)

    private val buffer = Finding(SessionAdvice.Rule.AUDIO_BUFFER, Certainty.LIKELY, listOf(Evidence("adv_r_audio", listOf("2.1"))),
        values = mapOf(SessionAdvice.AUDIO_BURSTS to "6"))

    private inner class FakeHelp(var entries: List<HelpEntry> = emptyList(), var undoable: Set<String> = emptySet()) : GameHelpSource {
        var muted = false
        var findings: List<Finding> = emptyList()
        val undone = mutableListOf<String>()
        val applied = mutableListOf<Finding>()
        override fun shelf(titleId: String) = HelpShelf(GameHelp(titleId = titleId, device = "", entries = entries), undoable)
        override fun suggestions(run: SessionRun, titleId: String, name: String) = SessionReview(run, titleId, name, findings)
        override fun notebook(review: SessionReview) = object : AdviceNotebook {
            override fun apply(finding: Finding): Applied { applied += finding; return Applied.Done(entry("new")) }
            override fun undo(entryId: String): HelpEntry? = this@FakeHelp.undo(title, entryId)
            override fun history(): GameHelp? = null
        }
        override fun undo(titleId: String, entryId: String): HelpEntry? {
            undone += entryId
            entries = entries.map { if (it.id == entryId) it.copy(state = State.UNDONE) else it }
            undoable = undoable - entryId
            return entries.first { it.id == entryId }
        }
        override fun muted(titleId: String) = muted
        override fun unmute(titleId: String) { muted = false }
    }

    private fun card(source: FakeHelp, mode: InputMode = InputMode.TOUCH, run: SessionRun? = this.run) {
        compose.app(mode) {
            Column(Modifier.verticalScroll(rememberScrollState())) { GameHelpCard(title, "Halo 3", run, source) }
        }
        waitFor(R.string.adv_h_title)
    }

    private fun text(id: Int, vararg args: Any) = Fixture.context.getString(id, *args)
    private fun node(id: Int, vararg args: Any) = compose.onNodeWithText(text(id, *args))
    private fun all(id: Int) = compose.onAllNodesWithText(text(id))
    private fun waitFor(id: Int, vararg args: Any) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text(id, *args), ignoreCase = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(code: Int) {
        for (action in listOf(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.ACTION_UP)) {
            compose.onNode(isFocused(), useUnmergedTree = true).performKeyPress(KeyEvent(NativeKeyEvent(0L, 0L, action, code, 0)))
        }
        compose.waitForIdle()
    }

    private fun focused(id: Int) = node(id).fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false }

    @Test fun whatIsInEffectAndTheHistoryWithUndo() {
        val source = FakeHelp(listOf(entry("old", State.UNDONE), entry("now")), setOf("now"))
        card(source)
        node(R.string.adv_h_kept).assertExists()
        node(R.string.adv_h_undone).assertExists()
        node(R.string.adv_h_only_ours).assertExists()
        all(R.string.xd_undo).assertCountEquals(1)
        node(R.string.xd_undo).assertHeightIsAtLeast(48.dp)
        compose.screen("advice/cartao-retrato")
        node(R.string.xd_undo).performScrollTo().performClick()
        compose.waitUntil(5_000) { source.undone.isNotEmpty() }
        compose.waitUntil(5_000) { all(R.string.xd_undo).fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("now"), source.undone)
    }

    @Test fun fiveLinesOfHistoryAndTheRestBehindSeeAll() {
        card(FakeHelp(List(7) { entry("e$it", State.UNDONE) }))
        all(R.string.adv_h_undone).assertCountEquals(5)
        node(R.string.adv_h_all, 7).assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(12, all(R.string.adv_h_undone).fetchSemanticsNodes().size)
    }

    @Test fun whatTheAppTookOutIsAskedTwiceBeforeItGoesBack() {
        val source = FakeHelp(listOf(entry("g", State.CLOSED, Source.GUARD, listOf(Why.AUTO_REVERTED))), setOf("g"))
        card(source)
        node(R.string.adv_h_auto).assertExists()
        node(R.string.adv_h_guard_warn).assertDoesNotExist()
        node(R.string.adv_h_restore).performScrollTo().performClick()
        compose.waitForIdle()
        node(R.string.adv_h_guard_warn).assertExists()
        assertTrue(source.undone.isEmpty())
        node(R.string.adv_h_restore_anyway).performScrollTo().performClick()
        compose.waitUntil(5_000) { source.undone == listOf("g") }
    }

    @Test fun aMutedGameSaysSoAndCanBeTurnedOn() {
        val source = FakeHelp().also { it.muted = true }
        card(source)
        node(R.string.adv_h_muted).assertExists()
        node(R.string.adv_h_unmute).assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        compose.waitUntil(5_000) { all(R.string.adv_h_muted).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun theSessionsSuggestionIsFoldedAndAppliesFromThere() {
        val source = FakeHelp().also { it.findings = listOf(buffer) }
        card(source)
        node(R.string.adv_h_none).assertExists()
        node(R.string.adv_t_audio).assertDoesNotExist()
        node(R.string.adv_h_review).assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        waitFor(R.string.adv_t_audio)
        node(R.string.adv_apply).performScrollTo().performClick()
        waitFor(R.string.adv_applied)
        assertEquals(listOf(buffer), source.applied)
    }

    @Test fun aSessionWithNothingToSuggestSaysSo() {
        card(FakeHelp())
        node(R.string.adv_h_review).performScrollTo().performClick()
        waitFor(R.string.adv_h_nothing)
    }

    /** The card takes no focus by itself; once the pressed button goes away, the fold has it. */
    private fun byController(fontScale: Float, x360: Boolean) {
        XdSkin.x360 = x360
        RuntimeEnvironment.setFontScale(fontScale)
        val source = FakeHelp(listOf(entry("now")), setOf("now"))
        card(source, mode = InputMode.CONTROLLER)
        compose.onAllNodes(isFocused()).assertCountEquals(0)
        node(R.string.xd_undo).performScrollTo()
        compose.onAllNodes(hasText(text(R.string.xd_undo))).onFirst()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        compose.waitForIdle()
        node(R.string.xd_undo).assertIsFocused()
        tap(NativeKeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitUntil(5_000) { source.undone.isNotEmpty() }
        compose.waitUntil(5_000) { focused(R.string.adv_h_review) }
    }

    @Test fun byControllerLargeText() = byController(1.3f, x360 = false)
    @Config(qualifiers = Phone.LAND) @Test fun byControllerLandscapeHugeTextX360() = byController(2f, x360 = true)
}
