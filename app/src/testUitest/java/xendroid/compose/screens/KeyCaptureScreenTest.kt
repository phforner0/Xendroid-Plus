package xendroid.compose.screens

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyPress
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xendroid.compose.R
import xendroid.compose.data.KeymapStore
import xendroid.compose.shots.Fixture
import xendroid.compose.shots.Phone
import xendroid.compose.shots.ShotApp
import xendroid.compose.shots.app
import xendroid.compose.ui.design.InputMode
import xendroid.compose.ui.keymap.KeymapScreen
import xendroid.compose.ui.keymap.KeymapViewModel

/** A button with key code 0 must not erase the binding the capture sheet is changing. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = ShotApp::class, qualifiers = Phone.LAND)
class KeyCaptureScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aKeyWithoutACodeLeavesTheSheetWaiting() {
        val vm = KeymapViewModel(KeymapStore(Fixture.context))
        compose.app(InputMode.CONTROLLER, touchMode = true) { KeymapScreen(vm, onBack = {}, inGame = true) }
        Fixture.settle(40)
        compose.waitForIdle()
        compose.onNode(isFocused()).performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_DPAD_CENTER)))
        compose.onNode(isFocused()).performKeyPress(KeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_UP, NativeKeyEvent.KEYCODE_DPAD_CENTER)))
        compose.waitForIdle()

        val sheet = compose.onNode(isFocused() and hasAnyAncestor(isDialog()), useUnmergedTree = true)
        fun send(action: Int, code: Int) {
            sheet.performKeyPress(KeyEvent(NativeKeyEvent(action, code)))
            compose.waitForIdle()
        }
        send(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_UNKNOWN)
        send(NativeKeyEvent.ACTION_UP, NativeKeyEvent.KEYCODE_UNKNOWN)
        sheet.assertExists()
        compose.onNodeWithText(Fixture.context.getString(R.string.xd_km_unusable)).assertExists()

        send(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_BUTTON_A)
        send(NativeKeyEvent.ACTION_UP, NativeKeyEvent.KEYCODE_BUTTON_A)
        sheet.assertDoesNotExist()
    }
}
