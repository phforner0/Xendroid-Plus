package xendroid.compose.settings

import java.io.File
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs
import xendroid.compose.sessions.Change
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionFacts
import xendroid.compose.sessions.SessionRun

/**
 * A game's own values ("Section|name" to raw; null = none, it follows the global one), compared
 * before anything is written: the settings screens, the in-game menu, a restored backup and the
 * boot guard write the same file. An interface because the TOML reader is native.
 */
interface GameValues {
    fun read(titleId: String, keys: Set<String>): Map<String, String?>

    /** What a game with no value of its own runs with; null = not known. */
    fun inherited(keys: Set<String>): Map<String, String?>

    /** Writes [writes] if the game still holds every [expected] value: all of it or nothing (false). */
    fun swap(titleId: String, expected: Map<String, String?>, writes: Map<String, String?>): Boolean

    /** Whether [value] can still be put back: a driver file may have been removed. */
    fun usable(key: String, value: String): Boolean = true

    /**
     * Puts back what [change] replaced where the game still holds what it wrote. Returns the
     * settings left alone: they hold neither value, so someone else chose them since.
     */
    fun revertIfOurs(titleId: String, change: Map<String, Change>): Set<String> {
        repeat(ATTEMPTS) {
            val now = read(titleId, change.keys)
            val ours = change.filter { (key, c) -> !sameValue(c.before, c.wrote) && sameValue(now[key], c.wrote) }
            if (ours.isEmpty() || swap(titleId, ours.keys.associateWith { now[it] }, ours.mapValues { it.value.before })) {
                return change.filter { (key, c) -> key !in ours && !sameValue(now[key], c.before) }.keys
            }
            // Written in between: look again, the newer value may be the player's.
        }
        error("The game's settings keep changing")
    }

    private companion object {
        const val ATTEMPTS = 5
    }
}

/** Whether two raw values are the same setting: the native side gives "0.1" back as "0.100000". */
fun sameValue(a: String?, b: String?): Boolean {
    if (a == b) return true
    val x = a?.toDoubleOrNull() ?: return false
    val y = b?.toDoubleOrNull() ?: return false
    return abs(x - y) < 1e-6
}

/** The settings pages open in this process: their edits stay in memory until the page is left. */
object OpenGameEditors {
    interface Editor {
        val titleId: String
        /** Writes what was edited so far. Throws when it cannot. */
        fun save()
        /** Someone else wrote this game's settings. */
        fun reread()
    }

    // Weak: a page that is gone is not kept for this.
    private val open: MutableSet<Editor> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))
    fun add(editor: Editor) { open += editor }
    fun remove(editor: Editor) { open -= editor }

    /** Off the main thread, like the rest: so what is read next is what the player sees. */
    fun save(titleId: String) = of(titleId).forEach { it.save() }
    fun reread(titleId: String) = of(titleId).forEach { it.reread() }

    private fun of(titleId: String) = synchronized(open) { open.filter { it.titleId.equals(titleId, ignoreCase = true) } }
}

/**
 * [GameValues] over the game's TOML. Every write is [GameSettingsRepository.applyPlan]'s. Reads
 * files. An open settings page ([OpenGameEditors]) is saved before it looks and reads again after it wrote.
 */
class ConfigGameValues(private val store: ConfigStore) : GameValues {
    override fun read(titleId: String, keys: Set<String>): Map<String, String?> {
        OpenGameEditors.save(titleId)
        return values(store.openGameConfig(titleId), keys)
    }

    override fun inherited(keys: Set<String>): Map<String, String?> {
        val global = try {
            values(store.openLiveSnapshot(), keys)
        } catch (_: Exception) {
            return emptyMap()
        }
        return global.mapValues { (key, value) -> value ?: untouched.effective(key) }
    }

    override fun swap(titleId: String, expected: Map<String, String?>, writes: Map<String, String?>): Boolean = try {
        OpenGameEditors.save(titleId)
        GameSettingsRepository(store, titleId).applyPlan(expected, writes)
        OpenGameEditors.reread(titleId)
        true
    } catch (_: GameSettingsRepository.StalePlanException) {
        false
    }

    override fun usable(key: String, value: String): Boolean =
        key != SessionAdvice.DRIVER || File(value).let { !it.isAbsolute || it.isFile }

    private fun values(handle: ConfigHandle, keys: Set<String>): Map<String, String?> = try {
        keys.associateWith { handle.getString(it.substringBefore('|'), it.substringAfter('|')) }
    } finally {
        handle.closeDiscard()
    }

    /** A session with nothing changed ran with the core's defaults: what a key missing from the global file means. */
    private val untouched = SessionFacts(SessionRun(runId = "", state = RunState.ENDED, launchSource = "", gamePath = "",
        buildVersion = "", pid = 0, startedAt = 0, lastSeenAt = 0, changedSettings = emptyList()))
}
