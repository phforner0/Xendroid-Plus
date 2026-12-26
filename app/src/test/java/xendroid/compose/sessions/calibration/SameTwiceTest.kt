package xendroid.compose.sessions.calibration

import java.util.Random
import org.junit.Assert.assertTrue
import org.junit.Test
import xendroid.compose.sessions.Change
import xendroid.compose.sessions.HelpEntry
import xendroid.compose.sessions.HelpTrial
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionAdvice.Rule
import xendroid.compose.sessions.SessionCompare
import xendroid.compose.sessions.SessionDigest
import xendroid.compose.sessions.SessionFacts
import xendroid.compose.sessions.State
import xendroid.compose.sessions.TrialEvent
import xendroid.compose.sessions.Verdict

/**
 * Nothing changed between two sessions of a game, and one of them brought a suggestion up. That
 * one was picked for being bad, so the next looks better by itself: a comparison that calls it
 * help more than once in twenty has too low a limit.
 */
class SameTwiceTest {
    /** One game: its scenes, each with its own pace, visited in another mix every time it is played. */
    private abstract class Title(seed: Int) {
        protected val random = Random(seed.toLong())
        private var seeds = seed * 1000
        protected fun between(a: Int, b: Int) = a + random.nextInt(b - a + 1)
        protected fun play() = Play(++seeds)
        abstract val settings: Map<String, String>
        abstract fun session(): SessionFacts
    }

    private class Heavy(seed: Int) : Title(seed) {
        private val pace = between(32, 48)
        private val scenes = List(6) { (pace * (0.82 + random.nextDouble() * 0.36)).toInt() }
        override val settings = Sessions.scale(between(2, 3))
        override fun session(): SessionFacts {
            val p = play().go(between(20, 90), 60)
            repeat(between(3, 8)) { p.go(between(90, 400), scenes[random.nextInt(scenes.size)], between(1, 5)) }
            return Sessions.session(p, settings)
        }
    }

    /** [slowest]: the pace of its heaviest scenes. [limited]: from then on, held at 30. */
    private class Swinging(seed: Int, slowest: Int = 33) : Title(seed) {
        private val scenes = List(6) { between(slowest, 60) }
        var limited = false
        override val settings = emptyMap<String, String>()
        override fun session(): SessionFacts {
            val p = play()
            repeat(between(6, 16)) {
                val fps = scenes[random.nextInt(scenes.size)]
                if (limited && fps >= 30) p.go(between(40, 200), 30, 0) else p.go(between(40, 200), fps, if (limited) 1 else between(2, 9))
            }
            return Sessions.session(p, settings)
        }
    }

    private class Crackling(seed: Int) : Title(seed) {
        private val every = between(6, 20)
        private val late = between(20, 90)
        override val settings = emptyMap<String, String>()
        override fun session(): SessionFacts {
            val p = play()
            repeat(between(4, 9)) { p.go(between(90, 300), 30, each = (every * (0.6 + random.nextDouble() * 0.8)).toInt().coerceAtLeast(3), late = (late * (0.6 + random.nextDouble() * 0.8)).toInt()) }
            return Sessions.session(p, settings)
        }
    }

    private class Hot(seed: Int, from: Int = 500, to: Int = 1200) : Title(seed) {
        private val until = between(from, to)
        private val slowed = between(38, 48)
        override val settings = emptyMap<String, String>()
        override fun session(): SessionFacts {
            val cool = (until * (0.75 + random.nextDouble() * 0.5)).toInt()
            val start = 33f + random.nextInt(3)
            return Sessions.session(play().go(cool, 60, battery = start to 43f).go(between(400, 1500), slowed, 3, heat = 3, battery = 43f to 45f), settings)
        }
    }

    /** No warning, or one late: the battery alone, nearer the same end the warmer it starts. */
    private class Warm(seed: Int) : Title(seed) {
        private val until = between(500, 1200)
        private val slowed = between(38, 48)
        private val end = 44.5f + random.nextFloat() * 2
        override val settings = emptyMap<String, String>()
        override fun session(): SessionFacts {
            val start = 33f + random.nextFloat() * 3
            val top = end + (start - 34.5f) * 0.3f + (random.nextFloat() - 0.5f) * 1.2f
            return Sessions.session(play().go((until * (0.85 + random.nextDouble() * 0.3)).toInt(), 60, battery = start to top - 1)
                .go(900, slowed, 3, battery = top - 1 to top)
                // Played for longer, it gets there without any change.
                .also { if (random.nextInt(3) == 0) it.go(between(120, 1500), slowed, 3, battery = top to top, heat = 3) }, settings)
        }
    }

    private class Score(val pairs: Int, val better: Int, val worse: Int, val none: Int) {
        override fun toString() = "$pairs pairs: $better better, $worse worse, $none apart"
    }

    /** One pair of each game, with [before] sessions at hand when the suggestion comes. */
    private fun score(rule: Rule, before: Int, title: (Int) -> Title): Score {
        var pairs = 0; var better = 0; var worse = 0; var none = 0; var seed = 0
        while (pairs < 400 && seed < 4000) {
            val game = title(++seed)
            val earlier = mutableListOf<SessionDigest>()
            repeat(before) { earlier.add(0, game.session().digest()) }
            val base = game.session().copy(earlier = earlier)
            val found = SessionAdvice.of(base, SessionAdvice.Game(game.settings.keys, Sessions.saved(game.settings))).firstOrNull { it.rule == rule && it.values.isNotEmpty() } ?: continue
            val entry = HelpEntry(id = "e", rule = rule.id, change = found.values.mapValues { (_, to) -> Change(null, to) }, state = State.WAITING,
                base = SessionCompare.base(base), appliedAt = 0, updatedAt = 0)
            if (!SessionCompare.canTest(rule.id, entry.base.first(), "0.6.1")) continue
            pairs++
            // As the app does it, with a change that does nothing.
            val next = game.session().digest().let { it.copy(startedAt = 1, tested = it.tested + entry.change.mapValues { (_, c) -> c.wrote }) }
            when (HelpTrial.next(entry, TrialEvent.Session(next), 2).verdict) {
                Verdict.BETTER -> better++
                Verdict.WORSE -> worse++
                else -> none++
            }
        }
        return Score(pairs, better, worse, none)
    }

    private fun hold(rule: Rule, title: (Int) -> Title) {
        for (before in listOf(0, 3)) {
            val s = score(rule, before, title)
            println("A/A ${rule.id}, $before before: $s")
            assertTrue("$s", s.pairs >= 20)
            assertTrue("${rule.id} $s", s.better * 20 <= s.pairs)
            assertTrue("${rule.id} $s", (s.better + s.worse) * 20 <= s.pairs)
        }
    }

    @Test fun scale() = hold(Rule.SCALE_DOWN, ::Heavy)
    @Test fun steady() = hold(Rule.STEADY_30, ::Swinging)
    /** The limit doing what it is for, in a game with scenes below it: that is not worse. */
    @Test fun theLimitItselfIsNotWorse() {
        var pairs = 0; var worse = 0; var better = 0
        for (seed in 1..1500) {
            val game = Swinging(seed, slowest = 26)
            val base = game.session()
            val found = SessionAdvice.of(base, SessionAdvice.Game(emptySet(), Sessions.saved())).firstOrNull { it.rule == Rule.STEADY_30 && it.values.isNotEmpty() } ?: continue
            val entry = HelpEntry(id = "e", rule = found.rule.id, change = found.values.mapValues { (_, to) -> Change(null, to) }, state = State.WAITING,
                base = SessionCompare.base(base), appliedAt = 0, updatedAt = 0)
            game.limited = true
            pairs++
            when (SessionCompare.judge(entry, game.session().digest())) { Verdict.WORSE -> worse++; Verdict.BETTER -> better++; else -> {} }
        }
        println("fps-30 held at 30: $pairs pairs, $better better, $worse worse")
        assertTrue("$worse of $pairs", pairs >= 20 && worse * 20 <= pairs)
        assertTrue("$better of $pairs", better * 2 > pairs)
    }

    @Test fun audio() = hold(Rule.AUDIO_BUFFER, ::Crackling)
    @Test fun heat() = hold(Rule.HEAT) { Hot(it) }
    @Test fun heatByTheBattery() = hold(Rule.HEAT) { Warm(it) }
    /** The minutes are cut short, and few of them weigh more. */
    @Test fun earlyHeat() = hold(Rule.HEAT) { Hot(it, 125, 300) }
}
