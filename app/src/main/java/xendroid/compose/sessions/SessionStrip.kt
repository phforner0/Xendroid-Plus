package xendroid.compose.sessions

import kotlinx.serialization.Serializable

/**
 * A run in order, in slices of [bucketSeconds]: what the totals of [RunPerformance] cannot say.
 * Every list has one entry per slice.
 */
@Serializable
data class SessionStrip(
    val version: Int = 1,
    val bucketSeconds: Int = 10,
    /** Median guest FPS of the slice's active seconds; -1 = none (paused). */
    val fps: List<Int> = emptyList(),
    /** The slice's worst active second; -1 = none. */
    val low: List<Int> = emptyList(),
    /** Guest frames of 50 ms or longer; in this list and the next two, -1 = not measured. */
    val slow: List<Int> = emptyList(),
    /** Milliseconds spent creating pipelines. */
    val compileMs: List<Int> = emptyList(),
    /** Audio blocks filled in because the emulator was late. */
    val concealed: List<Int> = emptyList(),
    /** Battery temperature in tenths of a degree; -1 = not read. */
    val batteryDeciC: List<Int> = emptyList(),
    /** Thermal status of the phone (PowerManager.THERMAL_STATUS_*), the worst of the slice; -1 = not read. */
    val thermal: List<Int> = emptyList(),
    /** The ones of [slow] that pipeline creation was behind, second by second; -1 = not measured. */
    val slowCompiling: List<Int> = emptyList(),
) {
    /**
     * This strip as a reader can use it: a list its writer did not carry becomes "not measured".
     * Null when there is nothing in it or the slices do not line up (a damaged file).
     */
    fun checked(): SessionStrip? {
        val slices = fps.size
        if (slices == 0 || bucketSeconds <= 0) return null
        val lists = listOf(low, slow, compileMs, concealed, batteryDeciC, thermal, slowCompiling)
            .map { if (it.isEmpty()) List(slices) { -1 } else it }
        if (lists.any { it.size != slices }) return null
        return copy(low = lists[0], slow = lists[1], compileMs = lists[2], concealed = lists[3], batteryDeciC = lists[4], thermal = lists[5],
            slowCompiling = lists[6])
    }

    companion object {
        /** A strip file over this is not ours: neither written nor read. */
        const val MAX_BYTES = 64 * 1024
    }
}

/** One second of a run, as [RunPerformanceAccumulator.endSecond] measured it; null = not measured. */
data class StripSecond(
    /** Guest FPS; null = paused, in the background or no new frame. */
    val fps: Int? = null,
    val slow: Int? = null,
    val compileMs: Int? = null,
    val concealed: Int? = null,
    val batteryDeciC: Int? = null,
    val thermal: Int? = null,
    /** The ones of [slow] that pipeline creation was behind. */
    val slowCompiling: Int? = null,
)

/**
 * Builds the [SessionStrip] in the host process, one [second] per second. At [maxBuckets] slices
 * they are joined two by two, so any run fits. Not thread-safe.
 */
class SessionStripRecorder(private val maxBuckets: Int = 240) {
    init { require(maxBuckets >= 2 && maxBuckets % 2 == 0) { "Slices are joined in pairs" } }

    private var bucketSeconds = SessionStrip().bucketSeconds
    /** Every second's FPS (-1 = none), two bytes each: a joined slice keeps its true median. */
    private var fps = ShortArray(1024)
    private var seconds = 0
    private val slow = IntArray(maxBuckets) { -1 }
    private val compileMs = IntArray(maxBuckets) { -1 }
    private val concealed = IntArray(maxBuckets) { -1 }
    private val battery = IntArray(maxBuckets) { -1 }
    private val thermal = IntArray(maxBuckets) { -1 }
    private val slowCompiling = IntArray(maxBuckets) { -1 }

    fun second(s: StripSecond) {
        if (seconds == maxBuckets * bucketSeconds) join()
        if (seconds == fps.size) fps = fps.copyOf(fps.size * 2)
        val slice = seconds / bucketSeconds
        fps[seconds++] = (s.fps ?: -1).coerceIn(-1, Short.MAX_VALUE.toInt()).toShort()
        slow[slice] = sum(slow[slice], s.slow ?: -1)
        compileMs[slice] = sum(compileMs[slice], s.compileMs ?: -1)
        concealed[slice] = sum(concealed[slice], s.concealed ?: -1)
        battery[slice] = maxOf(battery[slice], s.batteryDeciC ?: -1)
        thermal[slice] = maxOf(thermal[slice], s.thermal ?: -1)
        slowCompiling[slice] = sum(slowCompiling[slice], s.slowCompiling ?: -1)
    }

    /** The last slice may still be short. */
    fun snapshot(): SessionStrip {
        val slices = (seconds + bucketSeconds - 1) / bucketSeconds
        val median = ArrayList<Int>(slices)
        val low = ArrayList<Int>(slices)
        for (slice in 0 until slices) {
            val from = slice * bucketSeconds
            val sorted = fps.copyOfRange(from, minOf(from + bucketSeconds, seconds)).apply { sort() }
            val first = sorted.indexOfFirst { it >= 0 }
            low += if (first < 0) -1 else sorted[first].toInt()
            median += if (first < 0) -1 else sorted[first + (sorted.size - first - 1) / 2].toInt()
        }
        return SessionStrip(bucketSeconds = bucketSeconds, fps = median, low = low, slow = slow.take(slices),
            compileMs = compileMs.take(slices), concealed = concealed.take(slices), batteryDeciC = battery.take(slices),
            thermal = thermal.take(slices), slowCompiling = slowCompiling.take(slices))
    }

    private fun join() {
        for (list in listOf(slow, compileMs, concealed, slowCompiling)) join(list, ::sum)
        for (list in listOf(battery, thermal)) join(list, ::maxOf)
        bucketSeconds *= 2
    }

    private fun join(list: IntArray, with: (Int, Int) -> Int) {
        for (i in 0 until maxBuckets / 2) list[i] = with(list[2 * i], list[2 * i + 1])
        list.fill(-1, maxBuckets / 2)
    }

    /** -1 = not measured, on either side; held at the largest Int. */
    private fun sum(a: Int, b: Int): Int = when {
        a < 0 -> b
        b < 0 -> a
        else -> (a.toLong() + b).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
