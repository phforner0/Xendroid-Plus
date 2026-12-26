package xendroid.compose.core

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import xendroid.compose.sessions.SessionRun
import java.io.File

/** Writes [text] over [target] through a temporary file; false when it is not on disk. */
internal fun replaceFileText(target: File, text: String): Boolean {
    val tmp = File(target.parentFile, "${target.name}.tmp")
    return runCatching {
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
    }.onFailure { tmp.delete() }.isSuccess
}

/** [staged] when the host's loop never took it over ([joined] is its token): whoever drops the file must leave it too. */
fun <R> unclaimedRoom(staged: R?, joined: String?, tokenOf: (R) -> String): R? = staged?.takeIf { tokenOf(it) != joined }

/**
 * Whether a room staged at [stagedAt] belonged to a game that died without leaving it, among the runs just found
 * dead: one staged after the last sign of the game waits for the next one.
 */
fun roomOfDeadGame(stagedAt: Long, isFor: (String?) -> Boolean, dead: List<SessionRun>): Boolean =
    stagedAt > 0 && dead.any { stagedAt <= it.lastSeenAt && isFor(it.titleId) }

/** The session to leave for the room a screen knows by [token]: the staged one, which has the server it was joined on. */
fun <R> sessionToLeave(staged: R?, token: String, tokenOf: (R) -> String, fallback: () -> R?): R? =
    staged?.takeIf { tokenOf(it) == token } ?: fallback()

/**
 * Runs [exits] side by side on a thread of their own, for [timeoutMs] at most (a blocking call may
 * outlast it): a process about to be killed joins it with its own deadline. Null with nothing to leave.
 */
fun leaveOnThread(exits: List<suspend () -> Unit>, timeoutMs: Long): Thread? {
    if (exits.isEmpty()) return null
    return Thread {
        runCatching {
            runBlocking {
                withTimeoutOrNull(timeoutMs) { exits.forEach { launch { runCatching { it() } } } }
            }
        }
    }.apply {
        isDaemon = true
        start()
    }
}

enum class RoomEntry { STAGED, JOIN_FAILED, NOT_SAVED }

/**
 * The Worker room of one invite or hub request, from the join until a game takes it. [discard] unstages and leaves
 * it, so a launch that fails or is cancelled does not stay listed in the room.
 */
class WorkerRoomHold<R : Any>(
    private val unstage: suspend () -> Unit,
    private val leave: (R) -> Unit,
) {
    private var joined: R? = null

    /** Set before the file is written: a cancelled save still ends. */
    private var staged = false

    suspend fun enter(join: suspend () -> R?, save: suspend (R) -> Boolean): RoomEntry {
        // A cancelled sheet must not lose the answer: without it the room cannot be left.
        withContext(NonCancellable) { joined = join() }
        val room = joined ?: return RoomEntry.JOIN_FAILED
        currentCoroutineContext().ensureActive()
        staged = true
        return if (save(room)) RoomEntry.STAGED else RoomEntry.NOT_SAVED
    }

    /** [enter] for a screen that may close meanwhile: a room that did not end staged is left, cancelled or not. */
    suspend fun enterOrDiscard(join: suspend () -> R?, save: suspend (R) -> Boolean): RoomEntry {
        var entry: RoomEntry? = null
        try {
            return enter(join, save).also { entry = it }
        } finally {
            if (entry != RoomEntry.STAGED) withContext(NonCancellable) { discard() }
        }
    }

    suspend fun discard() {
        if (staged) unstage()
        staged = false
        joined?.let(leave)
        joined = null
    }
}
