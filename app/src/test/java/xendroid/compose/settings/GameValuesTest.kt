package xendroid.compose.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xendroid.compose.sessions.Change

class GameValuesTest {
    @get:Rule val folder = TemporaryFolder()
    private val game = "4D5307E6"
    private val limit = "GPU|framerate_limit"
    private val scale = "GPU|draw_resolution_scale_x"
    private val change = mapOf(limit to Change("60", "30"), scale to Change(null, "1"))

    @Test fun undoTouchesOnlyWhatIsStillOurs() {
        val values = FileGameValues(folder.root)
        values.set(game, mapOf(limit to "30", scale to "3", "HID|vibration" to "false"))
        assertEquals("the player's own value is told", setOf(scale), values.revertIfOurs(game, change))
        assertEquals(mapOf(limit to "60", scale to "3", "HID|vibration" to "false"), values.all(game))
        // Again: nothing of ours is left, and what is back where it was is nobody's.
        assertEquals(setOf(scale), values.revertIfOurs(game, change))
        assertEquals("60", values.all(game)[limit])
    }

    @Test fun aValueWithNoneBeforeIsRemoved() {
        val values = FileGameValues(folder.root)
        values.set(game, mapOf(limit to "30", scale to "1"))
        assertEquals(emptySet<String>(), values.revertIfOurs(game, change))
        assertEquals(mapOf(limit to "60"), values.all(game))
    }

    @Test fun aValueWrittenDuringTheUndoStays() {
        val values = FileGameValues(folder.root)
        values.set(game, mapOf(limit to "30", scale to "1"))
        var first = true
        values.beforeWrite = { if (first) { first = false; values.set(game, mapOf(scale to "2")) } }
        assertEquals(setOf(scale), values.revertIfOurs(game, change))
        assertEquals(mapOf(limit to "60", scale to "2"), values.all(game))
    }

    @Test fun numbersReadBackAreTheSameValue() {
        assertTrue(sameValue("0.1", "0.100000"))
        assertTrue(sameValue(null, null))
        assertFalse("no value of its own is not the global's", sameValue(null, "0"))
        assertFalse(sameValue("", "0"))
        assertFalse(sameValue("1", "2"))
        assertFalse(sameValue("/a/libvulkan.so", "/b/libvulkan.so"))
    }
}
