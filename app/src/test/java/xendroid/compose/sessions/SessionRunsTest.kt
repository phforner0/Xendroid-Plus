package xendroid.compose.sessions

import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The platform's exit reason, from its code to what the facts of a session make of it. */
class SessionRunsTest {
    private fun kill(reasonCode: Int, status: Int, told: Boolean?): OutsideKill? {
        val (crashed, reason) = SessionRuns.classifyExitReason(reasonCode, status)
        return OutsideKill.of(if (crashed) RunState.FAILED else RunState.INTERRUPTED, reason, told)
    }

    @Test fun aMemoryKillIsNamed() {
        assertEquals(OutsideKill.MEMORY, kill(ApplicationExitInfo.REASON_LOW_MEMORY, 0, true))
        assertEquals(OutsideKill.UNTOLD, kill(ApplicationExitInfo.REASON_SIGNALED, 9, false))
        assertNull(kill(ApplicationExitInfo.REASON_SIGNALED, 9, true))
        assertNull(kill(ApplicationExitInfo.REASON_USER_REQUESTED, 0, false))
        assertNull(kill(ApplicationExitInfo.REASON_CRASH_NATIVE, 11, false))
    }

    /** Records already on the phone, the library and the reports carry these texts. */
    @Test fun theTextsStayAsTheyWere() {
        assertEquals(false to "killed by the system for memory", SessionRuns.classifyExitReason(ApplicationExitInfo.REASON_LOW_MEMORY, 0))
        assertEquals(false to "killed (signal 9)", SessionRuns.classifyExitReason(ApplicationExitInfo.REASON_SIGNALED, 9))
        assertEquals(true to "native crash", SessionRuns.classifyExitReason(ApplicationExitInfo.REASON_CRASH_NATIVE, 11))
    }
}
