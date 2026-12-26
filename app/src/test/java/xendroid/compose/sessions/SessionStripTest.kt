package xendroid.compose.sessions

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class SessionStripTest {
    private fun SessionStripRecorder.play(seconds: Int, fps: Int? = 30) = repeat(seconds) { second(StripSecond(fps = fps)) }

    @Test fun aSliceIsTheMedianTheWorstAndTheSums() {
        val recorder = SessionStripRecorder()
        assertTrue(recorder.snapshot().fps.isEmpty())
        listOf(30, 31, 29, 30, 5, 30, 60, 60).forEach { recorder.second(StripSecond(fps = it, slow = 2, compileMs = 50, concealed = 1)) }
        recorder.second(StripSecond(slow = 0, batteryDeciC = 391, thermal = 1))          // one paused second weighs on no FPS
        recorder.second(StripSecond(fps = 30, batteryDeciC = 388, thermal = 3))
        recorder.play(10, fps = null)
        recorder.second(StripSecond(fps = 40))                                           // the slice still open is there too
        val strip = recorder.snapshot()
        assertEquals(10, strip.bucketSeconds)
        assertEquals(listOf(30, -1, 40), strip.fps)
        assertEquals(listOf(5, -1, 40), strip.low)
        assertEquals(listOf(16, -1, -1), strip.slow)                                     // -1: not measured, never zero
        assertEquals(listOf(400, -1, -1), strip.compileMs)
        assertEquals(listOf(8, -1, -1), strip.concealed)
        assertEquals(listOf(391, -1, -1), strip.batteryDeciC)
        assertEquals(listOf(3, -1, -1), strip.thermal)
    }

    @Test fun aLongRunIsJoinedTwoByTwo() {
        val recorder = SessionStripRecorder()
        repeat(2_400) { recorder.second(StripSecond(fps = if (it % 20 < 11) 60 else 30, slow = 1, thermal = it / 600)) }
        assertEquals(240, recorder.snapshot().fps.size)                                  // 40 minutes at 10 s
        assertEquals(10, recorder.snapshot().bucketSeconds)
        recorder.play(1)
        val strip = recorder.snapshot()
        assertEquals(20, strip.bucketSeconds)
        assertEquals(121, strip.fps.size)
        assertEquals(60, strip.fps[0])                                                   // the median of the 20 seconds, not of two medians
        assertEquals(List(120) { 20 }, strip.slow.dropLast(1))
        assertEquals(listOf(0, 1, 1, 2), listOf(29, 30, 59, 60).map { strip.thermal[it] })
        recorder.play(2_400)
        assertEquals(40, recorder.snapshot().bucketSeconds)
    }

    @Test fun aDayOfPlayStaysSmall() {
        val recorder = SessionStripRecorder()
        repeat(86_400) { recorder.second(StripSecond(240, 10_000_000, 10_000_000, 10_000_000, 600, 6, 10_000_000)) }
        val strip = recorder.snapshot()
        assertTrue(strip.fps.size <= 240)
        assertEquals(strip, strip.checked())
        assertEquals(Int.MAX_VALUE, strip.slow[0])                                       // held, not wrapped around
        assertTrue(Json { encodeDefaults = true }.encodeToString(strip).length < SessionStrip.MAX_BYTES)
    }

    @Test fun shadersAreMarkedOnlyWhenAHitchFellInTheSameSecond() {
        val recorder = SessionStripRecorder()
        // Slice 0: pipelines in one second, a hitch in another. Slice 1: both in the same second.
        recorder.second(StripSecond(fps = 30, slow = 0, compileMs = 900, slowCompiling = 0))
        recorder.second(StripSecond(fps = 30, slow = 3, compileMs = 0, slowCompiling = 0))
        repeat(8) { recorder.second(StripSecond(fps = 30, slow = 0, compileMs = 0, slowCompiling = 0)) }
        recorder.second(StripSecond(fps = 30, slow = 2, compileMs = 900, slowCompiling = 2))
        val strip = recorder.snapshot().checked()!!
        assertEquals(listOf(0, 2), strip.slowCompiling)
        assertEquals(listOf(1), xendroid.compose.ui.advice.stripMarks(strip)[xendroid.compose.ui.advice.StripMark.SHADERS])
        // A strip from before the field: not measured, so no mark.
        val old = strip.copy(slowCompiling = emptyList()).checked()!!
        assertEquals(listOf(-1, -1), old.slowCompiling)
        assertNull(xendroid.compose.ui.advice.stripMarks(old)[xendroid.compose.ui.advice.StripMark.SHADERS])
        assertNull(strip.copy(slowCompiling = listOf(1)).checked())                     // slices that do not line up
    }

    @Test fun theSameSecondCountIsJoinedWithItsSlices() {
        val recorder = SessionStripRecorder(maxBuckets = 2)
        repeat(25) { recorder.second(StripSecond(fps = 30, slowCompiling = 1)) }
        assertEquals(listOf(20, 5), recorder.snapshot().slowCompiling)
    }
}
