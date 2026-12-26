package xendroid.compose.screens

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import xendroid.compose.sessions.RunEventLog
import xendroid.compose.shots.Phone
import xendroid.compose.shots.ShotApp
import xendroid.compose.shots.app
import xendroid.compose.ui.design.InputMode
import xendroid.compose.ui.design.LocalSwapConfirm
import xendroid.compose.ui.design.XdAlertDialog
import xendroid.compose.ui.design.XdIcons
import xendroid.compose.ui.library.RunTimelineDialog
import xendroid.compose.ui.x360.X360Cell
import xendroid.compose.ui.x360.X360Look
import xendroid.compose.ui.x360.X360TileSheet
import xendroid.compose.ui.x360.X360TileSpec

/**
 * With A and B swapped, the Material dialogs take them as the sheets do: a Dialog's window does not
 * get the activity's translation. The keys go through the window's callback, as the system sends them.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = ShotApp::class, qualifiers = Phone.PORT)
class DialogPadKeysTest {
    @get:Rule val compose = createComposeRule()

    private var closed = 0

    private fun open(swap: Boolean, content: @Composable () -> Unit) {
        compose.app(InputMode.CONTROLLER) {
            CompositionLocalProvider(LocalSwapConfirm provides swap) { content() }
        }
    }

    /** A press and its release in the top dialog's window. */
    private fun pad(code: Int) {
        compose.runOnUiThread {
            val window = ShadowDialog.getShownDialogs().last { it.isShowing }.window!!
            val at = SystemClock.uptimeMillis()
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                window.callback.dispatchKeyEvent(
                    KeyEvent(at, at, action, code, 0, 0, 7, 0, 0, InputDevice.SOURCE_GAMEPAD)
                )
            }
        }
        compose.waitForIdle()
    }

    @Test fun aCancelsTheRunTimelineWhenSwapped() {
        open(swap = true) { RunTimelineDialog(RunEventLog(), onDismiss = { closed++ }) }
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(1, closed)
    }

    /**
     * A confirmation over a dialog is a window of its own: A closes only that one. Plain dialogs, as
     * a text field in Material's AlertDialog never goes idle under Robolectric.
     */
    @Test fun aCancelsOnlyTheTopDialogWhenSwapped() {
        var confirming by mutableStateOf(true)
        open(swap = true) {
            XdAlertDialog(onDismissRequest = { closed++ }, confirmButton = {}, text = { Text("Collections") })
            if (confirming) XdAlertDialog(onDismissRequest = { confirming = false }, confirmButton = {}, text = { Text("Delete?") })
        }
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertFalse(confirming)
        assertEquals(0, closed)
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(1, closed)
    }

    /** Its page takes A and B itself; only the device's own Back opens the Guide. */
    @Test fun aLeavesTheTilesPageWithoutTheGuideWhenSwapped() {
        var guide = 0
        val tile = X360TileSpec("test", X360Cell(0, 0), X360Look.Action("tile", XdIcons.check), onActivate = {})
        open(swap = true) { X360TileSheet(tile, onDismiss = { closed++ }, onOpenGuide = { guide++ }) }
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(1, 0), listOf(closed, guide))
    }

    @Test fun aDoesNotCancelWithoutTheSwap() {
        open(swap = false) { RunTimelineDialog(RunEventLog(), onDismiss = { closed++ }) }
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(0, closed)
    }
}
