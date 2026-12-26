package xendroid.compose.sessions

import java.io.File
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xendroid.compose.archive.ArchiveFiles

/** BEGIN → RUNNING → (ENDING) → ENDED, or FAILED/INTERRUPTED. The last three are final. */
enum class RunState { BEGIN, RUNNING, ENDING, ENDED, FAILED, INTERRUPTED;
    val final: Boolean get() = this == ENDED || this == FAILED || this == INTERRUPTED
}

/**
 * One guest execution (one :emu boot). Written by the :emu process while it runs and
 * finalized exactly once: by the host on a normal exit, or later by the frontend for a
 * process that died without finishing (crash, kill, OOM). Title ID comes from the core,
 * never from the launch intent. [lastSeenAt] bounds the duration of an interrupted run.
 */
@Serializable
data class SessionRun(
    val version: Int = 1,
    val runId: String,
    val state: RunState,
    val launchSource: String,
    val gamePath: String,
    val buildVersion: String,
    val pid: Int,
    val startedAt: Long,
    val titleId: String? = null,
    val runningAt: Long? = null,
    val lastSeenAt: Long,
    val endedAt: Long? = null,
    val endReason: String? = null,
    /** The Vulkan driver build the guest ran on, once the presenter reported it. */
    val driver: xendroid.compose.driver.DriverIdentity? = null,
    /** Latest summary written by the host (heartbeat or finish); absent for older runs. */
    val performance: RunPerformance? = null,
    /** L06: the XUID of P1's profile when the title started (the library names it); never
     *  part of a shared report. */
    val profileXuid: String? = null,
    /** L10: the game's module hashes as its patches were matched (main executable first), so
     *  the patches screen can tell which files are for this version. */
    val moduleHashes: List<String> = emptyList(),
    /** C06: the settings away from the core's defaults as the run booted, one line each
     *  ("GPU|framerate_limit = 30 (default 60) · this game"); null when not recorded (older
     *  runs, a title that never started), empty when everything was at its default. */
    val changedSettings: List<String>? = null,
    /** The crashing thread's backtrace from the platform's tombstone, for a native crash
     *  (API 31+), filled in when the run is reconciled after its process died. */
    val nativeBacktrace: NativeBacktrace? = null,
    /** The patches on when the title started ([patchesKeyOf]); null when not recorded. */
    val patchesKey: String? = null,
    /** Whether the game drew real frames, as the boot guard saw it: true once it confirmed the
     *  start, false while it was watching and had not; null when nobody watched (older records,
     *  a start with options for one time). Never a guess from the seconds measured. */
    val opened: Boolean? = null,
    /** Keys the player changed in the game's own menu during the session ("Section|name", or an
     *  app key), also the ones changed back since; null in older records. */
    val changedInGame: List<String>? = null,
    /** Started with options for one time, by "Start with…" or the failure screen: not how the game is set. */
    val oneTime: Boolean = false,
) {
    /** Time the title was actually running; null until it started. */
    val playedMs: Long? get() = runningAt?.let { start -> ((endedAt ?: lastSeenAt) - start).coerceAtLeast(0) }
}

/** What the frontend knows about a process that did not finalize its run. */
data class ProcessFate(val alive: Boolean, val crashed: Boolean = false, val reason: String? = null,
                       val backtrace: NativeBacktrace? = null)

data class TitleActivity(val titleId: String, val lastPlayedAt: Long, val playedMs: Long, val runs: Int)

/** "0 min", "<1 min", "42 min", "3 h 05 min" — play time as shown in the library. */
fun formatPlayTime(ms: Long): String {
    if (ms <= 0L) return "0 min"
    val minutes = ms / 60_000
    return when {
        minutes < 1 -> "<1 min"
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h ${"%02d".format(minutes % 60)} min"
    }
}

/**
 * Durable run records in one directory (internal storage; both app processes). Every
 * transition is a read-check-write under one file lock, so the host finishing a run
 * and the frontend reconciling it can never both finalize it.
 */
class SessionRunStore(
    private val root: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxRecords: Int = 300,
    /** Where the core leaves its GPU loss report ([GpuLossReport]); null when there is none to read. */
    private val gpuReport: () -> File? = { null },
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val idPattern = Regex("[0-9a-f-]{36}")
    private val titlePattern = Regex("[0-9A-F]{8}")
    private val xuidPattern = Regex("[0-9A-F]{16}")
    private val hashPattern = Regex("[0-9A-F]{16}")
    private val patchesPattern = Regex("[0-9a-f]{8}")

    private fun file(runId: String): File {
        require(idPattern.matches(runId)) { "Invalid run id" }
        return File(root, "$runId.json")
    }

    /** Flight recorder of a run, beside its record; not "*.json", so run listings never read it. */
    private fun eventsFile(runId: String): File {
        require(idPattern.matches(runId)) { "Invalid run id" }
        return File(root, "$runId$EVENTS")
    }

    /** The run second by second ([SessionStrip]), beside its record like the events. */
    private fun stripFile(runId: String): File {
        require(idPattern.matches(runId)) { "Invalid run id" }
        return File(root, "$runId$STRIP")
    }

    /** Where the run's core leaves a fatal error's message before it aborts (xe_fatal_report.h). */
    fun fatalReportFile(runId: String): File {
        require(idPattern.matches(runId)) { "Invalid run id" }
        return File(root, "$runId$FATAL")
    }

    /** First line of the fatal message the run's process left, bounded; null when there is none. */
    private fun fatalMessage(runId: String): String? = runCatching {
        val file = fatalReportFile(runId)
        if (!file.isFile || file.length() > 16 * 1024) return null
        file.readText().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
            ?.filter { it >= ' ' }?.take(180)
    }.getOrNull()

    private fun <T> locked(block: () -> T): T = xendroid.compose.archive.withDirectoryLock(root, block)

    private fun read(file: File): SessionRun? = runCatching {
        if (!file.isFile || file.length() > 256 * 1024) return null
        json.decodeFromString<SessionRun>(file.readText())
    }.getOrNull()

    private fun write(run: SessionRun) = ArchiveFiles.atomicText(file(run.runId), json.encodeToString(run))

    /** Starts a run; the returned id is the handle for every later transition. */
    fun begin(launchSource: String, gamePath: String, buildVersion: String, pid: Int, oneTime: Boolean = false): SessionRun = locked {
        val now = clock()
        val run = SessionRun(runId = UUID.randomUUID().toString(), state = RunState.BEGIN,
            launchSource = launchSource.take(32), gamePath = gamePath.take(4096), buildVersion = buildVersion.take(128),
            pid = pid, startedAt = now, lastSeenAt = now, changedInGame = emptyList(), oneTime = oneTime)
        write(run)
        prune()
        run
    }

    /** First observation of the running title (from the core). Later calls only refresh lastSeenAt
     * and fill in the driver (and the boot's changed settings and patches) if they were not known yet. */
    fun running(runId: String, titleId: String, driver: xendroid.compose.driver.DriverIdentity? = null,
                profileXuid: String? = null, moduleHashes: List<String> = emptyList(),
                changedSettings: List<String>? = null, patchesKey: String? = null): SessionRun? =
        transition(runId) { run, now ->
            require(titlePattern.matches(titleId)) { "Invalid Title ID" }
            val profile = profileXuid?.trim()?.uppercase()?.takeIf { xuidPattern.matches(it) }
            val settings = run.changedSettings ?: changedSettings?.let(::boundSettings)
            val patches = run.patchesKey ?: patchesKey?.takeIf { patchesPattern.matches(it) }
            if (run.state == RunState.BEGIN) {
                run.copy(state = RunState.RUNNING, titleId = titleId, runningAt = now, lastSeenAt = now, driver = driver,
                    profileXuid = profile, moduleHashes = mergeHashes(run.moduleHashes, moduleHashes),
                    changedSettings = settings, patchesKey = patches)
            } else run.copy(lastSeenAt = now, driver = run.driver ?: driver, profileXuid = run.profileXuid ?: profile,
                moduleHashes = mergeHashes(run.moduleHashes, moduleHashes), changedSettings = settings,
                patchesKey = patches)
        }

    /** One printable line per setting, each and all of them bounded (the record stays small). */
    private fun boundSettings(lines: List<String>): List<String> =
        lines.map { line -> line.filter { it >= ' ' }.take(MAX_SETTING_CHARS) }.filter { it.isNotBlank() }.take(MAX_SETTINGS)

    fun heartbeat(runId: String, performance: RunPerformance? = null,
                  driver: xendroid.compose.driver.DriverIdentity? = null,
                  moduleHashes: List<String> = emptyList(), strip: SessionStrip? = null): SessionRun? = transition(runId, strip,
        // Written late, after a newer one: it would take seconds, and the strip, back.
        stale = { run -> performance != null && run.performance.let { it != null && performance.seconds < it.seconds } },
    ) { run, now ->
        run.copy(lastSeenAt = now, performance = performance ?: run.performance, driver = run.driver ?: driver,
            moduleHashes = mergeHashes(run.moduleHashes, moduleHashes))
    }

    /** Loading order kept (a DLL loads after the executable), each once, 16 hex digits, bounded. */
    private fun mergeHashes(known: List<String>, seen: List<String>): List<String> =
        (known + seen.map { it.trim().uppercase() }.filter { hashPattern.matches(it) }).distinct().take(MAX_MODULE_HASHES)

    /** The user chose to exit; the process may still be shutting down. */
    fun ending(runId: String, reason: String): SessionRun? = transition(runId) { run, now ->
        run.copy(state = RunState.ENDING, lastSeenAt = now, endReason = reason.take(200))
    }

    /** Run time a summary accounts for, paused or not: it only grows along a run. */
    private val RunPerformance.seconds get() = sampledSeconds + idleSeconds

    /**
     * Final transition by the run's own process. A run that is already final is left as it is.
     * [changedKeys]: what the host saw change in the menu, in case its own write never ran.
     */
    fun finish(runId: String, state: RunState, reason: String, performance: RunPerformance? = null,
               strip: SessionStrip? = null, changedKeys: Collection<String> = emptyList()): SessionRun? {
        require(state.final) { "Not a final state" }
        return transition(runId, strip) { run, now ->
            run.copy(state = state, endedAt = now, lastSeenAt = now, endReason = run.endReason ?: reason.take(200),
                performance = performance ?: run.performance,
                changedInGame = if (changedKeys.isEmpty()) run.changedInGame else withChanged(run.changedInGame, changedKeys))
                .withoutFalseNotOpened()
        }
    }

    /** Newest finished run of a title, or null. */
    fun lastRun(titleId: String): SessionRun? =
        runs().firstOrNull { it.titleId.equals(titleId, ignoreCase = true) && it.state.final }

    /**
     * Replaces the flight recorder log of a run (C01). Refused once the run is final or gone, and
     * when the log on disk has recorded more: flushes may be written out of order.
     */
    fun saveEvents(runId: String, log: RunEventLog): Unit = locked {
        val run = read(file(runId))
        if (run == null || run.state.final) return@locked
        val kept = readEvents(runId)
        if (kept != null && kept.recorded > log.recorded) return@locked
        ArchiveFiles.atomicText(eventsFile(runId), json.encodeToString(log))
    }

    /** Events recorded so far, the ones the ring dropped included. */
    private val RunEventLog.recorded get() = dropped + events.size

    /** The run's last flushed flight recorder log; null when there is none or it is damaged. */
    fun events(runId: String): RunEventLog? = locked { readEvents(runId) }

    private fun readEvents(runId: String): RunEventLog? {
        val file = eventsFile(runId)
        return runCatching {
            if (!file.isFile || file.length() > 256 * 1024) null
            else json.decodeFromString<RunEventLog>(file.readText())
        }.getOrNull()
    }

    /**
     * Whether the game drew real frames, by the boot guard: [confirmed] false as it starts
     * watching, true at once when it confirms (a crash may follow). On disk when this returns.
     */
    fun opened(runId: String, confirmed: Boolean = true): SessionRun? = transition(runId) { run, now ->
        run.copy(lastSeenAt = now, opened = confirmed || run.opened == true)
    }

    /** The player changed [keys] in the game's own menu; they stay listed even if changed back. */
    fun changedInGame(runId: String, keys: Collection<String>): SessionRun? = transition(runId) { run, now ->
        val all = withChanged(run.changedInGame, keys)
        // A slider reports every step: only a new key is worth a write.
        if (all == run.changedInGame) run else run.copy(lastSeenAt = now, changedInGame = all)
    }

    private fun withChanged(known: List<String>?, keys: Collection<String>): List<String> =
        (known.orEmpty() + keys.map { key -> key.filter { it >= ' ' }.trim().take(MAX_KEY_CHARS) }.filter { it.isNotEmpty() })
            .distinct().take(MAX_CHANGED_KEYS)

    /** R9: a file the core did not take, or a session left before the guard was sure, is no proof the game does not open. */
    private fun SessionRun.withoutFalseNotOpened(): SessionRun =
        if (opened == false && state.final && !SessionAdvice.didNotOpen(this)) {
            copy(opened = null)
        } else this

    /** The run's last written strip; null when there is none or it is damaged. */
    fun strip(runId: String): SessionStrip? = locked {
        val file = stripFile(runId)
        runCatching {
            if (!file.isFile || file.length() > SessionStrip.MAX_BYTES) null
            else json.decodeFromString<SessionStrip>(file.readText()).checked()
        }.getOrNull()
    }

    /** [strip] is written with the record, under the same lock; the record comes first and never depends on it. */
    private fun transition(runId: String, strip: SessionStrip? = null, stale: (SessionRun) -> Boolean = { false },
                           change: (SessionRun, Long) -> SessionRun): SessionRun? = locked {
        val file = file(runId)
        val current = read(file) ?: return@locked null
        if (current.state.final || stale(current)) return@locked current
        change(current, clock()).also { if (it !== current) write(it) }.also {
            if (strip != null && strip.fps.isNotEmpty()) runCatching {
                val text = json.encodeToString(strip)
                if (text.length <= SessionStrip.MAX_BYTES) ArchiveFiles.atomicText(stripFile(runId), text)
            }
        }
    }

    /**
     * Finalizes runs whose process is gone without finishing them. [fate] answers for a
     * pid (alive, or how it died); a live process keeps its run open. Returns the runs
     * finalized by this call.
     */
    fun reconcile(fate: (Int) -> ProcessFate): List<SessionRun> = locked {
        val records = root.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { file -> read(file)?.let { file to it } }
        val reportAt = runCatching { gpuReport()?.takeIf { it.isFile }?.lastModified() }.getOrNull()
        val lostRun = GpuLossReport.runToBlame(reportAt, records.map { it.second.runId to it.second.startedAt })
        records.mapNotNull { (_, run) ->
            if (run.state.final) return@mapNotNull null
            val process = fate(run.pid)
            if (process.alive) return@mapNotNull null
            // The core's own words beat the platform's "native crash" (e.g. GPU device lost).
            val fatal = fatalMessage(run.runId)
            val gpuLost = run.runId == lostRun
            val state = when {
                fatal != null || gpuLost -> RunState.FAILED
                run.state == RunState.ENDING -> RunState.ENDED     // exit was requested; it finished dying
                process.crashed -> RunState.FAILED
                else -> RunState.INTERRUPTED
            }
            // A native crash's own line (xe_crash_record.h) already says what it is.
            val reason = fatal?.let { if (it.startsWith(NATIVE_CRASH)) it else "fatal error: $it" }
                // The platform's line carries the exit code when it knows it.
                ?: GpuLossReport.REASON.takeIf { gpuLost && process.reason?.startsWith("GPU device lost") != true }
                ?: run.endReason ?: process.reason
                ?: "process ended without finishing the run"
            run.copy(state = state, endedAt = run.lastSeenAt, endReason = reason,
                nativeBacktrace = process.backtrace ?: run.nativeBacktrace).withoutFalseNotOpened().also(::write)
        }
    }

    fun runs(): List<SessionRun> = locked {
        root.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull(::read).sortedByDescending { it.startedAt }
    }

    /** Recents and play time per title, from runs whose title actually started. */
    fun titleActivity(): List<TitleActivity> = titleActivityOf(runs())

    /** Keeps the newest [maxRecords] final runs; open runs are never pruned. A strip or a flight
     *  recorder log goes with its run, and one whose run is gone is removed too. */
    private fun prune() {
        val finals = root.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { f -> read(f)?.let { f to it } }.filter { it.second.state.final }
            .sortedByDescending { it.second.startedAt }
        finals.drop(maxRecords).forEach { it.first.delete() }
        for (suffix in listOf(EVENTS, FATAL, STRIP)) {
            root.listFiles { f -> f.name.endsWith(suffix) }.orEmpty()
                .filter { !File(root, it.name.removeSuffix(suffix) + ".json").isFile }
                .forEach { it.delete() }
        }
        // A writer that died between creating and renaming its temp file leaves it behind.
        val stale = clock() - 24 * 60 * 60 * 1000L
        root.listFiles { f -> f.name.endsWith(".tmp") && f.lastModified() < stale }.orEmpty().forEach { it.delete() }
    }

    private companion object {
        const val EVENTS = ".events"
        const val FATAL = ".fatal"
        const val STRIP = ".strip"
        const val NATIVE_CRASH = "native crash: "
        /** The host's reason when the player gives up waiting for the start. */
        const val CANCELLED = "cancelled while starting"
        const val MAX_MODULE_HASHES = 16
        // The core lists at most 200 and says when there were more (xe_changed_settings.h).
        const val MAX_SETTINGS = 201
        const val MAX_SETTING_CHARS = 240
        const val MAX_CHANGED_KEYS = 64
        const val MAX_KEY_CHARS = 120
    }
}

/** The patches a title starts with, as 8 hex digits: one line per patch that is on, in any order
 *  (none on has a key too, so it is not taken for "not recorded"). */
fun patchesKeyOf(enabled: List<String>): String =
    ArchiveFiles.sha256(enabled.sorted().joinToString("\n").byteInputStream()).take(8)

/** Recents and play time per title, from the finished runs among [runs] whose title started. */
fun titleActivityOf(runs: List<SessionRun>): List<TitleActivity> = runs.filter { it.titleId != null && it.state.final }
    .groupBy { it.titleId!!.uppercase() }
    .map { (title, runs) ->
        TitleActivity(title, runs.maxOf { it.endedAt ?: it.lastSeenAt }, runs.sumOf { it.playedMs ?: 0L }, runs.size)
    }
    .sortedByDescending { it.lastPlayedAt }

/** The game path of each title's newest finished run (L06: where a missing game was last). */
fun lastGamePaths(runs: List<SessionRun>): Map<String, String> = runs
    .filter { it.titleId != null && it.state.final && it.gamePath.isNotBlank() }
    .sortedByDescending { it.startedAt }
    .distinctBy { it.titleId!!.uppercase() }
    .associate { it.titleId!!.uppercase() to it.gamePath }

/** One line for the library: how the run ended and for how long the title ran. */
fun describeRun(run: SessionRun): String {
    val played = run.playedMs?.let { " after ${formatPlayTime(it)}" } ?: ""
    return when (run.state) {
        RunState.ENDED -> if (run.titleId != null && run.runningAt != null) "ended normally$played" else "closed before the game started"
        RunState.FAILED -> "failed$played: ${run.endReason ?: "unknown cause"}"
        RunState.INTERRUPTED -> "interrupted$played: ${run.endReason ?: "unknown cause"}"
        RunState.BEGIN, RunState.RUNNING, RunState.ENDING -> "still open"
    }
}
