package xendroid.compose.screens

import android.view.InputDevice
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xendroid.compose.AppContainer
import xendroid.compose.R
import xendroid.compose.data.PreferencesStore
import xendroid.compose.shots.Fixture
import xendroid.compose.shots.Phone
import xendroid.compose.shots.ShotApp
import xendroid.compose.shots.app
import xendroid.compose.ui.compress.GameCompressViewModel
import xendroid.compose.ui.design.InputMode
import xendroid.compose.ui.library.GameLibraryScreen
import xendroid.compose.ui.library.LibraryUiState

/** A tab with no games keeps the controller: LB and RB go on from it (#280). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = ShotApp::class, qualifiers = Phone.LAND)
class LibraryEmptyTabTest {
    @get:Rule val compose = createComposeRule()

    private fun press(code: Int) {
        for (action in listOf(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.ACTION_UP)) {
            compose.onRoot().performKeyPress(KeyEvent(NativeKeyEvent(0L, 0L, action, code, 0, 0, 7, 0, 0, InputDevice.SOURCE_GAMEPAD)))
        }
        compose.waitForIdle()
        Fixture.settle()
        compose.waitForIdle()
    }

    private fun tab(): String = compose.onAllNodes(isSelected()).fetchSemanticsNodes()
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.joinToString { it.text }

    private fun title(id: Int) = Fixture.context.getString(id).uppercase()

    /** Closing a sheet gives the window its focus back: it stays on the button the sheet came from. */
    @Test fun aWindowComingBackKeepsTheFocusWhereItWas() {
        val container = AppContainer(Fixture.context)
        val vm = Fixture.library(container)
        val compress = container.gameCompressViewModelFactory().create(GameCompressViewModel::class.java)
        val window = object : WindowInfo {
            override var isWindowFocused by mutableStateOf(true)
        }
        lateinit var focus: FocusManager
        compose.app(InputMode.CONTROLLER, keys = true) {
            focus = LocalFocusManager.current
            CompositionLocalProvider(LocalWindowInfo provides window) { GameLibraryScreen(vm, {}, {}, compress) }
        }
        Fixture.settle()
        compose.waitForIdle()
        fun leaveAndComeBack() {
            compose.runOnIdle { window.isWindowFocused = false }
            compose.waitForIdle()
            compose.runOnIdle { window.isWindowFocused = true }
            compose.waitForIdle()
            Fixture.settle()
            compose.waitForIdle()
        }

        val search = compose.onNodeWithContentDescription(Fixture.context.getString(R.string.lib_search))
        search.performSemanticsAction(SemanticsActions.RequestFocus)
        search.assertIsFocused()
        leaveAndComeBack()
        search.assertIsFocused()

        // With nothing focused the shelf takes it, or the controller keys would reach nothing.
        compose.runOnIdle { focus.clearFocus(force = true) }
        compose.waitForIdle()
        leaveAndComeBack()
        assertTrue(compose.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun lbAndRbLeaveAnEmptyFavourites() {
        val container = AppContainer(Fixture.context)
        val vm = Fixture.library(container)
        val compress = container.gameCompressViewModelFactory().create(GameCompressViewModel::class.java)
        Fixture.io {
            val preferences = PreferencesStore(Fixture.context)
            val marked = preferences.favoriteIds.first()
            (vm.state.value as LibraryUiState.Loaded).games
                .filter { it.identityKey in marked }
                .forEach { preferences.toggleFavorite(it) }
        }
        compose.app(InputMode.CONTROLLER, keys = true) {
            GameLibraryScreen(vm, {}, {}, compress)
        }
        Fixture.settle()
        compose.waitForIdle()
        assertEquals(title(R.string.xd_lib_recent), tab())

        // More than once: the focus request races the tab's own composition.
        repeat(5) {
            press(NativeKeyEvent.KEYCODE_BUTTON_R1)
            assertEquals(title(R.string.lib_favorites), tab())
            compose.onNodeWithText(Fixture.context.getString(R.string.xd_lib_empty_tab)).assertExists()
            assertTrue("the empty tab has the focus", compose.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty())
            press(NativeKeyEvent.KEYCODE_BUTTON_R1)
            assertEquals(title(R.string.xd_lib_all), tab())
            press(NativeKeyEvent.KEYCODE_BUTTON_L1)
            assertEquals(title(R.string.lib_favorites), tab())
            press(NativeKeyEvent.KEYCODE_BUTTON_L1)
            assertEquals(title(R.string.xd_lib_recent), tab())
        }
    }
}
