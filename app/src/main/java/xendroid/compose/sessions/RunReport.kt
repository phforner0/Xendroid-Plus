package xendroid.compose.sessions

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xendroid.compose.compatibility.CompatibilityReport
import xendroid.compose.core.LogRedactor

/** Device facts shown to the user before a run report is shared: model and versions, no identifiers. */
@Serializable
data class ReportDevice(
    val manufacturer: String,
    val model: String,
    val soc: String? = null,
    val android: String,
    val sdk: Int,
    val app: String,
)

/**
 * One run, packaged for sharing (C06, first version): the run record and its
 * performance summary, the flight recorder, the session strip, the user's compatibility results for the
 * title and the device. Built only when the user asks, shown before it leaves through
 * the Android share sheet (the user picks the destination every time), never uploaded
 * by the app. Raw logs are not included: Diagnostics shares those, redacted.
 */
@Serializable
data class RunReport(
    val version: Int = 1,
    val createdAt: Long,
    val device: ReportDevice,
    val run: SessionRun,
    val events: RunEventLog? = null,
    val compatibility: List<CompatibilityReport> = emptyList(),
    /** The run second by second, in slices: numbers only. Null when it was not recorded. */
    val strip: SessionStrip? = null,
    /** What self-help changed in the game, oldest first. */
    val help: List<ReportHelp> = emptyList(),
)

/** A change of the game's notebook as it leaves the phone: no session, driver, file or server of the player's. */
@Serializable
data class ReportHelp(
    val rule: String,
    val source: Source,
    val state: State,
    val verdict: Verdict? = null,
    val why: List<Why> = emptyList(),
    val change: Map<String, Change>,
    val appliedAt: Long,
    /** Settings an undo left alone, and the ones it sent to the global value. */
    val kept: List<String> = emptyList(),
    val toGlobal: List<String> = emptyList(),
)

object RunReports {
    private val json = Json { prettyPrint = true; encodeDefaults = true }
    private val knownFormats = setOf("iso", "zar", "xex", "xcp")
    /** Left out as the core leaves them out of its own list (xe_changed_settings.h). */
    private val privateSections = setOf("Storage", "Profiles")
    /** Servers, the room and the other consoles: they say who the player plays with. */
    private val privateNetworkKeys = setOf("Network|systemlink_signaling_url", "Network|systemlink_stun_server",
        "Network|systemlink_relay", "Network|systemlink_room", "Network|systemlink_peers", "Live|api_address", "Live|api_list")
    private const val HIDDEN = "(hidden)"

    private fun shared(key: String): Boolean = key.substringBefore('|') !in privateSections

    /** A value of [key] as it may leave the phone; null and empty stay, they say what was done. */
    private fun shared(key: String, value: String?): String? = when {
        value.isNullOrEmpty() -> value
        key in privateNetworkKeys -> HIDDEN
        '/' in value || '\\' in value -> SessionFacts.A_PATH
        else -> LogRedactor.redact(value)
    }

    /** A line of the session's settings, "Section|name = value". */
    private fun sharedLine(line: String): String {
        val key = line.substringBefore('=').trim()
        return if (key in privateNetworkKeys && '=' in line) "$key = $HIDDEN" else LogRedactor.redact(line)
    }

    /**
     * The share copy. The game path becomes its format only (the Title ID already names
     * the game; folders and file names stay on the device); free text (end reason,
     * event details, the user's notes) goes through the log redactor.
     */
    fun build(run: SessionRun, events: RunEventLog?, compatibility: List<CompatibilityReport>,
              device: ReportDevice, now: Long, strip: SessionStrip? = null, help: GameHelp? = null): RunReport {
        val format = run.gamePath.substringAfterLast('/').substringAfterLast('.', "").lowercase()
            .takeIf { it in knownFormats }
        return RunReport(
            createdAt = now,
            device = device,
            run = run.copy(
                gamePath = "[game file]" + (format?.let { ".$it" } ?: ""),
                profileXuid = null,
                endReason = run.endReason?.let(LogRedactor::redact),
                changedSettings = run.changedSettings?.map(::sharedLine),
                changedInGame = run.changedInGame?.map(LogRedactor::redact),
                nativeBacktrace = run.nativeBacktrace?.let { crash ->
                    crash.copy(thread = crash.thread?.let(LogRedactor::redact), cause = crash.cause?.let(LogRedactor::redact),
                        abortMessage = crash.abortMessage?.let(LogRedactor::redact))
                },
            ),
            events = events?.copy(events = events.events.map { it.copy(detail = LogRedactor.redact(it.detail)) }),
            compatibility = compatibility.map { it.copy(note = LogRedactor.redact(it.note)) },
            strip = strip,
            help = help?.withoutPaths()?.entries.orEmpty().map { e ->
                ReportHelp(e.rule, e.source, e.state, e.verdict, e.why,
                    e.change.filterKeys(::shared).mapValues { (key, c) ->
                        Change(shared(key, c.before), shared(key, c.wrote), shared(key, c.globalBefore))
                    },
                    e.appliedAt, e.kept.filter(::shared), e.toGlobal.filter(::shared))
            },
        )
    }

    /** What the user reviews before sharing: everything in the report except the raw numbers. */
    fun preview(report: RunReport): List<String> = buildList {
        val run = report.run
        add("Device: ${report.device.manufacturer} ${report.device.model}" +
            (report.device.soc?.let { " · $it" } ?: "") + " · Android ${report.device.android} (API ${report.device.sdk})")
        add("App: ${report.device.app}")
        add("Game: Title ID ${run.titleId ?: "unknown"} · ${run.gamePath} · started from ${run.launchSource}")
        add("Run: ${describeRun(run)}")
        run.opened?.let { add("Boot guard: " + if (it) "the game opened" else "the game was not seen opening") }
        run.nativeBacktrace?.let { crash ->
            add("Native crash: ${describeNativeCrash(crash)}")
            crash.abortMessage?.let { add("  abort: $it") }
            crash.frames.forEach { add("  $it") }
        }
        run.driver?.let { add("Driver: ${it.label}") }
        run.performance?.let { perf ->
            add("Performance: ${perf.sampledSeconds} s sampled" +
                (perf.fpsPercentile(0.5)?.let { ", median $it FPS" } ?: ""))
            describeFrameTimes(perf)?.let { add("Frame time: $it") }
            describeAudio(perf)?.let { add("Audio: $it") }
            describeFrameGeneration(perf)?.let { add("Frame generation: $it") }
        }
        run.changedSettings?.let { settings ->
            // The core's own "(more settings changed, not listed)" is not a setting.
            val count = settings.count { !it.startsWith("(") }
            add(if (count == 0) "Settings: all at the core's defaults" else "Settings changed from defaults: $count")
            settings.forEach { add("  $it") }
        }
        run.changedInGame?.takeIf { it.isNotEmpty() }?.let { add("Changed in the game's menu: ${it.joinToString(", ")}") }
        run.patchesKey?.let { add("Patches at the start: $it") }
        report.strip?.let { add("Second by second: ${it.fps.size} slices of ${it.bucketSeconds} s (FPS, hitches, pipelines, audio, heat)") }
        if (report.help.isNotEmpty()) add("Self-help changes in this game: ${report.help.size}")
        report.help.forEach { h ->
            add("  ${h.rule} · ${h.state.name.lowercase()}" + (h.verdict?.let { " (${it.name.lowercase()})" } ?: "") + " · " +
                h.change.entries.joinToString("; ") { (key, c) -> "$key: ${c.before ?: "global"} -> ${c.wrote ?: "global"}" })
        }
        add("Timeline: ${report.events?.events?.size ?: 0} events")
        add("Your compatibility results: ${report.compatibility.size}" +
            if (report.compatibility.any { it.note.isNotBlank() }) " (with your notes)" else "")
    }

    /** ZIP with the report as JSON and the timeline as text; written to a temp file, then renamed. */
    fun write(destination: File, report: RunReport): File {
        destination.parentFile?.mkdirs()
        val temporary = File(destination.parentFile, ".${destination.name}.tmp")
        try {
            ZipOutputStream(temporary.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("run-report.json"))
                zip.write(json.encodeToString(report).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("timeline.txt"))
                val text = buildString {
                    preview(report).forEach { appendLine(it) }
                    appendLine()
                    report.events?.let { log ->
                        if (log.dropped > 0) appendLine("(${log.dropped} earlier events were not kept)")
                        log.events.forEach { appendLine(describeEvent(it)) }
                    }
                }
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            if (!temporary.renameTo(destination)) error("Could not finalize the run report")
            return destination
        } finally {
            temporary.delete()
        }
    }
}
