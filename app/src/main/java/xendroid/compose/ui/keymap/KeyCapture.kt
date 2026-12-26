package xendroid.compose.ui.keymap

/**
 * The press the capture sheet is waiting on. Key code 0 (KEYCODE_UNKNOWN, the extra buttons of many
 * pads) cannot be bound: 0 is how "no key" is stored.
 */
internal class KeyCapture {
    private var held = 0

    /** False when this key cannot be used. */
    fun down(keyCode: Int, repeatCount: Int): Boolean {
        if (keyCode == 0) return false
        if (repeatCount == 0 && held == 0) held = keyCode
        return true
    }

    /** True when this release ends the press the sheet took. */
    fun ends(keyCode: Int): Boolean = keyCode != 0 && keyCode == held
}
