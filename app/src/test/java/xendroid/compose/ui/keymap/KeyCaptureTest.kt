package xendroid.compose.ui.keymap

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyCaptureTest {
    @Test fun aKeyIsTakenAsItIsLetGo() {
        val press = KeyCapture()
        assertTrue(press.down(96, repeatCount = 0))
        assertFalse("another key's release", press.ends(97))
        assertTrue(press.ends(96))
    }

    /** A release of the press that opened the sheet, or of a repeat, ends nothing. */
    @Test fun aReleaseWithoutItsPressIsIgnored() {
        val press = KeyCapture()
        assertFalse(press.ends(96))
        press.down(96, repeatCount = 1)
        assertFalse(press.ends(96))
    }

    /** Code 0 means "no key" in the store: taking it would erase the binding. */
    @Test fun aKeyWithoutACodeIsRefusedAndTheSheetGoesOnWaiting() {
        val press = KeyCapture()
        assertFalse(press.down(0, repeatCount = 0))
        assertFalse(press.ends(0))
        assertTrue(press.down(188, repeatCount = 0))
        assertFalse(press.ends(0))
        assertTrue(press.ends(188))
    }

    @Test fun theFirstKeyHeldWins() {
        val press = KeyCapture()
        press.down(96, repeatCount = 0)
        press.down(97, repeatCount = 0)
        assertFalse(press.ends(97))
        assertTrue(press.ends(96))
    }
}
