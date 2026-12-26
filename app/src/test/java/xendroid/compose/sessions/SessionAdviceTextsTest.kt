package xendroid.compose.sessions

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import xendroid.compose.sessions.calibration.AdviceTexts

/**
 * The rules name their texts and know no Android: what they name has to exist, with the arguments
 * they pass, and the sheet has to reach it. Read from the sources, so a name cannot drift.
 */
class SessionAdviceTextsTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun texts(dir: String): Map<String, String> =
        File(main, "res/$dir").listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }.orEmpty()
            .flatMap { file ->
                val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
                (0 until nodes.length).map { i -> (nodes.item(i) as Element).let { it.getAttribute("name") to it.textContent } }
            }.filter { it.first.startsWith("adv_") }.toMap()

    private val languages = listOf("values", "values-pt-rBR")
    private val named: Map<String, Int> = AdviceTexts.TITLES.associateWith { 0 } + AdviceTexts.EVIDENCE + AdviceTexts.AGAINST

    private fun source(path: String) = File(main, "java/xendroid/compose/$path").readText()
    private val host by lazy { source("ui/advice/SessionAdviceHost.kt") }
    private val kotlin by lazy {
        File(main, "java").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
    }

    private fun arguments(text: String) = Regex("%(\\d+)\\$[sd]").findAll(text).map { it.groupValues[1].toInt() }.toSortedSet().toList()

    @Test fun theListIsWhatTheRulesSay() {
        val said = Regex("\"(adv_[a-z0-9_]+)\"").findAll(source("sessions/SessionAdvice.kt")).map { it.groupValues[1] }.toSortedSet()
        assertEquals(named.keys.toSortedSet(), said)
    }

    @Test fun everyNamedTextExistsWithItsArguments() {
        val wrong = languages.flatMap { dir ->
            val have = texts(dir)
            named.mapNotNull { (name, count) ->
                val text = have[name] ?: return@mapNotNull "$dir/$name is missing"
                "$dir/$name takes ${arguments(text)}, the rules give $count".takeIf { arguments(text) != (1..count).toList() }
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** By id, not looked up by name: the APK's resource shrinker keeps only what the code points at. */
    @Test fun theSheetPointsAtEveryNamedText() {
        assertTrue("texts are not looked up by name", "getIdentifier" !in host)
        val missing = named.keys.filter { "\"$it\" -> R.string.$it" !in host }
        assertEquals("", missing.joinToString("\n"))
    }

    @Test fun everyCertaintyIsAWord() {
        for (certainty in listOf("proven", "likely", "possible", "unknown")) {
            for (dir in languages) assertTrue("$dir/adv_sure_$certainty", "adv_sure_$certainty" in texts(dir))
            assertTrue(certainty, "Certainty.${certainty.uppercase()} -> R.string.adv_sure_$certainty" in host)
        }
    }

    @Test fun adviceTextsFitIn90Characters() {
        val long = languages.flatMap { dir ->
            texts(dir).map { (name, text) -> name to text.replace("\\", "").replace("%%", "%") }
                .filter { it.second.length > 90 }.map { "$dir/${it.first}: ${it.second.length}" }
        }
        assertEquals("", long.joinToString("\n"))
    }

    @Test fun noAdviceTextIsLeftUnused() {
        for (dir in languages) {
            val unused = texts(dir).keys.filter { it !in named && !Regex("R\\.string\\.$it\\b").containsMatchIn(kotlin) }
            assertEquals("$dir: texts nothing shows", "", unused.sorted().joinToString("\n"))
        }
    }

    /** They follow "Against it: " in the same sentence. */
    @Test fun whatWeighsAgainstContinuesTheSentence() {
        for (dir in languages) {
            val have = texts(dir)
            for (name in AdviceTexts.AGAINST.keys) {
                val text = have[name] ?: continue
                assertTrue("$dir/$name starts in capitals: $text", text.first().isLowerCase())
            }
        }
    }
}
