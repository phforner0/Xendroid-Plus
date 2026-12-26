package xendroid.compose.sessions.calibration

import java.math.BigInteger
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xendroid.compose.sessions.Certainty
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionAdvice.Rule

/**
 * The rules of now and those of 0.6.0 over the same sessions. A third of them, picked by a hash of
 * their name, is for validation: a limit is never moved to please one of those.
 */
class CalibrationTest {
    /** One finding of either version, as the score sees it. */
    private class Said(val rule: Rule, val writes: Set<String>, val certainty: Certainty)

    private enum class Mark { HIT, FALSE_ALARM, MISS, UNSURE }

    private val cases = CalibrationCases.all
    private fun validation(case: Case) = BigInteger(1, MessageDigest.getInstance("SHA-256").digest(case.id.toByteArray())).mod(BigInteger.valueOf(3)) == BigInteger.ZERO

    private fun now(case: Case): List<Said> = if (!SessionAdvice.worthALook(case.facts)) emptyList()
        else SessionAdvice.of(case.facts, case.game).map { Said(it.rule, it.values.keys, it.certainty) }

    /** It had no word for doubt: every suggestion was a statement. */
    private fun legacy(case: Case): List<Said> = if (!LegacyAdvice.worthALook(case.facts.run)) emptyList()
        else LegacyAdvice.of(case.facts.run, case.game.saved, case.game.own, events = case.facts.events).map { Said(it.rule, it.values.keys, Certainty.PROVEN) }

    private fun marks(case: Case, said: List<Said>): List<Pair<Rule, Mark>> {
        val answer = case.answer
        val out = mutableListOf<Pair<Rule, Mark>>()
        for (s in said) out += s.rule to when {
            answer is Answer.Finds && answer.rule == s.rule && answer.writes == s.writes -> Mark.HIT
            answer is Answer.CannotTell && answer.rule == s.rule && s.certainty == Certainty.UNKNOWN -> Mark.UNSURE
            else -> Mark.FALSE_ALARM
        }
        if (answer is Answer.Finds && said.none { it.rule == answer.rule }) out += answer.rule to Mark.MISS
        if (answer is Answer.CannotTell && said.none { it.rule == answer.rule }) out += answer.rule to Mark.UNSURE
        return out
    }

    private fun count(part: List<Case>, say: (Case) -> List<Said>): Map<Pair<Rule, Mark>, Int> = part.flatMap { marks(it, say(it)) }.groupingBy { it }.eachCount()

    private fun table(name: String, part: List<Case>): String {
        val old = count(part, ::legacy)
        val new = count(part, ::now)
        fun row(by: Map<Pair<Rule, Mark>, Int>, rule: Rule) = Mark.entries.joinToString(" ") { "%4d".format(by[rule to it] ?: 0) }
        return "$name: ${part.size} cases, ${part.count { it.good }} good (hits, false alarms, misses, cannot tell)\n" +
            "%-14s %-20s %s\n".format("rule", "0.6.0", "now") + Rule.entries.joinToString("\n") { "%-14s %s  %s".format(it.id, row(old, it), row(new, it)) }
    }

    @Test fun theSetIsLargeEnoughAndSplitByName() {
        assertEquals(cases.size, cases.map { it.id }.toSet().size)
        assertTrue("${cases.size}", cases.size >= 60)
        assertTrue(cases.count { it.good } >= 20)
        assertTrue("${cases.count(::validation)}", cases.count(::validation) in cases.size / 4..cases.size / 2)
        assertTrue("every rule has a case", Rule.entries.all { r -> cases.any { c -> (c.answer as? Answer.Finds)?.rule == r } })
    }

    @Test fun aGoodSessionShowsNothing() {
        val alarms = cases.filter { it.good }.associate { c -> c.id to now(c).map { it.rule.id } }.filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, List<String>>(), alarms)
    }

    /** Beyond the named ones: a steady game with everything that is no problem, in any mix. */
    @Test fun goodSessionsOfEveryShapeShowNothing() {
        val random = java.util.Random(61)
        repeat(300) { i ->
            val pace = if (random.nextBoolean()) 30 else 60
            val limit = listOf(0, 60, pace)[random.nextInt(3)]
            val settings = Sessions.scale(1 + random.nextInt(3)) + (SessionAdvice.FPS_LIMIT to "$limit")
            val menus = random.nextInt(16)
            val seconds = 400 + random.nextInt(4000)
            val warm = 34f + random.nextInt(8)
            val play = Play(i, limit).go(40, pace, each = 4, shaderMs = 300, pipelines = 200, late = random.nextInt(100))
                .go(seconds * menus / 100, if (limit == 30) 30 else 60)
                .go(seconds, pace, each = 20 + random.nextInt(200), hitches = random.nextInt(9), late = random.nextInt(30), battery = warm to warm + random.nextInt(7),
                    heat = if (random.nextInt(4) == 0) 3 else random.nextInt(3))
            val facts = Sessions.session(play, settings)
            assertEquals("$i", emptyList<Rule>(), SessionAdvice.of(facts, SessionAdvice.Game(settings.keys, Sessions.saved(settings))).map { it.rule })
        }
    }

    private fun hold(part: List<Case>) {
        val wrong = part.associate { c -> c.id to marks(c, now(c)).filter { it.second == Mark.FALSE_ALARM || it.second == Mark.MISS } }.filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, Any>(), wrong)
        for (case in part) {
            val answer = case.answer as? Answer.Finds ?: continue
            // A lower ordinal is surer.
            assertTrue(case.id, now(case).first { it.rule == answer.rule }.certainty >= answer.atMost)
        }
    }

    @Test fun theTuningSetIsAnswered() {
        val part = cases.filterNot(::validation)
        println(table("tuning", part))
        hold(part)
    }

    @Test fun theValidationSetIsAnswered() {
        val part = cases.filter(::validation)
        println(table("validation", part))
        hold(part)
    }

    @Test fun noRuleIsWorseThanBefore() {
        for (part in listOf(cases.filter(::validation), cases.filterNot(::validation))) {
            val old = count(part, ::legacy)
            val new = count(part, ::now)
            for (rule in Rule.entries) {
                assertTrue(rule.id, (new[rule to Mark.HIT] ?: 0) >= (old[rule to Mark.HIT] ?: 0))
                assertTrue(rule.id, (new[rule to Mark.FALSE_ALARM] ?: 0) <= (old[rule to Mark.FALSE_ALARM] ?: 0))
            }
        }
    }

    @Test fun everyFindingHasEvidence() {
        for (case in cases) for (f in SessionAdvice.of(case.facts, case.game, max = 9)) {
            assertTrue(case.id, f.evidence.isNotEmpty())
            for (e in f.evidence) assertEquals("${case.id} ${e.text}", AdviceTexts.EVIDENCE[e.text], e.args.size)
            f.against?.let { assertEquals("${case.id} ${it.text}", AdviceTexts.AGAINST[it.text], it.args.size) }
            assertTrue(case.id, SessionAdvice.title(f) in AdviceTexts.TITLES)
            assertTrue(case.id, (f.evidence + listOfNotNull(f.against)).all { e -> e.args.none { it.isBlank() } })
        }
    }

    @Test fun onlyReportedFactsAreProven() {
        for (case in cases) for (f in SessionAdvice.of(case.facts, case.game, max = 9)) if (f.certainty == Certainty.PROVEN) {
            assertTrue("${case.id} ${f.rule.id}", f.rule in setOf(Rule.CRASH, Rule.MEMORY) && f.values.isEmpty())
        }
    }
}
