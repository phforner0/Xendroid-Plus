package xendroid.compose.sessions

import java.util.Locale

/**
 * Round 2: what a finished session suggests, from what it recorded of itself ([SessionFacts])
 * and what the game has now ([Game]). A [Finding] carries its proof, what weighs against it and
 * the values it would write for the game; with none, it only explains. What was not measured
 * says nothing. Pure: the JVM tests hold every rule, and calibration/ holds them all together.
 */
object SessionAdvice {
    enum class Rule(val id: String, val error: Boolean) {
        /** A crash, or a lost GPU, on an installed driver: try the phone's own. */
        SYSTEM_DRIVER("system-driver", true),
        /** It did not open, with values of its own: without them. */
        RESET_GAME("reset-game", true),
        /** Most hitches came while pipelines were being created. */
        PIPELINES("pipelines", false),
        /** Under the game's own pace at a resolution scale above 1x: 1x. */
        SCALE_DOWN("scale-1x", false),
        /** A 60 FPS game that does not hold it: a steady 30. */
        STEADY_30("fps-30", false),
        /** Audio late with the game at its normal pace: a deeper buffer. */
        AUDIO_BUFFER("audio-buffer", false),
        /** The game slowed down as the phone got hot. */
        HEAT("heat", false),
        /** Closed from outside while on screen: for memory, or by nobody knows whom. */
        MEMORY("memory", true),
        /** It fell inside the emulator or the game's code: where is known, a setting is not. */
        CRASH("crash", true),
    }

    /** What the boot guard does the next time the game opens. */
    enum class Guard {
        /** Nothing. */
        IDLE,
        /** Puts back the last values the game opened with. */
        LAST_GOOD,
        /** Takes the game's own values out: none ever opened. */
        CLEARS,
        /** Nothing: these very values opened before. */
        OPENED_BEFORE,
    }

    /** The game as it is now, besides its session. */
    data class Game(
        /** Settings it has values of its own for. */
        val own: Set<String> = emptySet(),
        /** What the next session would run with; null = not known. */
        val saved: (String) -> String? = { null },
        val guard: Guard = Guard.IDLE,
        val tried: List<Tried> = emptyList(),
        /** What undoing the recommended profile applied to the game would write; empty = none applied. */
        val profileUndo: Map<String, String?> = emptyMap(),
    )

    const val DRIVER = "Vulkan|vulkan_lib_path"
    const val PIPELINE_THREADS = "Vulkan|vulkan_pipeline_creation_threads"
    const val ASYNC_SHADERS = "GPU|async_shader_compilation"
    const val FPS_LIMIT = "GPU|framerate_limit"
    const val SCALE_X = "GPU|draw_resolution_scale_x"
    const val SCALE_Y = "GPU|draw_resolution_scale_y"
    const val AUDIO_BURSTS = "APU|apu_aaudio_buffer_bursts"

    private val LIMIT_30 = mapOf<String, String?>(FPS_LIMIT to "30")
    private val SCALE_1X = mapOf<String, String?>(SCALE_X to "1", SCALE_Y to "1")

    /** How the host records a game file it could not open: no setting causes that. */
    private const val FILE_FAILED = "The emulator could not open the game's file"

    /** The core did not take the file: nothing of the game's settings had a say. */
    fun fileFailed(reason: String?): Boolean = reason.orEmpty().startsWith(FILE_FAILED)

    /** The host's reason when the player gives up waiting for the start. */
    const val CANCELLED = "cancelled while starting"
    /** Waited this long before giving up: it was not opening. */
    private const val GAVE_UP_MS = 30_000L

    private const val MIN_SECONDS = SessionFacts.MIN_SECONDS
    /** Slow: under this much of the pace there was to reach, or of what the game did just before. */
    private const val SLOW = 0.8
    private const val SLOWED = 0.85
    const val HOT_BATTERY_C = 45f
    /** Thermal statuses at which the phone slows down (PowerManager: severe and above). */
    private const val THERMAL_SEVERE = 3
    private val AT_THE_LIMIT = (THERMAL_SEVERE..6).map(::thermalStatusName).toSet()
    /** Compared around the heat: up to five minutes on each side, two at least. */
    private const val HEAT_SECONDS = 300
    private const val HEAT_MIN_SECONDS = 120
    /** A battery this much cooler has not cooled down yet. */
    private const val STILL_HOT_C = 1f
    /** Seconds at 60 before the heat that are more than a 30 FPS game's menus. */
    private const val PLAYED_COOL_SECONDS = 600
    private const val MAX_AUDIO_BURSTS = 8
    private const val MIN_HITCHES = 20L
    /** Threads creating pipelines the settings screens start with. */
    private const val PIPELINE_THREADS_DEFAULT = 4
    private const val CLEAN_MS = 3_600_000L

    /** Worth a look: a session that failed, did not open or was closed from outside, or one that ran over a minute. */
    fun worthALook(facts: SessionFacts): Boolean = facts.run.state == RunState.FAILED || didNotOpen(facts.run) ||
        (facts.outsideKill != null && facts.inBackground != true) || (facts.run.playedMs ?: 0L) >= 60_000L

    /**
     * The guard was watching and never saw the game draw, and it failed or the player gave up
     * waiting. Never guessed from the seconds measured; a file that did not open is not this.
     */
    fun didNotOpen(run: SessionRun): Boolean = run.opened == false && !fileFailed(run.endReason) &&
        (run.state == RunState.FAILED || run.state == RunState.ENDED && run.endReason == CANCELLED &&
            (run.endedAt ?: run.lastSeenAt) - run.startedAt >= GAVE_UP_MS)

    /** Errors first; then what would change something, before what only explains; then the surest. */
    private val ORDER = compareBy<Finding>({ !it.rule.error }, { !it.rule.error && it.values.isEmpty() }, { it.certainty })

    /**
     * What the session suggests, in [ORDER]; the first is the main one. At
     * most [max], never two that write the same setting, and none that was tried and did not
     * serve or that the game already has.
     */
    fun of(facts: SessionFacts, game: Game = Game(), max: Int = 3): List<Finding> {
        val hot = heat(facts)
        val heat = hot?.takeIf { offered(it, facts, game) }
        val scale = scale(facts, heat).takeIf { it != null && offered(it, facts, game) }
        val reset = notOpened(facts, game)?.takeIf { offered(it, facts, game) }
        val found = listOfNotNull(
            driver(facts), reset, closedFromOutside(facts, game),
            // "No setting fixes that" next to a test of the settings would contradict it.
            if (reset == null) crash(facts) else null,
            // The pace was lost to the heat: the same limit is not tried again under another name.
            heat, scale, if (scale == null && hot == null) steady30(facts) else null, pipelines(facts, game), audio(facts),
        ).filter { offered(it, facts, game) }.sortedWith(ORDER)
        val written = mutableSetOf<String>()
        return found.filter { f -> f.values.keys.none { it in written }.also { free -> if (free) written += f.values.keys } }.take(max)
    }

    // ---- errors ----

    /** [SessionRun.endReason] of a run the lost GPU ended, as the core, the report file or the exit code says it. */
    private fun gpuLost(reason: String?): Boolean = reason.orEmpty().contains("GPU device lost", ignoreCase = true)

    /** The GPU was lost, or it fell in the driver or nobody knows where. */
    fun driverMayAnswer(run: SessionRun): Boolean {
        if (run.state != RunState.FAILED) return false
        if (gpuLost(run.endReason)) return true
        // Memory ran out: no other driver answers for that. A broken heap may be the driver's.
        return CrashOrigin.of(run).let { it == CrashOrigin.DRIVER || it == CrashOrigin.UNKNOWN } && !CrashOrigin.outOfMemory(run)
    }

    private fun driver(facts: SessionFacts): Finding? {
        val run = facts.run
        val custom = when (run.driver?.loader) {
            "custom" -> true
            "system" -> false
            else -> !facts.effective(DRIVER).isNullOrEmpty()        // not reported: what it booted with
        }
        if (run.state != RunState.FAILED || !custom) return null
        if (!driverMayAnswer(run)) return null
        val lost = gpuLost(run.endReason)
        val origin = CrashOrigin.of(run)
        // It falls on the phone's own driver too: changing it is no way out.
        if (facts.earlier.any { it.driverLoader == "system" && it.endState == RunState.FAILED &&
                (gpuLost(it.endReason) || it.endReason.orEmpty().startsWith("native crash", ignoreCase = true)) }) return null
        val key = run.driver?.key
        val lostBefore = facts.earlier.take(4).any { key != null && it.driverKey == key && gpuLost(it.endReason) }
        val clean = facts.earlier.take(3).filter { key != null && it.driverKey == key &&
            (it.endState == RunState.ENDED || it.endState == RunState.INTERRUPTED && it.inBackground) }.sumOf { it.playedMs }
        val certainty = when {
            lost -> if (lostBefore) Certainty.LIKELY else Certainty.POSSIBLE
            origin == CrashOrigin.DRIVER -> Certainty.LIKELY
            else -> Certainty.UNKNOWN
        }.let { if (clean >= CLEAN_MS && it < Certainty.UNKNOWN) Certainty.entries[it.ordinal + 1] else it }
        val name = run.driver?.label?.substringBefore(" \u00b7 ")
        val proof = when {
            lost -> name?.let { Evidence("adv_r_driver_lost", listOf(it)) } ?: Evidence("adv_r_driver_lost_unnamed")
            origin == CrashOrigin.DRIVER -> name?.let { Evidence("adv_r_driver_crash", listOf(it)) } ?: Evidence("adv_r_driver_crash_unnamed")
            else -> Evidence(if (CrashOrigin.elsewhere(run)) "adv_r_crash_elsewhere" else "adv_r_crash_unknown")
        }
        return Finding(Rule.SYSTEM_DRIVER, certainty, listOf(proof),
            if (clean >= CLEAN_MS) Evidence("adv_a_driver_clean", listOf((clean / 60_000).toString())) else Evidence("adv_r_driver_slower"),
            mapOf(DRIVER to ""))
    }

    private fun notOpened(facts: SessionFacts, game: Game): Finding? {
        if (!didNotOpen(facts.run) || game.own.isEmpty()) return null
        val now = facts.digest()
        val opened = facts.earlier.filter { it.opened == true }
        // It opened before with all of this the same: not the cause.
        if (opened.any { it.driverKey != null && it.driverKey == now.driverKey && it.otherSettings != null &&
                it.otherSettings == now.otherSettings && it.tested == now.tested }) return null
        val count = Evidence("adv_r_reset_game", listOf(game.own.size.toString()))
        fun explain(guard: String) = Finding(Rule.RESET_GAME, Certainty.POSSIBLE, listOf(count, Evidence(guard)))
        return when (game.guard) {
            Guard.LAST_GOOD -> explain("adv_r_guard")
            Guard.CLEARS -> explain("adv_r_guard_clears")
            // The values alone are not the cause; with another driver since, they may be.
            Guard.OPENED_BEFORE -> reset(game, count).takeIf {
                val driverThen = opened.firstOrNull()?.driverKey
                driverThen != null && now.driverKey != null && driverThen != now.driverKey
            }
            Guard.IDLE -> reset(game, count)
        }
    }

    private fun reset(game: Game, count: Evidence): Finding =
        if (game.profileUndo.isNotEmpty()) Finding(Rule.RESET_GAME, Certainty.POSSIBLE, listOf(Evidence("adv_r_reset_profile")), values = game.profileUndo)
        else Finding(Rule.RESET_GAME, Certainty.POSSIBLE, listOf(count), values = game.own.associateWith { null })

    private fun closedFromOutside(facts: SessionFacts, game: Game): Finding? = when (facts.outsideKill) {
        null -> null
        // Signal 9 is also the player's own swipe: only when it is known to have been on screen.
        OutsideKill.UNTOLD -> if (facts.inBackground == false) Finding(Rule.MEMORY, Certainty.UNKNOWN, listOf(Evidence("adv_r_killed"))) else null
        OutsideKill.MEMORY -> if (facts.inBackground == true) null else {
            val fact = Evidence("adv_r_memory")
            val diedAt1x = facts.earlier.any { it.endReason == OutsideKill.MEMORY_REASON && !it.inBackground && SessionFacts.at1x(it.tested) }
            scaleOf(facts)?.takeIf { !diedAt1x }
                ?.let { Finding(Rule.MEMORY, Certainty.POSSIBLE, listOf(fact, Evidence("adv_r_memory_scale", listOf(it.name))), values = SCALE_1X) }
                ?.takeIf { offered(it, facts, game) }
                ?: Finding(Rule.MEMORY, Certainty.PROVEN, listOf(fact, Evidence("adv_r_memory_apps")))
        }
    }

    private fun crash(facts: SessionFacts): Finding? {
        val run = facts.run
        if (run.state != RunState.FAILED || gpuLost(run.endReason)) return null
        val text = when (CrashOrigin.of(run)) {
            CrashOrigin.EMULATOR -> "adv_r_crash_app"
            CrashOrigin.GUEST_CODE -> "adv_r_crash_game"
            CrashOrigin.DRIVER, CrashOrigin.UNKNOWN -> return null
            null -> when {
                run.endReason == "Java crash" -> "adv_r_crash_app"
                run.endReason.orEmpty().startsWith("not responding") -> "adv_r_crash_frozen"
                else -> return null
            }
        }
        return Finding(Rule.CRASH, Certainty.PROVEN, listOf(Evidence(text)))
    }

    // ---- performance ----

    /** The run's numbers, when it was played for long enough to speak of the game. */
    private fun measured(facts: SessionFacts): RunPerformance? = facts.run.performance?.takeIf { it.sampledSeconds >= MIN_SECONDS }

    private class Scale(val x: Int, val y: Int) {
        val name: String get() = if (x == y) "${x}x" else "${x}x$y"
    }

    /** The scale the session ran at, above 1x; null at 1x or when not recorded. */
    private fun scaleOf(facts: SessionFacts): Scale? {
        val x = facts.effective(SCALE_X)?.toIntOrNull() ?: return null
        val y = facts.effective(SCALE_Y)?.toIntOrNull() ?: return null
        return Scale(x, y).takeIf { x > 1 || y > 1 }
    }

    private fun pixels(scale: Scale) = Evidence("adv_r_scale_pixels", listOf(SessionFacts.pixelShare(scale.x, scale.y).orEmpty()))

    /** The pace to hold the game to: a 30 FPS game with menus at 60 is one of 30. */
    private fun pace(facts: SessionFacts): Int = if (facts.steadyNear30) minOf(30, facts.target) else facts.target

    private fun scale(facts: SessionFacts, heat: Finding?): Finding? {
        val p = measured(facts) ?: return null
        val scale = scaleOf(facts) ?: return null
        val median = p.fpsPercentile(0.5) ?: return null
        if (facts.onAPlateau || median >= facts.target * SLOW) return null
        // Films pulled the median down: out of them the game was not slow, or was hardly played.
        val strip = facts.strip?.checked()
        if (strip != null && facts.target > 33 && (median(strip, outOfFilms(strip)) ?: 60) >= facts.target * SLOW) return null
        // Fine until the phone said it was slowing down: the heat comes first. A hot battery alone says less.
        if (heat != null && slowdown(facts)?.let { it.warned && it.before >= facts.target * SLOW } == true) return null
        val at1x = facts.earlier.filter { SessionFacts.at1x(it.tested) && it.sampledSeconds >= MIN_SECONDS &&
            (SessionFacts.lowestLimit(it) ?: 0) >= (facts.limit ?: 60) }.mapNotNull { it.medianFps }
        if (at1x.isNotEmpty() && at1x.max() - median < maxOf(3.0, median * 0.15)) return null
        val reached = facts.sustainedFps?.takeIf { it >= median + 3 }
        val proof = if (reached != null) Evidence("adv_r_scale", listOf(median.toString(), reached.toString(), scale.name))
            else Evidence("adv_r_scale_ran", listOf(median.toString(), scale.name))
        return Finding(Rule.SCALE_DOWN, Certainty.POSSIBLE, listOf(proof, pixels(scale)), Evidence("adv_a_cpu"), SCALE_1X)
    }

    private fun steady30(facts: SessionFacts): Finding? {
        val p = measured(facts) ?: return null
        val median = p.fpsPercentile(0.5) ?: return null
        val low = p.fpsPercentile(0.05) ?: return null
        if (facts.target < 60 || facts.steadyNear30 || median !in 34..52 || low >= 40) return null
        return Finding(Rule.STEADY_30, Certainty.POSSIBLE,
            listOf(Evidence("adv_r_steady", listOf(median.toString(), low.toString()))), Evidence("adv_a_slow_motion"), LIMIT_30)
    }

    private fun pipelines(facts: SessionFacts, game: Game): Finding? {
        val p = measured(facts) ?: return null
        val slow = p.slowFrames ?: return null
        val joined = p.slowFramesCompiling ?: return null
        val compiling = p.compilingSeconds ?: return null
        // Creation is spread over the session, or every frame is slow: falling together says nothing.
        if (slow < MIN_HITCHES || joined * 10 < slow * 6 || compiling * 10 > p.settledSeconds * 3) return null
        if ((p.frameTimeUpperMs(0.5) ?: return null) > 40) return null
        val proof = Evidence("adv_r_pipelines", listOf(joined.toString(), slow.toString()))
        val threads = facts.effective(PIPELINE_THREADS)?.toIntOrNull()
        val change = when {
            facts.effective(ASYNC_SHADERS) == "false" ->
                Finding(Rule.PIPELINES, Certainty.LIKELY, listOf(proof, Evidence("adv_r_pipelines_sync")), Evidence("adv_a_pop_in"), mapOf(ASYNC_SHADERS to "true"))
            threads == 0 -> Finding(Rule.PIPELINES, Certainty.LIKELY, listOf(proof, Evidence("adv_r_pipelines_sync")), Evidence("adv_a_pop_in"),
                mapOf(PIPELINE_THREADS to PIPELINE_THREADS_DEFAULT.toString()))
            // -1 is automatic, most of the cores: never "too few".
            threads != null && threads in 1 until PIPELINE_THREADS_DEFAULT -> Finding(Rule.PIPELINES, Certainty.LIKELY,
                listOf(proof, Evidence("adv_r_pipelines_threads", listOf(threads.toString(), PIPELINE_THREADS_DEFAULT.toString()))),
                values = mapOf(PIPELINE_THREADS to PIPELINE_THREADS_DEFAULT.toString()))
            else -> null
        }
        return change?.takeIf { offered(it, facts, game) }
            ?: Finding(Rule.PIPELINES, Certainty.LIKELY, listOf(proof, Evidence("adv_r_pipelines_next")))
    }

    private fun audio(facts: SessionFacts): Finding? {
        val p = measured(facts) ?: return null
        val blocks = p.audioBlocksAfterStart?.takeIf { it > 0 } ?: return null
        val late = p.audioConcealedAfterStart ?: return null
        val strip = facts.strip?.checked() ?: return null
        if (late * 100 <= blocks) return null
        var normal = 0L
        var all = 0L
        var active = 0
        val pace = pace(facts)
        for (i in strip.fps.indices) {
            val count = strip.concealed[i].coerceAtLeast(0)
            // With no frame counted, nobody knows how fast the game was.
            if (active >= RunPerformance.AUDIO_AFTER_SECONDS && strip.fps[i] >= 0 && strip.low[i] >= 0) {
                all += count
                if (strip.fps[i] >= pace * SLOW && strip.low[i] >= pace * 0.5) normal += count
            }
            if (strip.fps[i] >= 0) active += strip.bucketSeconds
        }
        if (all == 0L) return null
        if (normal * 10 <= all * 4) return Finding(Rule.AUDIO_BUFFER, Certainty.LIKELY, listOf(Evidence("adv_r_audio_slow")))
        val bursts = facts.effective(AUDIO_BURSTS)?.toIntOrNull() ?: return null
        // The buffer is AAudio's: the other output does not read this setting.
        if (normal * 10 < all * 6 || bursts >= MAX_AUDIO_BURSTS || p.audioBackend != "AAudio") return null
        return Finding(Rule.AUDIO_BUFFER, Certainty.LIKELY,
            listOf(Evidence("adv_r_audio", listOf("%.1f".format(Locale.ROOT, late * 100.0 / blocks)))), Evidence("adv_a_bluetooth"),
            mapOf(AUDIO_BURSTS to minOf(bursts + 2, MAX_AUDIO_BURSTS).toString()))
    }

    /** The FPS (medians) [before] and [after] the phone got hot; [warned]: Android said it was slowing down. */
    private class Slowdown(val before: Int, val after: Int, val warned: Boolean)

    /** The FPS of each slice; -1 also where it was locked to a film's pace: in a 60 FPS game, a film. */
    private fun outOfFilms(strip: SessionStrip): List<Int> = strip.fps.mapIndexed { i, fps ->
        if ((fps in 23..25 || fps in 29..31) && fps - strip.low[i] <= 2) -1 else fps
    }

    /** The median of [fps], slices of [strip]; null with too little measured. */
    private fun median(strip: SessionStrip, fps: List<Int>): Int? = fps.filter { it >= 0 }.sorted()
        .takeIf { it.size * strip.bucketSeconds >= HEAT_MIN_SECONDS }?.let { it[(it.size - 1) / 2] }

    /** [pace] while the phone was cool, up to slice [at]: most of a session spent slow with the heat is not the game's own. */
    private fun coolPace(facts: SessionFacts, strip: SessionStrip, at: Int): Int {
        val cool = strip.fps.take(at).filter { it >= 0 }
        val fast = cool.size * strip.bucketSeconds >= PLAYED_COOL_SECONDS && cool.count { it > 33 } * 2 > cool.size
        return if (fast && !facts.steadyNear30) minOf(60, facts.limit ?: 60) else pace(facts)
    }

    /** For each slice, whether the phone was still as hot as when it [warned] (or its battery got hot). */
    private fun stillHot(strip: SessionStrip, log: RunEventLog?, warned: Boolean): List<Boolean> {
        // Not every slice has a reading: the last one stands.
        fun carried(readings: List<Int>, from: Float): List<Boolean> {
            var last = -1
            return readings.map { if (it >= 0) last = it; last >= from }
        }
        if (!warned) return carried(strip.batteryDeciC, (HOT_BATTERY_C - STILL_HOT_C) * 10)
        if (strip.thermal.any { it >= 0 }) return carried(strip.thermal, THERMAL_SEVERE.toFloat())
        val said = log?.events.orEmpty().filter { it.kind == "thermal" }
        return strip.fps.indices.map { i -> said.lastOrNull { it.atMs / 1000 / strip.bucketSeconds <= i }?.detail in AT_THE_LIMIT }
    }

    /** Null when the game kept its pace, or was back at it while still as hot, or when either side of the heat was not measured. */
    private fun slowdown(facts: SessionFacts): Slowdown? {
        val strip = facts.strip?.checked() ?: return null
        val log = facts.events
        val warning = strip.thermal.indexOfFirst { it >= THERMAL_SEVERE }.takeIf { it >= 0 }
            ?: log?.events?.firstOrNull { it.kind == "thermal" && it.detail in AT_THE_LIMIT }?.let { (it.atMs / 1000 / strip.bucketSeconds).toInt() }
        // Without a warning, only where one would have been recorded.
        val listened = strip.thermal.any { it >= 0 } || log != null && log.dropped == 0
        // The events may run past the strip (or carry a clock that went wrong).
        val at = (warning ?: strip.batteryDeciC.indexOfFirst { it >= HOT_BATTERY_C * 10 }.takeIf { it >= 0 && listened } ?: return null)
            .coerceIn(0, strip.fps.size)
        val slices = HEAT_SECONDS / strip.bucketSeconds
        // A 30 FPS game that left its menus at 60 as the phone got hot did not slow down.
        val cool = median(strip, strip.fps.take(at).takeLast(slices)) ?: return null
        val before = minOf(cool, coolPace(facts, strip, at))
        // Only a game mostly above 33 until then has films at 24, 25 or 30; in a 30 FPS one, those are it running slow.
        val fast = strip.fps.take(at).filter { it >= 0 }.let { all -> all.count { it > 33 } * 2 > all.size }
        val played = if (fast) outOfFilms(strip) else strip.fps
        val after = median(strip, played.drop(at).take(slices)) ?: return null
        val slow = before * SLOWED
        if (before <= 0 || after > slow) return null
        // Slow, and then at its pace for at least half as long, with the phone no cooler: a scene, not the heat. A menu is shorter.
        val hot = stillHot(strip, log, warning != null)
        val then = (at until played.size).filter { hot[it] && played[it] >= 0 }.map(played::get)
        val window = ((HEAT_MIN_SECONDS + strip.bucketSeconds - 1) / strip.bucketSeconds).coerceAtLeast(1)
        val fell = then.windowed(window).indexOfFirst { w -> median(strip, w)?.let { it <= slow } == true }
        if (fell >= 0) {
            val rest = then.drop(fell).dropWhile { it > slow }
            // Only what holds for a whole window, give or take a slice in four: short menus and a pace that comes and goes are no way back.
            val back = (0..rest.size - window).filter { i -> (i until i + window).count { rest[it] <= slow } * 4 <= window }
                .flatMapTo(HashSet()) { i -> i until i + window }.count { rest[it] > slow }
            if (back > 0 && back * 2 >= rest.count { it <= slow }) return null
        }
        return Slowdown(before, after, warning != null)
    }

    private fun heat(facts: SessionFacts): Finding? {
        val p = measured(facts) ?: return null
        val slowed = slowdown(facts) ?: return null
        val certainty = if (slowed.warned) Certainty.LIKELY else Certainty.POSSIBLE
        val proof = if (slowed.warned) Evidence("adv_r_heat_limit", listOf(slowed.before.toString(), slowed.after.toString()))
            else Evidence("adv_r_heat", listOf("%.0f".format(Locale.ROOT, p.batteryMaxC ?: HOT_BATTERY_C), slowed.before.toString(), slowed.after.toString()))
        val against = Evidence(if (slowed.warned) "adv_a_scene" else "adv_a_charging")
        // At 30 already: a limit of 30 would change nothing.
        if (pace(facts) > 33 && (p.fpsPercentile(0.5) ?: 0) > 33) {
            return Finding(Rule.HEAT, certainty, listOf(proof), if (slowed.warned) Evidence("adv_a_slow_motion") else against, LIMIT_30)
        }
        val scale = scaleOf(facts)
        return when {
            scale != null -> Finding(Rule.HEAT, certainty, listOf(proof, pixels(scale)), against, SCALE_1X)
            slowed.warned -> Finding(Rule.HEAT, certainty, listOf(proof), against)
            else -> null
        }
    }

    // ---- what was tried ----

    /** [Tried.wrote] for a change: "key=value" in key order; a bare key = back to the global value. */
    fun wrote(values: Map<String, String?>): String =
        values.toSortedMap().entries.joinToString(";") { (key, value) -> if (value == null) key else "$key=$value" }

    /**
     * Not what the game already has, nor what was tried on this driver, app and game version (the
     * session's that gave the suggestion) and did not serve or was undone by the player. Not known
     * counts as the same. A test without an answer may be offered once more.
     */
    private fun offered(f: Finding, facts: SessionFacts, game: Game): Boolean {
        if (f.values.isEmpty()) return true
        if (f.values.all { (key, value) -> if (value == null) key !in game.own else game.saved(key) == value }) return false
        fun same(a: String?, b: String?) = a.isNullOrEmpty() || b.isNullOrEmpty() || a == b
        val wrote = wrote(f.values)
        val run = facts.run
        val before = game.tried.filter { it.rule == f.rule.id && it.wrote == wrote && same(it.build, run.buildVersion) &&
            same(it.driverKey, run.driver?.key) && same(it.gameHash, run.moduleHashes.firstOrNull()) }
        return before.none { it.undone || it.verdict != Verdict.INCONCLUSIVE } && before.size < 2
    }

    /** The name of [f]'s title string. */
    fun title(f: Finding): String = when (f.rule) {
        Rule.SYSTEM_DRIVER -> "adv_t_system_driver"
        Rule.RESET_GAME -> when {
            f.values.isEmpty() -> "adv_t_not_opened"
            f.evidence.any { it.text == "adv_r_reset_profile" } -> "adv_t_reset_profile"
            else -> "adv_t_reset_game"
        }
        Rule.PIPELINES -> "adv_t_pipelines"
        Rule.SCALE_DOWN -> "adv_t_scale"
        Rule.STEADY_30 -> "adv_t_steady"
        Rule.AUDIO_BUFFER -> if (f.values.isEmpty()) "adv_t_audio_slow" else "adv_t_audio"
        Rule.HEAT -> when {
            FPS_LIMIT in f.values -> "adv_t_heat"
            f.values.isNotEmpty() -> "adv_t_scale"
            else -> "adv_t_hot"
        }
        Rule.MEMORY -> if (f.certainty == Certainty.UNKNOWN) "adv_t_killed" else "adv_t_memory"
        Rule.CRASH -> "adv_t_crash"
    }

    // ---- when it shows ----

    /** When the sheet shows: always, only after errors, or never. */
    enum class Mode { ALWAYS, ERRORS, NEVER }

    /**
     * What is left to show of [findings] for [titleId]: by [mode]; nothing for a muted game; no
     * muted rule (for every game or for this one); performance suggestions at most once a day per
     * game ([lastPerformanceShown], 0 for never). Performance findings that change nothing do not
     * open the sheet by themselves.
     */
    fun shown(findings: List<Finding>, titleId: String, mode: Mode, muted: Set<String>, lastPerformanceShown: Long, now: Long): List<Finding> {
        if (mode == Mode.NEVER || gameKey(titleId) in muted) return emptyList()
        val recent = now - lastPerformanceShown < DAY_MS
        return findings.filter { f ->
            (f.rule.error || mode == Mode.ALWAYS) && f.rule.id !in muted && ruleKey(f.rule, titleId) !in muted && (f.rule.error || !recent)
        }.takeIf { left -> left.any { it.rule.error || it.values.isNotEmpty() } }.orEmpty()
    }

    fun gameKey(titleId: String) = "game@${titleId.uppercase()}"
    fun ruleKey(rule: Rule, titleId: String) = "${rule.id}@${titleId.uppercase()}"
    const val DAY_MS = 24L * 3_600_000L
}
