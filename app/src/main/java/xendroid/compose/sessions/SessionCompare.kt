package xendroid.compose.sessions

import kotlin.math.abs
import xendroid.compose.sessions.SessionAdvice.Rule
import xendroid.compose.settings.sameValue

/**
 * Whether two sessions of a game can be compared, and what a change did between them. Two
 * sessions played on different days are never proof: the limits here ask for more than the
 * difference two of the same would have, and the texts say "seems".
 */
object SessionCompare {
    /** The 5% slowest of 300 s are 15 seconds; of a minute, 3. */
    const val MIN_SECONDS = SessionFacts.MIN_SECONDS
    private const val MIN_GAIN_FPS = 3.0
    /** Of two sessions with nothing changed, fewer than one in twenty pairs may look apart (SameTwiceTest). */
    private const val MIN_GAIN = 0.2
    private const val MIN_SHARE = 0.3
    /** Ten minutes, and twice what it took to close, before "it did not close" says something. */
    private const val CLEAN_MS = 10 * 60_000L
    private const val HEAT_TIMES = 1.6
    /** Early on, half as long again is seconds. */
    private const val HEAT_MINUTES = 3
    private const val COOLER_C = 2f
    private const val GENERATION = 0.5
    private const val SLOWER = 0.15
    /** What asks less of the phone, besides the rule about the heat itself. */
    private val COOLING = setOf(Rule.SCALE_DOWN.id, Rule.STEADY_30.id)
    /** The settings of a boot-to-boot comparison a reset may touch are more than these. */
    private val TESTED get() = SessionFacts.TESTED

    /** The phone's own driver keeps a game open and may slow it down: that is said, not judged. A base that fell in the menus tells no pace. */
    fun slower(entry: HelpEntry): Boolean {
        val was = entry.base.firstOrNull()?.takeIf { entry.rule == Rule.SYSTEM_DRIVER.id && entry.verdict == Verdict.BETTER } ?: return false
        val now = entry.result ?: return false
        val before = was.medianFps ?: return false
        return longEnough(was) && longEnough(now) && samePace(was, now) && before - (now.medianFps ?: return false) >= before * SLOWER
    }

    private fun samePace(a: SessionDigest, b: SessionDigest): Boolean =
        onePace(a) && onePace(b) && a.displayHz.distinct() == b.displayHz.distinct() && a.fpsLimits.distinct() == b.fpsLimits.distinct() && generation(a) == generation(b)

    /** The session of the base the answer was held against, which is the one to show. */
    fun heldAgainst(entry: HelpEntry): SessionDigest? {
        val first = entry.base.firstOrNull() ?: return null
        if (entry.rule != Rule.SCALE_DOWN.id) return first
        val up = (entry.result?.medianFps ?: return first) >= (first.medianFps ?: return first)
        return entry.base.filter { it.medianFps != null }.let { if (up) it.maxBy { d -> d.medianFps!! } else it.minBy { d -> d.medianFps!! } }
    }

    /** Rules about a game that closes or does not open: judged by whether it stays open, not by its speed. */
    fun aboutClosing(rule: String): Boolean = rule == Rule.SYSTEM_DRIVER.id || rule == Rule.MEMORY.id || rule == Rule.RESET_GAME.id

    /** The sessions to compare with after a change suggested by [facts]: it, then up to two before it that agree with it. */
    fun base(facts: SessionFacts): List<SessionDigest> {
        val now = facts.digest()
        return listOf(now) + facts.earlier.filter { longEnough(it) && untouched(it) && !it.oneTime && differences(now, it, emptyMap()).isEmpty() }.take(2)
    }

    /** Whether [base] has what a later session is compared with; without it, a test would never end. */
    fun canTest(rule: String, base: SessionDigest, build: String): Boolean {
        // Of another version of the app, no session from now on is like it.
        if (base.oneTime || base.build != build) return false
        if (rule == Rule.RESET_GAME.id) return base.opened == false
        if (!aboutClosing(rule) && !onePace(base)) return false
        if (base.gameHash == null || base.patchesKey == null || base.otherSettings == null || !untouched(base)) return false
        if (base.driverKey == null && rule != Rule.SYSTEM_DRIVER.id) return false
        return when (rule) {
            Rule.SYSTEM_DRIVER.id, Rule.MEMORY.id -> base.playedMs > 0
            Rule.SCALE_DOWN.id -> longEnough(base) && base.medianFps != null
            Rule.STEADY_30.id -> longEnough(base) && base.shareNearMedian != null && base.lowFps != null
            Rule.AUDIO_BUFFER.id -> longEnough(base) && (base.concealedPerThousand ?: 0.0) > 0
            Rule.HEAT.id -> longEnough(base) && (base.severeAtMinute != null || rise(base) != null)
            else -> false
        }
    }

    /** One screen rate, one limit and frame generation on or off: a session of two paces compares with none. */
    private fun onePace(d: SessionDigest): Boolean =
        d.displayHz.distinct().size == 1 && d.fpsLimits.distinct().size == 1 && generation(d) != null

    /** How long is still to be played before [entry] has an answer; null when opening the game is enough. */
    fun leftMs(entry: HelpEntry): Long? {
        val base = entry.base.firstOrNull()
        val least = MIN_SECONDS * 1000L
        return when {
            entry.rule == Rule.RESET_GAME.id -> null
            aboutClosing(entry.rule) -> (cleanEnough(base) - entry.cleanMs).coerceAtLeast(0)
            base != null && (entry.rule == Rule.HEAT.id || entry.rule in COOLING && base.severeAtMinute != null) -> maxOf(least, coolEnough(base) * 1000L)
            else -> least
        }
    }

    private fun cleanEnough(base: SessionDigest?): Long = maxOf(CLEAN_MS, 2 * (base?.playedMs ?: 0))

    /** The seconds after which no heat warning says something: [base] had one, or it was shorter. */
    private fun coolEnough(base: SessionDigest): Int = base.severeAtMinute?.let { (60 * maxOf(HEAT_TIMES * it, it + HEAT_MINUTES.toDouble())).toInt() } ?: base.sampledSeconds

    fun longEnough(d: SessionDigest): Boolean = d.sampledSeconds >= MIN_SECONDS

    /** Nothing that changes speed or picture was changed from the game's menu along the way. */
    fun untouched(d: SessionDigest): Boolean = d.changedInGame.all { SessionFacts.neverMeasured(it.removePrefix("app:")) }

    /** Whether every later session of [entry] would differ the same way: a change made in the game's menu is gone with its session. */
    fun stuck(entry: HelpEntry): Boolean = entry.why.any { it == Why.APP || it == Why.GAME || it == Why.DRIVER } ||
        Why.SETTINGS in entry.why && entry.result?.let(::untouched) != false

    /** Whether [now] ran with what [entry] wrote ("Start with..." may not); null when its settings were not recorded. */
    fun ranWith(entry: HelpEntry, now: SessionDigest): Boolean? {
        if (now.otherSettings == null) return null
        return entry.change.filterKeys { it in TESTED }.all { (key, c) ->
            when {
                // The core only says a driver file is set; which one ran is the driver's own key.
                key == SessionAdvice.DRIVER ->
                    entry.expected(key).isNullOrEmpty() == (now.driverLoader?.let { it == SYSTEM_LOADER } ?: now.tested[key].isNullOrEmpty())
                entry.expected(key) != null -> sameValue(now.tested[key], entry.expected(key))
                // Back to a global value nobody set: the core's own, not known here.
                else -> !sameValue(now.tested[key], c.before)
            }
        }
    }

    /** What else is different between the session that suggested [entry] and [now]; empty = they compare. */
    fun mismatches(base: SessionDigest, now: SessionDigest, entry: HelpEntry): Set<Why> = differences(base, now, entry.change, entry.rule)

    /** What is known to be different in a session that fell, and may have fallen for that; it may have ended before it could say. */
    fun knownDifferences(base: SessionDigest, now: SessionDigest, entry: HelpEntry): Set<Why> =
        differences(base.knownFrom(now), now.knownFrom(base), entry.change, entry.rule) - setOf(Why.PACE, Why.HEAT)

    private fun SessionDigest.knownFrom(other: SessionDigest): SessionDigest = copy(
        gameHash = gameHash ?: other.gameHash ?: "", patchesKey = patchesKey ?: other.patchesKey, driverKey = driverKey ?: other.driverKey ?: "",
        otherSettings = otherSettings ?: other.otherSettings ?: "", tested = if (otherSettings == null) other.tested else tested)

    private fun differences(base: SessionDigest, now: SessionDigest, change: Map<String, Change>, rule: String = ""): Set<Why> = buildSet {
        if (base.gameHash == null || base.gameHash != now.gameHash || base.patchesKey != now.patchesKey) add(Why.GAME)
        if (base.build != now.build) add(Why.APP)
        if (SessionAdvice.DRIVER !in change && (base.driverKey == null || base.driverKey != now.driverKey)) add(Why.DRIVER)
        val others = TESTED - change.keys - SessionAdvice.DRIVER
        // A reset may write settings that are not told apart from the rest.
        val rest = change.keys.any { it !in TESTED } || base.otherSettings != null && base.otherSettings == now.otherSettings
        if (!rest || !untouched(now) || others.any { !sameValue(base.tested[it], now.tested[it]) }) add(Why.SETTINGS)
        if (aboutClosing(rule)) return@buildSet
        val limits = now.fpsLimits.distinct().size <= 1 &&
            (SessionAdvice.FPS_LIMIT in change || base.fpsLimits.distinct() == now.fpsLimits.distinct())
        if (!limits || now.displayHz.distinct().size > 1 || base.displayHz.distinct() != now.displayHz.distinct() ||
            generation(base) == null || generation(base) != generation(now)) add(Why.PACE)
        val warmer = base.batteryStartC?.let { was -> now.batteryStartC?.let { abs(it - was) > Benchmark.MAX_START_DELTA_C } } == true
        // A warning that is gone, though it was played past its minute, is what the change did.
        val severe = (base.severeAtMinute == null) != (now.severeAtMinute == null) &&
            !(rule in COOLING && base.severeAtMinute != null && now.sampledSeconds >= coolEnough(base))
        if (warmer || rule != Rule.HEAT.id && severe) add(Why.HEAT)
    }

    /** Frame generation on or off for the session; null when it was both. */
    private fun generation(d: SessionDigest): Boolean? = when {
        d.generationShare >= GENERATION -> true
        d.generationShare > 0 -> null
        else -> false
    }

    /**
     * What [now] says of [entry]; null when it does not say yet, or was not measured. [cleanMs]: the time played
     * without closing since the change, [now]'s included.
     */
    fun judge(entry: HelpEntry, now: SessionDigest, cleanMs: Long = 0): Verdict? {
        val base = entry.base.firstOrNull() ?: return Verdict.INCONCLUSIVE
        return when (entry.rule) {
            Rule.SCALE_DOWN.id -> scale(entry.base, now)
            Rule.STEADY_30.id -> steady(entry, base, now)
            Rule.AUDIO_BUFFER.id -> audio(base, now)
            Rule.HEAT.id -> heat(base, now)
            Rule.SYSTEM_DRIVER.id, Rule.MEMORY.id -> Verdict.BETTER.takeIf { cleanMs >= cleanEnough(base) }
            Rule.RESET_GAME.id -> Verdict.BETTER.takeIf { now.opened == true }
            else -> Verdict.INCONCLUSIVE
        }
    }

    private fun scale(base: List<SessionDigest>, now: SessionDigest): Verdict? {
        val was = base.mapNotNull { it.medianFps }
        val fps = now.medianFps ?: return null
        if (was.isEmpty()) return Verdict.INCONCLUSIVE
        // Past the best or the worst the game did without the change, whichever of them the sheet shows.
        fun enough(from: Int) = maxOf(MIN_GAIN_FPS, from * MIN_GAIN)
        return when {
            fps - was.max() >= enough(was.max()) -> Verdict.BETTER
            was.min() - fps >= enough(was.min()) -> Verdict.WORSE
            else -> Verdict.SAME
        }
    }

    private fun steady(entry: HelpEntry, base: SessionDigest, now: SessionDigest): Verdict? {
        val gain = (now.shareNearMedian ?: return null) - (base.shareNearMedian ?: return Verdict.INCONCLUSIVE)
        // Under the new limit the slowest seconds cannot be above it.
        val limit = entry.change[SessionAdvice.FPS_LIMIT]?.wrote?.toIntOrNull()?.takeIf { it > 0 } ?: Int.MAX_VALUE
        val low = minOf(base.lowFps ?: return Verdict.INCONCLUSIVE, limit) - (now.lowFps ?: return null)
        return when {
            gain <= -MIN_SHARE || low >= MIN_GAIN_FPS -> Verdict.WORSE
            gain >= MIN_SHARE -> Verdict.BETTER
            else -> Verdict.SAME
        }
    }

    private fun audio(base: SessionDigest, now: SessionDigest): Verdict? {
        val was = base.concealedPerThousand?.takeIf { it > 0 } ?: return Verdict.INCONCLUSIVE
        val lost = now.concealedPerThousand ?: return null
        return when {
            lost <= was / 2 -> Verdict.BETTER
            lost >= was * 2 -> Verdict.WORSE
            else -> Verdict.SAME
        }
    }

    /** A session shorter than the one before gets less hot by itself: it only answers when it got hot all the same. */
    private fun heat(base: SessionDigest, now: SessionDigest): Verdict? {
        val was = base.severeAtMinute
        val at = now.severeAtMinute
        if (was != null) return when {
            at == null -> Verdict.BETTER.takeIf { now.sampledSeconds >= coolEnough(base) }
            // A minute or two apart is the same.
            HEAT_TIMES * at <= was && was - at >= HEAT_MINUTES -> Verdict.WORSE
            at >= HEAT_TIMES * was && at - was >= HEAT_MINUTES -> Verdict.BETTER
            else -> Verdict.SAME
        }
        // A warning past what the first session lasted may have been on its way there too.
        if (at != null) return if (HEAT_TIMES * at * 60 <= base.sampledSeconds && base.sampledSeconds - at * 60 >= HEAT_MINUTES * 60) Verdict.WORSE else Verdict.SAME
        val less = (rise(base) ?: return Verdict.INCONCLUSIVE) - (rise(now) ?: return null)
        return when {
            now.sampledSeconds < coolEnough(base) -> null
            // One that starts warm gains less and ends as hot: that is not cooler.
            less >= COOLER_C && (base.batteryMaxC ?: 0f) - (now.batteryMaxC ?: 0f) >= COOLER_C / 2 -> Verdict.BETTER
            else -> Verdict.SAME
        }
    }

    /** What the battery gained over the session. */
    fun rise(d: SessionDigest): Float? = d.batteryMaxC?.let { max -> d.batteryStartC?.let { max - it } }

    private const val SYSTEM_LOADER = "system"
}
