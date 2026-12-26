package xendroid.compose.sessions.calibration

import java.util.Random
import xendroid.compose.driver.DriverIdentity
import xendroid.compose.sessions.NativeBacktrace
import xendroid.compose.sessions.RunEvent
import xendroid.compose.sessions.RunEventLog
import xendroid.compose.sessions.RunPerformance
import xendroid.compose.sessions.RunPerformanceAccumulator
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionDigest
import xendroid.compose.sessions.SessionFacts
import xendroid.compose.sessions.SessionRun
import xendroid.compose.sessions.SessionStrip
import xendroid.compose.sessions.SessionStripRecorder
import xendroid.compose.sessions.thermalStatusName

/**
 * A made-up session, second by second, through the same recorders the host uses: totals and
 * strip agree with each other because nobody wrote them by hand.
 */
class Play(seed: Int = 1, private val limit: Int = 0, audioBackend: Long = 1) {
    private val random = Random(seed.toLong())
    private val totals = RunPerformanceAccumulator()
    private val recorder = SessionStripRecorder()
    private val frameMs = LongArray(251)
    private val shaders = LongArray(2)
    private val audio = longArrayOf(audioBackend, 0, 0, 0)
    private var frames = 0L
    private var second = 0
    private val log = mutableListOf(RunEvent(0, "lifecycle", "foreground"))
    private var thermal = 0

    init { tick(0, false, limit) }

    private fun tick(fps: Int, generation: Boolean, limit: Int) {
        totals.sample(fps > 0, fps.toDouble(), frames, 0, generation, frames, limit, 120f)
        totals.frameTimes(frameMs)
        totals.compiles(shaders)
        totals.audio(audio)
        totals.endSecond(thermal)?.let(recorder::second)
    }

    /**
     * [fps] give or take [spread]. Every [each] seconds: [hitches] frames of 90 ms, [shaderMs]
     * of pipeline creation in [pipelines] pipelines, [late] audio blocks; [apart]: the creation
     * comes in another second than the hitches. [battery]: from, to.
     */
    fun go(seconds: Int, fps: Int, spread: Int = 1, each: Int = 0, hitches: Int = 0, shaderMs: Int = 0, pipelines: Int = 0, apart: Boolean = false,
           late: Int = 0, battery: Pair<Float, Float>? = null, heat: Int = 0, generation: Boolean = false, limit: Int = this.limit): Play {
        if (heat != thermal) { thermal = heat; log += RunEvent(second * 1000L, "thermal", thermalStatusName(heat)) }
        repeat(seconds) { i ->
            val now = if (fps == 0) 0 else (fps + random.nextInt(2 * spread + 1) - spread).coerceAtLeast(1)
            val event = each > 0 && i % each == each / 2
            val slow = if (event) minOf(hitches, now) else 0
            frames += now
            if (now > 0) frameMs[(1000 / now).coerceAtMost(250)] += (now - slow).toLong()
            frameMs[90] += slow.toLong()
            if (each > 0 && i % each == (if (apart) 0 else each / 2)) { shaders[0] += pipelines.toLong(); shaders[1] += shaderMs * 1_000_000L }
            audio[1] += if (now > 0) 187 else 0
            if (event) audio[2] += late.toLong()
            if (battery != null && i % 30 == 0) totals.battery(battery.first + (battery.second - battery.first) * i / seconds)
            if (battery != null && i == seconds - 1) totals.battery(battery.second)
            tick(now, generation, limit)
            second++
        }
        return this
    }

    fun background(): Play { log += RunEvent(second * 1000L, "lifecycle", "background"); return this }

    val seconds: Int get() = second
    fun performance(): RunPerformance = totals.snapshot().copy(firstFrameSeconds = 8)
    fun strip(): SessionStrip = recorder.snapshot()
    fun events() = RunEventLog(events = log.toList())
}

object Sessions {
    const val TITLE = "4D5307E6"
    const val TURNIP_PATH = "/data/user/0/app/files/drivers/turnip-25/libvulkan_freedreno.so"

    val TURNIP = DriverIdentity(vendorId = "0x5143", deviceId = "0x44050000", driverVersion = "1", api = "1.3", driverName = "Turnip", driverInfo = "Mesa 25.1.0",
        gpu = "Adreno (TM) 825", uuid = "01", loader = "custom", library = "libvulkan_freedreno.so")
    val TURNIP_NEWER = TURNIP.copy(driverVersion = "2", driverInfo = "Mesa 25.3.0", uuid = "02")
    val QUALCOMM = TURNIP.copy(driverVersion = "9", driverName = "Qualcomm", driverInfo = "800", uuid = "03", loader = "system", library = "")

    /** What a new installation starts with (default_config.toml), and the core's own default where it is another. */
    private val INSTALLED = mapOf(SessionAdvice.FPS_LIMIT to "0", SessionAdvice.PIPELINE_THREADS to "4", SessionAdvice.SCALE_X to "1",
        SessionAdvice.SCALE_Y to "1", SessionAdvice.AUDIO_BURSTS to "4", SessionAdvice.DRIVER to "", SessionAdvice.ASYNC_SHADERS to "true")
    private val CORE = INSTALLED + mapOf(SessionAdvice.FPS_LIMIT to "60", SessionAdvice.PIPELINE_THREADS to "-1")

    fun scale(n: Int) = mapOf(SessionAdvice.SCALE_X to "$n", SessionAdvice.SCALE_Y to "$n")

    /** The settings screens' view of a game whose own values are [own]: what [SessionAdvice.Game.saved] answers. */
    fun saved(own: Map<String, String> = emptyMap()): (String) -> String? = (INSTALLED + own)::get

    fun crash(vararg files: String) = NativeBacktrace(frames = files.mapIndexed { i, file -> "#%02d pc %016x  %s".format(i, 0x1a2b3c + i, file) })

    /** A finished session of [play] (null: it never got that far) that ran with [settings] over a new installation's. */
    fun session(play: Play?, settings: Map<String, String> = emptyMap(), state: RunState = RunState.ENDED, reason: String? = "activity finished",
                driver: DriverIdentity? = QUALCOMM, crash: NativeBacktrace? = null, opened: Boolean? = true, at: Long = 1_000_000_000,
                seconds: Int = play?.seconds ?: 20, id: String = "now", earlier: List<SessionDigest> = emptyList(), tellsMemory: Boolean? = true): SessionFacts {
        val ran = INSTALLED + settings
        val lines = ran.filter { (key, value) -> value != CORE[key] }.map { (key, value) ->
            if (key == SessionAdvice.DRIVER) "$key = (a path) \u00b7 this game" else "$key = $value (default ${CORE[key]}) \u00b7 this game"
        }
        val run = SessionRun(runId = id, state = state, launchSource = "library", gamePath = "/games/a.iso", buildVersion = "0.6.1", pid = 1,
            startedAt = at, titleId = TITLE, runningAt = if (play != null) at else null, lastSeenAt = at + seconds * 1000L, endedAt = at + seconds * 1000L,
            endReason = reason, driver = driver, performance = play?.performance(), moduleHashes = listOf("00112233AABBCCDD"),
            changedSettings = if (play != null) lines else null, nativeBacktrace = crash, patchesKey = "01234567", opened = opened, changedInGame = emptyList())
        return SessionFacts(run, play?.events(), play?.strip(), earlier, tellsMemory)
    }

    /** The same session as 0.6.0 recorded it: no strip, no joined counters, no word on the opening. */
    fun SessionFacts.asOf060(): SessionFacts = copy(strip = null, run = run.copy(patchesKey = null, opened = null, changedInGame = null,
        performance = run.performance?.copy(slowFrames = null, slowFramesCompiling = null, compilingSeconds = null, audioBlocksAfterStart = null, audioConcealedAfterStart = null)))
}
