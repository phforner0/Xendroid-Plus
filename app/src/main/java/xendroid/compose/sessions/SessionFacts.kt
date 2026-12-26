package xendroid.compose.sessions

import xendroid.compose.archive.ArchiveFiles
import xendroid.compose.core.LogRedactor
import xendroid.compose.settings.Setting
import xendroid.compose.settings.SettingsSchema

/** The game was ended from outside, by the run's end reason ([SessionRuns.classifyExitReason]). */
enum class OutsideKill {
    /** Android says it was for memory. */
    MEMORY,
    /** Signal 9 on a phone that does not tell memory kills apart: nobody knows by whom. */
    UNTOLD;

    companion object {
        const val MEMORY_REASON = "killed by the system for memory"
        fun signalReason(signal: Int) = "killed (signal $signal)"

        /** [memoryKillsTold]: [SessionRuns.tellsMemoryKills]; null (not asked) claims nothing of the phone. */
        fun of(state: RunState, endReason: String?, memoryKillsTold: Boolean?): OutsideKill? = when {
            state != RunState.INTERRUPTED -> null
            endReason == MEMORY_REASON -> MEMORY
            endReason == signalReason(9) && memoryKillsTold == false -> UNTOLD
            else -> null
        }
    }
}

/**
 * What a finished session's own records say of it: never the settings as they are now, and null
 * for what was not recorded. [earlier]: the title's sessions before it, newest first.
 */
data class SessionFacts(
    val run: SessionRun,
    val events: RunEventLog? = null,
    val strip: SessionStrip? = null,
    val earlier: List<SessionDigest> = emptyList(),
    val memoryKillsTold: Boolean? = null,
) {
    private val lines: Map<String, String> by lazy {
        run.changedSettings.orEmpty().filter { '|' in it.substringBefore(IS) && IS in it }
            .associate { it.substringBefore(IS) to it.substringAfter(IS) }
    }

    /** Every setting away from its default is in the list. */
    private val listed: Boolean = run.changedSettings?.none { it.startsWith(MORE) } ?: false

    /**
     * The value the session booted with: its line in the record, else the core's default. Null
     * when not recorded, [A_PATH] for a path (the core only says that one is set).
     */
    fun effective(key: String): String? {
        val line = lines[key]
            ?: return if (listed && key.substringBefore('|') !in UNLISTED) coreDefault(key) else null
        val value = line.removeSuffix(OWN).let { if (DEFAULT in it) it.substringBeforeLast(DEFAULT) else it }
        return when {
            value.endsWith(CLIPPED) -> null
            value.length >= 2 && value.first() == '"' && value.last() == '"' ->
                value.substring(1, value.length - 1).replace(ESCAPED, "$1")
            value.length >= 2 && value.first() == '\'' && value.last() == '\'' -> value.substring(1, value.length - 1)
            else -> value
        }
    }

    /** The lowest FPS limit of the session, none (0) being the console's own 60; null when not recorded. */
    val limit: Int? get() = lowestLimit(run.performance?.fpsLimits.orEmpty(), effective(SessionAdvice.FPS_LIMIT))

    /**
     * The game's own pace, by where it spends its time: 30 when it was at 33 FPS or less for most
     * of this session and of up to ten before, else 60 (also when nothing was measured). Menus
     * and films are the lesser part. Sessions held there by a limit do not count, nor earlier
     * ones whose limit is not known. What it did at 1x decides, when known: above it, the scale
     * may be what holds the game back. A 60 FPS game that is always slow looks like a 30 FPS one.
     */
    val naturalRate: Int by lazy {
        val own = Measured(share { it <= UP_TO_33 }, run.performance?.sampledSeconds ?: 0, limit ?: CONSOLE_FPS, at1x(TESTED.associateWith(::effective)))
        val counted = (listOf(own) + earlier.take(EARLIER).mapNotNull { d -> lowestLimit(d)?.let { Measured(d.shareUpTo33, d.sampledSeconds, it, at1x(d.tested)) } })
            .filter { it.share != null && it.seconds > 0 && it.limit > UP_TO_33 }
        fun slow(sessions: List<Measured>) = sessions.sumOf { it.share!! * it.seconds } > 0.5 * sessions.sumOf { it.seconds }
        val at1x = counted.filter { it.at1x }.takeIf { s -> s.sumOf { it.seconds } >= AT_1X_SECONDS }
        if ((own !in counted || slow(listOf(own))) && slow(at1x ?: counted)) 30 else 60
    }

    /**
     * The FPS there was to reach: [naturalRate] or the lowest limit the session had, whichever is
     * less. A limit lowered along the way (frame generation does it) counts; none counts as 60.
     */
    val target: Int by lazy { minOf(naturalRate, limit ?: CONSOLE_FPS) }

    /** Most of the session's seconds were at 28 to 32 FPS. */
    val steadyNear30: Boolean by lazy { (share { it in 28..32 } ?: 0.0) > 0.5 }

    /** Most of its seconds were at one of the paces games and films are locked to (30, 25, 24): nothing says it was slow. */
    val onAPlateau: Boolean by lazy { steadyNear30 || listOf(24, 25).any { pace -> (share { it in pace - 1..pace + 1 } ?: 0.0) > 0.5 } }

    /**
     * The highest FPS the game was at for more than its menus: held or passed in one second in
     * five here, or the median of an earlier session that was played. A 30 FPS game's are only
     * those of its pace: what is above was a menu.
     */
    val sustainedFps: Int? by lazy {
        (listOf(run.performance?.fpsPercentile(0.8)) + earlier.filter { it.sampledSeconds >= MIN_SECONDS }.map { it.medianFps })
            .filterNotNull().filter { naturalRate > 30 || it <= UP_TO_33 }.maxOrNull()
    }

    /** The last the app said of itself was that it left the screen (so does a normal exit); null when not recorded. */
    val inBackground: Boolean? get() = events?.events?.lastOrNull { it.kind == "lifecycle" }?.let { it.detail == "background" }

    val outsideKill: OutsideKill? get() = OutsideKill.of(run.state, run.endReason, memoryKillsTold)

    /** The share (0..1) of the measured seconds whose FPS is [wanted]; null without any. */
    private fun share(wanted: (Int) -> Boolean): Double? {
        val p = run.performance?.takeIf { it.sampledSeconds > 0 } ?: return null
        return p.fpsHistogram.filterIndexed { fps, _ -> wanted(fps) }.sum().toDouble() / p.sampledSeconds
    }

    fun digest(): SessionDigest {
        val p = run.performance
        val median = p?.fpsPercentile(0.5)
        return SessionDigest(
            runId = run.runId, startedAt = run.startedAt, build = run.buildVersion,
            driverKey = run.driver?.key, driverLoader = run.driver?.loader?.ifEmpty { null }, driverLabel = run.driver?.label,
            gameHash = run.moduleHashes.firstOrNull(), patchesKey = run.patchesKey,
            tested = TESTED.associateWith(::effective), otherSettings = otherSettings(),
            medianFps = median, lowFps = p?.fpsPercentile(0.05), p99Ms = p?.frameTimeUpperMs(0.99), sampledSeconds = p?.sampledSeconds ?: 0,
            shareUpTo33 = share { it <= UP_TO_33 }, shareNearMedian = median?.let { m -> share { it in m - 2..m + 2 } },
            slowPerMinute = p?.slowFrames?.takeIf { p.settledSeconds > 0 }?.let { it * 60.0 / p.settledSeconds },
            concealedPerThousand = p?.audioBlocksAfterStart?.takeIf { it > 0 }?.let { blocks -> p.audioConcealedAfterStart?.let { it * 1000.0 / blocks } },
            batteryStartC = p?.batteryStartC, batteryMaxC = p?.batteryMaxC, severeAtMinute = severeAtMinute(),
            generationShare = p?.takeIf { it.sampledSeconds > 0 }?.let { it.frameGenerationSeconds.toDouble() / it.sampledSeconds } ?: 0.0,
            fpsLimits = p?.fpsLimits.orEmpty(), displayHz = p?.displayHz.orEmpty(), opened = run.opened,
            // The notebook keeps this: no path or name out of the core's own words.
            endState = run.state, endReason = run.endReason?.let(LogRedactor::redact),
            oneTime = run.oneTime, inBackground = inBackground == true, playedMs = played(p), changedInGame = run.changedInGame.orEmpty(),
        )
    }

    /** A paused game, or one in the background, does not close: only its seconds with a picture count, when they were measured. */
    private fun played(p: RunPerformance?): Long = (run.playedMs ?: 0).let { if (p == null) it else minOf(it, p.sampledSeconds.coerceAtLeast(1) * 1000L) }

    /** One key for the rest of the list, wherever each value came from (the game's or the global). */
    private fun otherSettings(): String? {
        if (!listed) return null
        val rest = run.changedSettings.orEmpty()
            .filter { line -> line.substringBefore(IS).let { it !in TESTED && !neverMeasured(it) } }
            .map { it.removeSuffix(OWN) }.sorted()
        return ArchiveFiles.sha256(rest.joinToString("\n").byteInputStream()).take(16)
    }

    /** The recorder keeps the newest events only and the strip may lack readings: the earlier of the two. */
    private fun severeAtMinute(): Int? = listOfNotNull(
        events?.events?.firstOrNull { it.kind == "thermal" && it.detail in SEVERE }?.let { (it.atMs / 60_000).toInt() },
        strip?.let { s -> s.thermal.indexOfFirst { it >= THERMAL_SEVERE }.takeIf { it >= 0 }?.let { it * s.bucketSeconds / 60 } },
    ).minOrNull()

    private class Measured(val share: Double?, val seconds: Int, val limit: Int, val at1x: Boolean)

    companion object {
        /** A value the core only says is set (xe_changed_settings.h). */
        const val A_PATH = "(a path)"
        /** The settings a suggestion may write. */
        val TESTED: Set<String> = setOf(SessionAdvice.DRIVER, SessionAdvice.PIPELINE_THREADS, SessionAdvice.ASYNC_SHADERS,
            SessionAdvice.FPS_LIMIT, SessionAdvice.SCALE_X, SessionAdvice.SCALE_Y, SessionAdvice.AUDIO_BURSTS)
        /** Seconds played before the numbers say something of the game: its start is loading and menus. */
        const val MIN_SECONDS = 300
        /** At 1x, that much says the game's pace by itself: less may be its menus. */
        private const val AT_1X_SECONDS = 600

        /** How a line of the list is written ("GPU|framerate_limit = 30 (default 60) · this game") and cut. */
        private const val IS = " = "
        private const val DEFAULT = " (default "
        private const val OWN = " \u00b7 this game"
        private const val CLIPPED = "..."
        private const val MORE = "(more settings changed"
        private val ESCAPED = Regex("\\\\([\"\\\\])")
        /** Sections the core leaves out of the list. */
        private val UNLISTED = setOf("Profiles", "Storage")

        private const val UP_TO_33 = 33
        private const val CONSOLE_FPS = 60
        private const val EARLIER = 10
        private const val THERMAL_SEVERE = 3
        private val SEVERE = (THERMAL_SEVERE..6).map(::thermalStatusName).toSet()

        /** Where the settings screens' default is not the core's: DOCUMENTED_UX_DIVERGENCES in tools/check-settings-cvar-parity.py. */
        private val CORE_DEFAULTS = mapOf(
            SessionAdvice.PIPELINE_THREADS to "-1",
            "Vulkan|vulkan_validation" to "0",
            "Vulkan|vulkan_log_debug_messages" to "true",
            "Display|postprocess_scaling_and_sharpening" to "bilinear",
            "Display|postprocess_antialiasing" to "none",
        )

        /** The core's default for [key]: the schema's, which that tool holds to the core's. Null for a setting not in it. */
        private fun coreDefault(key: String): String? = CORE_DEFAULTS[key] ?: when (val s = SettingsSchema.byKey[key]) {
            is Setting.Bool -> s.default.toString()
            is Setting.IntRange -> s.default.toString()
            is Setting.ListChoice -> s.default
            is Setting.Text -> s.default
            is Setting.Action -> s.default
            null -> null
        }

        /** [limits] as measured, else the limit [booted] with (records of 0.5.6 have only that); null when neither is known. */
        private fun lowestLimit(limits: List<Int>, booted: String?): Int? =
            limits.ifEmpty { listOfNotNull(booted?.toIntOrNull()) }.minOfOrNull { if (it <= 0) CONSOLE_FPS else it }

        fun lowestLimit(d: SessionDigest): Int? = lowestLimit(d.fpsLimits, d.tested[SessionAdvice.FPS_LIMIT])

        /** Of [SessionDigest.tested]: both sides of the resolution scale were at 1x. */
        fun at1x(tested: Map<String, String?>): Boolean = tested[SessionAdvice.SCALE_X] == "1" && tested[SessionAdvice.SCALE_Y] == "1"

        /** Volume and controls change neither speed nor picture: they do not make two sessions different. */
        fun neverMeasured(key: String): Boolean = key.startsWith("HID|") || key == "APU|volume"

        /** "1/4": how many of the pixels of a [x] by [y] scale are left at 1x; null at 1x. */
        fun pixelShare(x: Int, y: Int): String? = (x.coerceAtLeast(1) * y.coerceAtLeast(1)).takeIf { it > 1 }?.let { "1/$it" }

        /**
         * [run] with what lies beside it ([events], [strip] by run id) and its title's sessions
         * among [runs]. A run that died before its title was known goes by its file.
         */
        fun of(run: SessionRun, runs: List<SessionRun>, events: (String) -> RunEventLog? = { null },
               strip: (String) -> SessionStrip? = { null }, memoryKillsTold: Boolean? = null): SessionFacts {
            val before = runs.asSequence()
                .filter { it.state.final && it.runId != run.runId && it.startedAt < run.startedAt }
                .filter { if (run.titleId != null) it.titleId.equals(run.titleId, ignoreCase = true) else it.gamePath == run.gamePath }
                .sortedByDescending { it.startedAt }.take(EARLIER).toList()
            return SessionFacts(run, events(run.runId), strip(run.runId),
                before.map { SessionFacts(it, events(it.runId), strip(it.runId)).digest() }, memoryKillsTold)
        }
    }
}
