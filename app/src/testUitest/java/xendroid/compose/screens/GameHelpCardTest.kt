package xendroid.compose.screens

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xendroid.compose.AppContainer
import xendroid.compose.R
import xendroid.compose.sessions.Applied
import xendroid.compose.sessions.Certainty
import xendroid.compose.sessions.Change
import xendroid.compose.sessions.Evidence
import xendroid.compose.sessions.Finding
import xendroid.compose.sessions.GameHelp
import xendroid.compose.sessions.GameHelpStore
import xendroid.compose.sessions.HelpEntry
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionRun
import xendroid.compose.sessions.Source
import xendroid.compose.sessions.State
import xendroid.compose.sessions.HelpTrial
import xendroid.compose.sessions.TrialEvent
import xendroid.compose.sessions.Verdict
import xendroid.compose.sessions.Why
import xendroid.compose.settings.ConfigGameValues
import xendroid.compose.settings.ConfigStore
import xendroid.compose.settings.GameSettingsViewModel
import xendroid.compose.settings.Setting
import xendroid.compose.settings.SettingsSchema
import xendroid.compose.shots.Fixture
import xendroid.compose.shots.Phone
import xendroid.compose.shots.ShotApp
import xendroid.compose.shots.app
import xendroid.compose.shots.screen
import xendroid.compose.ui.advice.AdviceNotebook
import xendroid.compose.ui.advice.GameHelpCard
import xendroid.compose.ui.advice.GameHelpSource
import xendroid.compose.ui.advice.GameTestLine
import xendroid.compose.ui.advice.HelpChanges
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
        val decided = mutableListOf<TrialEvent>()
        override fun decide(titleId: String, entryId: String, choice: TrialEvent): HelpEntry? {
            decided += choice
            entries = entries.map { if (it.id == entryId) HelpTrial.next(it, choice, 0) else it }
            return entries.first { it.id == entryId }
        }
        override fun muted(titleId: String) = muted
        override fun unmute(titleId: String) { muted = false }
    }

    private fun card(source: FakeHelp, mode: InputMode = InputMode.TOUCH, run: SessionRun? = this.run, touchMode: Boolean = mode == InputMode.TOUCH) {
        // Out of touch mode a window has had its first press already.
        compose.app(mode, keys = !touchMode, touchMode = touchMode) {
            Column(Modifier.verticalScroll(rememberScrollState())) { GameHelpCard(title, "Halo 3", run, source) }
        }
        waitFor(R.string.adv_h_title)
    }

    /** The boot guard wrote in the notebook during a session, and the page was open behind it. */
    @Test fun aNewSessionReadsTheNotebookAgain() {
        val source = FakeHelp()
        var newest by mutableStateOf("r")
        compose.app(InputMode.TOUCH, keys = false, touchMode = true) { GameHelpCard(title, "Halo 3", run, source, newest) }
        waitFor(R.string.adv_h_none)
        source.entries = listOf(entry("back", State.CLOSED, Source.GUARD, listOf(Why.AUTO_REVERTED)))
        newest = "s"
        waitFor(R.string.adv_h_auto)
    }

    @Test fun aTestInProgressSaysSoAndCanBeUndone() {
        val source = FakeHelp(listOf(entry("t", State.WAITING)), setOf("t"))
        card(source)
        waitFor(R.string.adv_h_testing)
        node(R.string.adv_testing_now, 5).assertExists()
        node(R.string.xd_undo).performScrollTo().performClick()
        compose.waitUntil(5_000) { source.undone == listOf("t") }
    }

    @Test fun theOverviewLeadsToATestAndToNothingElse() {
        var opened = 0
        val source = FakeHelp(listOf(entry("t", State.READY).copy(verdict = Verdict.SAME)), setOf("t"))
        compose.app(InputMode.TOUCH) { GameTestLine("4D5307E6", null, { opened++ }, source) }
        waitFor(R.string.adv_line_answered)
        node(R.string.adv_line_answered).performClick()
        assertEquals(1, opened)
        source.entries = listOf(entry("t", State.KEPT))
        HelpChanges.count++
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text(R.string.adv_line_answered)).fetchSemanticsNodes().isEmpty() }
    }

    /** Closed without a choice on its sheet, the answer is still here to decide on. */
    @Test fun anAnswerWaitsForTheChoice() {
        val source = FakeHelp(listOf(entry("t", State.READY).copy(verdict = Verdict.BETTER)), setOf("t"))
        card(source, InputMode.CONTROLLER)
        waitFor(R.string.adv_v_better)
        node(R.string.adv_undo_change).assertExists()
        node(R.string.adv_test_more).assertExists()
        node(R.string.adv_keep).performScrollTo().performClick()
        waitFor(R.string.adv_h_kept)
        assertEquals(listOf<TrialEvent>(TrialEvent.Keep), source.decided)
        // The buttons went away: the focus is on what is left.
        compose.onNodeWithText(text(R.string.adv_h_review)).assertIsFocused()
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
        // The sheet reads as one node: its lines are seen one by one only in the unmerged tree.
        assertEquals(12, compose.onAllNodesWithText(text(R.string.adv_h_undone), useUnmergedTree = true).fetchSemanticsNodes().size)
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

    private fun waitForFocusOn(matcher: androidx.compose.ui.test.SemanticsMatcher) =
        compose.waitUntil(5_000) { compose.onAllNodes(isFocused() and matcher).fetchSemanticsNodes().isNotEmpty() }
    private val theCard get() = hasAnyDescendant(hasText(text(R.string.adv_h_title), ignoreCase = true))

    /** D10: "Turn on" goes away as it is pressed; with nothing else on the card, the card stays and has the focus. */
    @Test fun turningOnLeavesTheFocusOnTheCard() {
        card(FakeHelp().also { it.muted = true }, InputMode.CONTROLLER, run = null, touchMode = true)
        node(R.string.adv_h_unmute).performScrollTo().performClick()
        compose.waitUntil(5_000) { all(R.string.adv_h_muted).fetchSemanticsNodes().isEmpty() }
        waitForFocusOn(theCard)
        node(R.string.adv_h_none).assertExists()
    }

    @Test fun turningOnWithASessionLeavesTheFocusOnItsLine() {
        card(FakeHelp().also { it.muted = true }, InputMode.CONTROLLER, touchMode = true)
        node(R.string.adv_h_unmute).performScrollTo().performClick()
        waitForFocusOn(hasText(text(R.string.adv_h_review)))
    }

    @Test fun undoingWithNoSessionLeavesTheFocusOnTheNextUndoThenOnTheCard() {
        val source = FakeHelp(listOf(entry("a"), entry("b")), setOf("a", "b"))
        card(source, InputMode.CONTROLLER, run = null, touchMode = true)
        compose.onAllNodes(hasText(text(R.string.xd_undo))).onFirst().performScrollTo().performClick()
        compose.waitUntil(5_000) { all(R.string.xd_undo).fetchSemanticsNodes().size == 1 }
        waitForFocusOn(hasText(text(R.string.xd_undo)))
        tap(NativeKeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitUntil(5_000) { all(R.string.xd_undo).fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("b", "a"), source.undone)
        waitForFocusOn(theCard)
    }

    @Test fun undoingInTheWholeHistoryLeavesTheFocusOnItsClose() {
        val source = FakeHelp(List(7) { entry("e$it", State.CLOSED) }, setOf("e0"))
        card(source, InputMode.CONTROLLER, touchMode = true)
        node(R.string.adv_h_all, 7).performScrollTo().performClick()
        waitFor(R.string.xd_undo)
        waitForFocusOn(hasText(text(R.string.xd_undo)))
        node(R.string.xd_undo).performScrollTo().performClick()
        compose.waitUntil(5_000) { source.undone == listOf("e0") }
        waitForFocusOn(hasText(text(R.string.common_close)))
    }

    /** Only the width was the game's own: the height followed the global value. */
    @Test fun aScaleSetInOneDirectionIsNotCalledGlobal() {
        val one = entry("one").copy(rule = "scale-1x", change = mapOf(SessionAdvice.SCALE_X to Change("2", "1"), SessionAdvice.SCALE_Y to Change(null, "1")))
        card(FakeHelp(listOf(one)))
        val from = "2x / " + text(R.string.adv_value_global)
        node(R.string.adv_h_change, text(R.string.adv_label_scale), from, "1x").assertExists()
    }

    @Test fun aKeyboardKeepsTheFocusWithoutTheControllerLook() {
        val source = FakeHelp(listOf(entry("now")), setOf("now"))
        card(source, touchMode = false)
        node(R.string.xd_undo).performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        compose.waitForIdle()
        tap(NativeKeyEvent.KEYCODE_ENTER)
        compose.waitUntil(5_000) { source.undone.isNotEmpty() }
        waitForFocusOn(hasText(text(R.string.adv_h_review)))
    }

    // ---- D2: the settings of the same page ----

    private val scaleX = SettingsSchema.byKey[SessionAdvice.SCALE_X] as Setting.ListChoice
    private val files get() = ConfigStore(Fixture.context)
    private val book by lazy { GameHelpStore(java.io.File(Fixture.context.cacheDir, "page-help"), ConfigGameValues(files)) }
    private fun page(): GameSettingsViewModel =
        AppContainer(Fixture.context).gameSettingsViewModelFactory(title).create(GameSettingsViewModel::class.java)
            .also { vm -> Fixture.settleUntil { vm.ready.value } }
    private fun saved(): String? = files.openGameConfig(title).let { h ->
        try { h.getString(scaleX.section, scaleX.name) } finally { h.closeDiscard() }
    }
    private fun apply1x(): HelpEntry {
        var done: Applied? = null
        Fixture.io { done = book.apply(title, "scale-1x", mapOf(scaleX.key to "1"), emptyList(), trial = false) }
        return (done as Applied.Done).entry
    }

    @Test fun anEditThePageHasNotSavedIsWhatSelfHelpReplaces() {
        val page = page()
        page.onListChanged(scaleX, "3")
        val entry = apply1x()
        assertEquals("3", entry.change[scaleX.key]!!.before)
        assertEquals("the page shows it", "1", page.overrides.value[scaleX.key])
        page.flush()
        Fixture.settle()
        assertEquals("leaving the page does not bring the 3 back", "1", saved())
        Fixture.io { book.undo(title, entry.id) }
        assertEquals("3" to "3", page.overrides.value[scaleX.key] to saved())
    }

    @Test fun backToTheGlobalValuesTakesWhatSelfHelpApplied() {
        val page = page()
        val entry = apply1x()
        page.resetAll()
        page.flush()
        Fixture.settleUntil { saved() == null }
        assertNull(saved())
        var left: HelpEntry? = entry
        Fixture.io { left = book.undo(title, entry.id) }
        assertNull("nothing of it is left to undo", left)
    }

    @Test fun byControllerLargeText() = byController(1.3f, x360 = false)
    @Config(qualifiers = Phone.LAND) @Test fun byControllerLandscapeHugeTextX360() = byController(2f, x360 = true)
}
