package xendroid.compose.screens

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import xendroid.compose.R
import xendroid.compose.data.GameCollection
import xendroid.compose.sessions.RunEventLog
import xendroid.compose.shots.Fixture
import xendroid.compose.shots.Phone
import xendroid.compose.shots.ShotApp
import xendroid.compose.shots.app
import xendroid.compose.ui.design.InputMode
import xendroid.compose.ui.design.LocalSwapConfirm
import xendroid.compose.ui.library.CollectionsDialog
import xendroid.compose.ui.library.CompatibilityRatingDialog
import xendroid.compose.ui.library.RunTimelineDialog
import xendroid.compose.ui.settings.CommunityShareDialog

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

    private fun text(id: Int) = Fixture.context.getString(id)

    @Test fun aCancelsTheRunTimelineWhenSwapped() {
        open(swap = true) { RunTimelineDialog(RunEventLog(), onDismiss = { closed++ }) }
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(1, closed)
    }

    @Test fun aCancelsTheRatingWhenSwapped() {
        open(swap = true) { CompatibilityRatingDialog(current = null, onDismiss = { closed++ }, onSave = { _, _ -> }) }
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(1, closed)
    }

    @Test fun aCancelsTheCommunityShareWhenSwapped() {
        open(swap = true) {
            CommunityShareDialog("https://community.example", draftOf = { _, _, _ -> null },
                onShare = { _, _, _ -> }, onDismiss = { closed++ })
        }
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(1, closed)
    }

    /** The confirmation over the collections is a window of its own: A closes it and deletes nothing. */
    @Test fun aCancelsOnlyTheDeleteConfirmationWhenSwapped() {
        var deleted = 0
        open(swap = true) {
            CollectionsDialog("Halo 3", "halo", listOf(GameCollection("Shooters", emptyList())),
                onSetMember = { _, _ -> }, onCreate = {}, onDelete = { deleted++ }, onDismiss = { closed++ })
        }
        compose.onNodeWithText(text(R.string.common_delete)).performClick()
        compose.waitForIdle()
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(0, deleted)
        assertEquals(0, closed)
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(1, closed)
    }

    @Test fun aDoesNotCancelWithoutTheSwap() {
        open(swap = false) { RunTimelineDialog(RunEventLog(), onDismiss = { closed++ }) }
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(0, closed)
    }
}
