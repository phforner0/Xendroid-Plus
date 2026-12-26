package xendroid.compose.sessions.calibration

import xendroid.compose.sessions.RunEventLog
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionAdvice.Rule
import xendroid.compose.sessions.SessionRun

/**
 * The suggestions as 0.6.0 made them, frozen: the ruler the current rules are held against
 * ([CalibrationTest]). Never fixed, never used by the app.
 */
object LegacyAdvice {
    data class Advice(val rule: Rule, val values: Map<String, String?>, val numbers: List<String> = emptyList())

    private const val DRIVER = "Vulkan|vulkan_lib_path"
    private const val PIPELINE_THREADS = "Vulkan|vulkan_pipeline_creation_threads"
    private const val FPS_LIMIT = "GPU|framerate_limit"
    private const val SCALE_X = "GPU|draw_resolution_scale_x"
    private const val SCALE_Y = "GPU|draw_resolution_scale_y"
    private const val AUDIO_BURSTS = "APU|apu_aaudio_buffer_bursts"
    private const val MAX_PIPELINE_THREADS = 5
    private const val MAX_AUDIO_BURSTS = 8
    private const val HOT_BATTERY_C = 45f
    private val AT_THE_LIMIT = setOf("severe", "critical", "emergency", "shutdown")

    fun worthALook(run: SessionRun): Boolean = run.state == RunState.FAILED || (run.playedMs ?: 0L) >= 60_000L

    fun of(run: SessionRun, setting: (String) -> String?, gameOwn: Set<String>, max: Int = 3, events: RunEventLog? = null): List<Advice> {
        val out = mutableListOf<Advice>()
        val failed = run.state == RunState.FAILED
        val crashed = failed && (run.nativeBacktrace != null || run.endReason.orEmpty().contains("native crash", ignoreCase = true))
        val driver = setting(DRIVER).orEmpty()
        if (crashed && driver.isNotBlank()) {
            out += Advice(Rule.SYSTEM_DRIVER, mapOf(DRIVER to ""), listOf(run.driver?.label ?: java.io.File(driver).parentFile?.name ?: driver))
        }
        val neverDrew = run.performance?.firstFrameSeconds == null && (run.performance?.sampledSeconds ?: 0) == 0
        if (failed && neverDrew && gameOwn.isNotEmpty()) {
            out += Advice(Rule.RESET_GAME, gameOwn.associateWith { null }, listOf(gameOwn.size.toString()))
        }
        val p = run.performance?.takeIf { it.sampledSeconds > 0 }
        if (p != null) {
            val median = p.fpsPercentile(0.5)
            val low = p.fpsPercentile(0.05)
            val p99 = p.frameTimeUpperMs(0.99)
            val limit = (setting(FPS_LIMIT)?.toIntOrNull() ?: p.fpsLimits.lastOrNull() ?: 0)
            val pipelines = p.pipelineCreations ?: 0
            val threads = setting(PIPELINE_THREADS)?.toIntOrNull() ?: 4
            if (pipelines >= 500 && p99 != null && p99 >= 50 && threads < MAX_PIPELINE_THREADS) {
                out += Advice(Rule.PIPELINES, mapOf(PIPELINE_THREADS to MAX_PIPELINE_THREADS.toString()), listOf(p99.toString(), pipelines.toString()))
            }
            val scale = maxOf(setting(SCALE_X)?.toIntOrNull() ?: 1, setting(SCALE_Y)?.toIntOrNull() ?: 1)
            val slow = median != null && limit > 0 && median < limit * 0.8
            if (slow && scale > 1) {
                out += Advice(Rule.SCALE_DOWN, mapOf(SCALE_X to "1", SCALE_Y to "1"), listOf(median.toString(), limit.toString(), "${scale}x"))
            } else if (limit == 60 && median != null && low != null && median in 34..52 && low < 40) {
                out += Advice(Rule.STEADY_30, mapOf(FPS_LIMIT to "30"), listOf(median.toString(), low.toString()))
            }
            val blocks = p.audioBlocks ?: 0
            val concealed = p.audioConcealedBlocks ?: 0
            val bursts = setting(AUDIO_BURSTS)?.toIntOrNull() ?: 4
            if (blocks > 0 && concealed * 100 > blocks && bursts < MAX_AUDIO_BURSTS) {
                out += Advice(Rule.AUDIO_BUFFER, mapOf(AUDIO_BURSTS to minOf(bursts + 2, MAX_AUDIO_BURSTS).toString()),
                    listOf("%.1f".format(java.util.Locale.ROOT, concealed * 100.0 / blocks)))
            }
            val hottest = p.batteryMaxC?.takeIf { it >= HOT_BATTERY_C }
            val throttled = events?.events.orEmpty().any { it.kind == "thermal" && it.detail in AT_THE_LIMIT }
            if ((hottest != null || throttled) && (limit == 0 || limit > 30) && out.none { it.values[FPS_LIMIT] != null }) {
                out += Advice(Rule.HEAT, mapOf(FPS_LIMIT to "30"), listOfNotNull(hottest?.let { "%.0f".format(java.util.Locale.ROOT, it) }))
            }
        }
        return out.sortedBy { if (it.rule.error) 0 else 1 }.take(max)
    }
}
