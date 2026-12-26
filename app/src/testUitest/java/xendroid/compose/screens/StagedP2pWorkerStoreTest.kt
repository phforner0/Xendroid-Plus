package xendroid.compose.screens

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import xendroid.compose.core.StagedP2pWorkerStore
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionRun
import xendroid.compose.shots.ShotApp

/** The files of the staged room and of the one a game is in, as the two processes leave them. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = ShotApp::class)
class StagedP2pWorkerStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val joined = File(context.filesDir, "p2p_worker_joined.json")

    // Nobody answers there: leaving is best effort.
    private fun room(token: String) = StagedP2pWorkerStore.WorkerSession("http://127.0.0.1:1", "ABCD", "p", token, "10.0.0.2", isHost = false)

    private fun files() = StagedP2pWorkerStore.load(context)?.token to joined.isFile

    @After fun clear() {
        StagedP2pWorkerStore.clear(context)
        StagedP2pWorkerStore.clearJoined(context)
    }

    @Test fun theRoomOfALiveGameStaysAndOfADeadOneGoes() {
        assertTrue(StagedP2pWorkerStore.save(context, room("a")))
        assertTrue(StagedP2pWorkerStore.markJoined(context, room("a"), pid = 42))
        StagedP2pWorkerStore.leaveAfter(context, emptyList()) { it == 42 }
        assertEquals("the process on record is the game's", "a" to true, files())
        StagedP2pWorkerStore.leaveAfter(context, emptyList()) { false }
        assertEquals(null to false, files())
    }

    @Test fun aRoomStagedWhileTheGameDiedIsKept() {
        StagedP2pWorkerStore.save(context, room("a"))
        StagedP2pWorkerStore.markJoined(context, room("a"), pid = 42)
        // Written between the look at the files and the end of it, as the app does on another thread.
        StagedP2pWorkerStore.leaveAfter(context, emptyList()) { StagedP2pWorkerStore.save(context, room("b")); false }
        assertEquals("b" to false, files())
    }

    @Test fun aRoomEnteredByTheNextGameMeanwhileIsKept() {
        StagedP2pWorkerStore.markJoined(context, room("a"), pid = 42)
        StagedP2pWorkerStore.leaveAfter(context, emptyList()) { StagedP2pWorkerStore.markJoined(context, room("b"), pid = 43); false }
        assertEquals(null to true, files())
    }

    @Test fun aGameThatFellWhileOpeningTakesTheStagedRoomWithIt() {
        StagedP2pWorkerStore.save(context, room("a"))
        val at = StagedP2pWorkerStore.stagedAt(context)
        fun fell(startedAt: Long) = listOf(SessionRun(runId = "r", state = RunState.FAILED, launchSource = "library", gamePath = "/g.iso",
            buildVersion = "v", pid = 1, startedAt = startedAt, lastSeenAt = startedAt))
        StagedP2pWorkerStore.leaveAfter(context, fell(at - 1)) { false }
        assertEquals("staged after that game: for the next", "a" to false, files())
        StagedP2pWorkerStore.leaveAfter(context, fell(at + 1)) { false }
        assertEquals(null to false, files())
    }
}
