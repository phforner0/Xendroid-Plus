package xendroid.compose.core

import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionRun

class WorkerRoomHoldTest {
    @get:Rule val folder = TemporaryFolder()

    private val done = mutableListOf<String>()
    private fun hold() = WorkerRoomHold<String>(unstage = { done += "unstage" }, leave = { done += "leave $it" })
    private val save: suspend (String) -> Boolean = { done += "save $it"; true }

    @Test fun aRoomThatIsNotTakenIsUnstagedAndLeftOnce() = runBlocking {
        val hold = hold()
        assertEquals(RoomEntry.STAGED, hold.enter({ "p1" }, save))
        hold.discard()
        hold.discard()
        assertEquals(listOf("save p1", "unstage", "leave p1"), done)
    }

    @Test fun aFailedJoinHasNothingToGiveBack() = runBlocking {
        val hold = hold()
        assertEquals(RoomEntry.JOIN_FAILED, hold.enter({ null }, save))
        hold.discard()
        assertEquals(emptyList<String>(), done)
    }

    @Test fun aRoomThatCannotBeSavedIsReportedAndLeft() = runBlocking {
        val hold = hold()
        assertEquals(RoomEntry.NOT_SAVED, hold.enter({ "p1" }) { false })
        hold.discard()
        assertEquals(listOf("unstage", "leave p1"), done)
    }

    /** The sheet closes while the server is still answering: the peer is listed there all the same. */
    @Test fun aJoinAnsweredAfterTheCancelIsStillLeft() = runBlocking {
        val hold = hold()
        val answer = CompletableDeferred<String>()
        var thrown: Throwable? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                hold.enter({ answer.await() }, save)
            } catch (e: CancellationException) {
                thrown = e
                throw e
            } finally {
                hold.discard()
            }
        }
        job.cancel()
        answer.complete("p1")
        job.cancelAndJoin()
        assertTrue(thrown is CancellationException)
        // Nothing staged for a sheet that is gone.
        assertEquals(listOf("leave p1"), done)
    }

    @Test fun aSaveCutShortStillEndsUnstaged() = runBlocking {
        val hold = hold()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                hold.enter({ "p1" }) { delay(60_000); true }
            } finally {
                hold.discard()
            }
        }
        job.cancelAndJoin()
        assertEquals(listOf("unstage", "leave p1"), done)
    }

    @Test fun aScreenKeepsAStagedRoomAndLeavesOneItCouldNotSave() = runBlocking {
        assertEquals(RoomEntry.STAGED, hold().enterOrDiscard({ "p1" }, save))
        assertEquals(listOf("save p1"), done)
        assertEquals(RoomEntry.NOT_SAVED, hold().enterOrDiscard({ "p2" }) { false })
        assertEquals(listOf("save p1", "unstage", "leave p2"), done)
        assertEquals(RoomEntry.JOIN_FAILED, hold().enterOrDiscard({ null }, save))
        assertEquals(3, done.size)
    }

    /** The hub closes while the server is still answering: nothing is left listed, nothing is staged. */
    @Test fun aScreenGoneBeforeTheAnswerLeavesTheRoom() = runBlocking {
        val answer = CompletableDeferred<String>()
        var after = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            hold().enterOrDiscard({ answer.await() }, save)
            after = true
        }
        job.cancel()
        answer.complete("p1")
        job.join()
        assertFalse(after)
        assertEquals(listOf("leave p1"), done)
    }

    @Test fun aScreenGoneWhileSavingUnstagesAndLeaves() = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            hold().enterOrDiscard({ "p1" }) { delay(60_000); true }
        }
        job.cancelAndJoin()
        assertEquals(listOf("unstage", "leave p1"), done)
    }

    @Test fun onlyARoomNothingTookOverIsUnclaimed() {
        assertEquals("t1", unclaimedRoom("t1", null) { it })
        assertEquals("t1", unclaimedRoom("t1", "t0") { it })
        assertEquals(null, unclaimedRoom("t1", "t1") { it })
        assertEquals(null, unclaimedRoom<String>(null, "t1") { it })
    }

    @Test fun theRoomLeftIsTheOneOnDiskWhenItIsTheOneOnScreen() {
        val token: (Pair<String, String>) -> String = { it.first }
        // The server it was joined on, not the one the setting says now.
        assertEquals("t1" to "old", sessionToLeave("t1" to "old", "t1", token) { "t1" to "new" })
        assertEquals("t1" to "new", sessionToLeave("t2" to "old", "t1", token) { "t1" to "new" })
        assertEquals("t1" to "new", sessionToLeave(null, "t1", token) { "t1" to "new" })
        assertEquals(null, sessionToLeave(null, "t1", token) { null })
    }

    @Test fun theLastExitsRunTogetherOnTheirOwnThread() {
        val left = java.util.Collections.synchronizedList(mutableListOf<String>())
        val second = CompletableDeferred<Unit>()
        val caller = Thread.currentThread()
        var other = false
        val thread = leaveOnThread(listOf(
            // Ends only if the second one is not queued behind it.
            { second.await(); other = Thread.currentThread() != caller; left += "room a" },
            { second.complete(Unit); left += "room b" },
            { error("no network") },
        ), 10_000L)!!
        thread.join(5_000L)
        assertFalse(thread.isAlive)
        assertEquals(setOf("room a", "room b"), left.toSet())
        assertTrue(other)
        assertEquals(null, leaveOnThread(emptyList(), 10_000L))
    }

    @Test fun anExitThatNeverAnswersIsGivenUpOn() {
        val thread = leaveOnThread(listOf({ delay(60_000) }), 100L)!!
        thread.join(5_000L)
        assertFalse(thread.isAlive)
    }

    private fun room(token: String, titleId: String = "") =
        StagedP2pWorkerStore.WorkerSession("https://h", "ABCD", "p", token, "", false, titleId)
    private fun dead(startedAt: Long, titleId: String?) = SessionRun(runId = "r", state = RunState.FAILED, launchSource = "library",
        gamePath = "/g.iso", buildVersion = "v", pid = 1, startedAt = startedAt, titleId = titleId, lastSeenAt = startedAt + 60_000)
    private fun after(joined: StagedP2pWorkerStore.WorkerSession?, staged: StagedP2pWorkerStore.WorkerSession?, stagedAt: Long, vararg runs: SessionRun) =
        roomsOfDeadGames(joined?.let { JoinedRoom(it, 1) }, { it == 2 }, staged, stagedAt, runs.toList(), { it.token }, StagedP2pWorkerStore.WorkerSession::isFor)
            .let { it.leave.map { room -> room.token } to it.unstage }

    @Test fun aGameThatFellWhileOpeningLeavesTheRoomStagedForIt() {
        val staged = room("a", "4D5307F1")
        assertEquals("before it said what it was", listOf("a") to true, after(null, staged, 900, dead(1_000, null)))
        assertEquals(listOf("a") to true, after(null, staged, 900, dead(1_000, "4D5307F1")))
        assertEquals("the room of another game", emptyList<String>() to false, after(null, staged, 900, dead(1_000, "454109BA")))
        assertEquals("no game died", emptyList<String>() to false, after(null, staged, 900))
        assertEquals("nothing staged", emptyList<String>() to false, after(null, null, 0, dead(1_000, null)))
    }

    @Test fun aGameThatDiedInItsRoomLeavesIt() {
        // An invite taken with the game open: staged long after its start.
        assertEquals(listOf("a") to true, after(room("a"), room("a"), 50_000, dead(1_000, "4D5307F1")))
        // Its run was closed already, by the game opened next.
        assertEquals(listOf("a") to true, after(room("a"), room("a"), 50_000))
    }

    @Test fun aRoomMadeWhileAGameRanIsKeptForTheNextOne() {
        assertEquals(emptyList<String>() to false, after(null, room("b"), 50_000, dead(1_000, "4D5307F1")))
        assertEquals("the game was in another one", listOf("a") to false, after(room("a"), room("b"), 50_000, dead(1_000, "4D5307F1")))
    }

    @Test fun aRoomStagedOverAnotherLeavesTheOneNobodyTook() {
        assertEquals("a", replacedRoom("a", "b", null) { it })
        assertEquals("a", replacedRoom("a", "b", "c") { it })
        assertEquals("a game is in it, and leaves it itself", null, replacedRoom("a", "b", "a") { it })
        assertEquals("the same, saved again", null, replacedRoom("a", "a", null) { it })
        assertEquals(null, replacedRoom<String>(null, "b", null) { it })
    }

    private fun session(token: String) =
        StagedP2pWorkerStore.WorkerSession("https://sig.example", "AB12CD", "p-$token", token, "10.251.0.2", isHost = false)

    @Test fun aRoomIsUnstagedForSomethingElseWithoutTakingTheGameOut() {
        val staged = File(folder.root, "staged.json")
        val joined = File(folder.root, "joined.json")
        assertEquals(null, StagedP2pWorkerStore.unclaimedIn(staged, joined))
        assertTrue(StagedP2pWorkerStore.write(staged, session("a"), null))
        assertEquals("nobody took it", session("a"), StagedP2pWorkerStore.unclaimedIn(staged, joined))
        assertTrue(StagedP2pWorkerStore.write(joined, session("a"), 7))
        assertEquals("a game is in it", null, StagedP2pWorkerStore.unclaimedIn(staged, joined))
        assertTrue(StagedP2pWorkerStore.write(joined, session("b"), 7))
        assertEquals("the game is in another", session("a"), StagedP2pWorkerStore.unclaimedIn(staged, joined))
    }

    @Test fun aLateAnswerAboutAnOldRoomKeepsTheRecordOfTheNewOne() {
        val joined = File(folder.root, "joined.json")
        assertTrue(StagedP2pWorkerStore.write(joined, session("new"), 7))
        StagedP2pWorkerStore.deleteIfOf(joined, "old")
        assertTrue(joined.exists())
        StagedP2pWorkerStore.deleteIfOf(joined, "new")
        assertFalse(joined.exists())
    }

    @Test fun aGameThatClosesDropsOnlyItsRoom() {
        assertTrue("staged for it", stagedGoesWithGame("a", null, 900, 1_000))
        assertTrue("an invite it entered while open", stagedGoesWithGame("a", "a", 50_000, 1_000))
        assertFalse("made for the game opened next", stagedGoesWithGame("b", null, 50_000, 1_000))
        assertFalse("made while it was in another", stagedGoesWithGame("b", "a", 50_000, 1_000))
    }

    @Test fun aGameStillRunningKeepsItsRoom() {
        val kept = roomsOfDeadGames(JoinedRoom("a", 2), { it == 2 }, "a", 900, listOf(dead(1_000, null)), { it }, { _, _ -> true })
        assertEquals(DeadGameRooms<String>(emptyList(), unstage = false), kept)
    }

    @Test fun aFileIsWrittenAndReplaced() {
        val target = File(folder.root, "room.json")
        assertTrue(replaceFileText(target, "one"))
        assertTrue(replaceFileText(target, "two"))
        assertEquals("two", target.readText())
        assertEquals(listOf("room.json"), folder.root.list().orEmpty().toList())
    }

    @Test fun aFileThatCannotBeWrittenIsSaidSo() {
        assertFalse(replaceFileText(File(folder.root, "gone/room.json"), "x"))
        // Something else in its place: the rename and the plain write both fail, and no temporary stays.
        val taken = folder.newFolder("room.json")
        File(taken, "inside").writeText("x")
        assertFalse(replaceFileText(taken, "x"))
        assertFalse(File(folder.root, "room.json.tmp").exists())
    }
}
