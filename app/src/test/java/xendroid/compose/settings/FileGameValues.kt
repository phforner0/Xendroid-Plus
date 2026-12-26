package xendroid.compose.settings

import java.io.File

/**
 * [GameValues] over a real file under the real transaction ([ConfigFileTransaction]), one
 * "key=value" a line instead of TOML, whose reader is native. The hooks stand where a process can die.
 */
class FileGameValues(private val dir: File) : GameValues {
    /** Runs inside a swap, before and after the file is replaced. */
    var beforeWrite: () -> Unit = {}
    var afterWrite: () -> Unit = {}
    var onRead: () -> Unit = {}
    var global: Map<String, String?> = emptyMap()
    var gone: Set<String> = emptySet()

    private fun file(titleId: String) = File(dir, "$titleId.config")
    private fun parse(text: String?): Map<String, String> =
        text.orEmpty().lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    /** What the settings screens, a backup or the boot guard would leave there. */
    fun set(titleId: String, values: Map<String, String?>) = write(titleId) { it + values }
    fun replaceAll(titleId: String, values: Map<String, String>) = write(titleId) { values }
    fun all(titleId: String): Map<String, String> = parse(file(titleId).takeIf { it.isFile }?.readText())

    private fun write(titleId: String, change: (Map<String, String>) -> Map<String, String?>) = ConfigFileTransaction.update(file(titleId)) { text ->
        change(parse(text)).filterValues { it != null }.map { "${it.key}=${it.value}" }.joinToString("\n").ifEmpty { null }
    }

    override fun read(titleId: String, keys: Set<String>): Map<String, String?> {
        onRead()
        return all(titleId).let { now -> keys.associateWith { now[it] } }
    }

    override fun inherited(keys: Set<String>): Map<String, String?> = keys.associateWith { global[it] }

    override fun usable(key: String, value: String) = value !in gone

    override fun swap(titleId: String, expected: Map<String, String?>, writes: Map<String, String?>): Boolean {
        beforeWrite()
        var done = false
        write(titleId) { now -> if (expected.all { now[it.key] == it.value }) (now + writes).also { done = true } else now }
        afterWrite()
        return done
    }
}
