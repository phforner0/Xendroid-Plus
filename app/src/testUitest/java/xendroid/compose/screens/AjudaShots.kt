package xendroid.compose.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xendroid.compose.sessions.Change
import xendroid.compose.sessions.GameHelp
import xendroid.compose.sessions.HelpEntry
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionDigest
import xendroid.compose.sessions.SessionRun
import xendroid.compose.sessions.State
import xendroid.compose.sessions.TrialEvent
import xendroid.compose.sessions.Verdict
import xendroid.compose.sessions.Why
import xendroid.compose.shots.Phone
import xendroid.compose.shots.ShotApp
import xendroid.compose.shots.app
import xendroid.compose.shots.screen
import xendroid.compose.ui.advice.AdviceNotebook
import xendroid.compose.ui.advice.GameHelpCard
import xendroid.compose.ui.advice.GameHelpSource
import xendroid.compose.ui.advice.HelpShelf
import xendroid.compose.ui.advice.SessionReview
import xendroid.compose.ui.advice.TrialResultSheet
import xendroid.compose.ui.advice.TrialReview
import xendroid.compose.ui.design.InputMode
import xendroid.compose.ui.design.XdSkin
import xendroid.compose.ui.ingame.BootTrap
import xendroid.compose.ui.ingame.BootTrapId
import xendroid.compose.ui.ingame.LaunchFailure
import xendroid.compose.ui.ingame.LaunchFailureScreen

/** The test of a change, on both looks, both ways up and at the text sizes players use. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = ShotApp::class, qualifiers = Phone.PORT)
class AjudaShots {
    @get:Rule val compose = createComposeRule()

    @After fun standard() {
        XdSkin.x360 = false
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun look(x360: Boolean, font: Float) {
        XdSkin.x360 = x360
        RuntimeEnvironment.setFontScale(font)
    }

    private fun digest(fps: Int, low: Int) = SessionDigest("r", 0, "v", medianFps = fps, lowFps = low, playedMs = 25 * 60_000)
    private fun entry(state: State, verdict: Verdict? = null, vararg why: Why) = HelpEntry(id = "e", rule = "scale-1x",
        change = mapOf(SessionAdvice.SCALE_X to Change("2", "1"), SessionAdvice.SCALE_Y to Change("2", "1")), state = state, verdict = verdict,
        why = why.toList(), base = listOf(digest(41, 28)), result = digest(52, 38), appliedAt = 0, updatedAt = 0)

    private fun result(name: String, entry: HelpEntry, mode: InputMode, x360: Boolean = false, font: Float = 1f) {
        look(x360, font)
        compose.app(mode, keys = mode == InputMode.CONTROLLER) { TrialResultSheet(TrialReview("4D5307E6", "Halo 3", entry), {}) }
        compose.mainClock.advanceTimeBy(700)
        compose.screen("ajuda/$name")
    }

    private fun card(name: String, entry: HelpEntry, x360: Boolean = false, font: Float = 1f) {
        look(x360, font)
        val source = object : GameHelpSource {
            override fun shelf(titleId: String) = HelpShelf(GameHelp(titleId = titleId, device = "", entries = listOf(entry)), setOf("e"))
            override fun suggestions(run: SessionRun, titleId: String, name: String): SessionReview = error("not here")
            override fun notebook(review: SessionReview): AdviceNotebook = error("not here")
            override fun undo(titleId: String, entryId: String): HelpEntry? = null
            override fun decide(titleId: String, entryId: String, choice: TrialEvent): HelpEntry? = null
            override fun muted(titleId: String) = false
            override fun unmute(titleId: String) = Unit
        }
        compose.app(InputMode.TOUCH) { Column(Modifier.padding(12.dp)) { GameHelpCard("4D5307E6", "Halo 3", null, source) } }
        Thread.sleep(300)
        compose.screen("ajuda/$name")
    }

    @Test fun resultPortrait() = result("resultado-retrato", entry(State.READY, Verdict.BETTER), InputMode.TOUCH)
    @Config(qualifiers = Phone.LAND) @Test fun resultController() = result("resultado-paisagem-controle", entry(State.READY, Verdict.NOT_OPEN), InputMode.CONTROLLER)
    @Config(qualifiers = Phone.LAND) @Test fun result360() = result("resultado-paisagem-360", entry(State.READY, Verdict.BETTER), InputMode.CONTROLLER, x360 = true, font = 1.3f)
    @Test fun resultLargest() = result("resultado-fonte-2", entry(State.READY, Verdict.INCONCLUSIVE, Why.SETTINGS), InputMode.TOUCH, font = 2f)
    @Test fun cardTesting() = card("cartao-em-teste-fonte-13", entry(State.WAITING), font = 1.3f)
    @Test fun cardAnswered360() = card("cartao-resultado-360", entry(State.READY, Verdict.SAME), x360 = true)

    private fun failure(name: String, x360: Boolean, font: Float) {
        look(x360, font)
        compose.app(InputMode.CONTROLLER, keys = true) {
            LaunchFailureScreen(LaunchFailure("boom", LaunchFailure.Kind.CORE, listOf("last log line")), null, onBack = {}, onRetry = {}, onShareLogs = {},
                traps = listOf(BootTrap(BootTrapId.TRIAL, false)), trapActions = BootTrapId.values().associateWith { {} }, turnipInstalled = true,
                trial = entry(State.WAITING))
        }
        compose.screen("ajuda/$name")
    }

    @Config(qualifiers = Phone.LAND) @Test fun failureLandscape() = failure("falha-paisagem", false, 1f)
    @Test fun failure360() = failure("falha-retrato-360-fonte-13", true, 1.3f)
}
