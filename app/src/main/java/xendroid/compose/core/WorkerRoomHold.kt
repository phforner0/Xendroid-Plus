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
 * Whether the staged room goes with the game now closing: the one it is in ([joined] is its token), or one staged
 * before it started. One made while it ran, for the game opened next, is not its to drop.
 */
fun stagedGoesWithGame(token: String, joined: String?, stagedAt: Long, startedAt: Long): Boolean =
    token == joined || stagedAt <= startedAt

/** The room to leave when another is staged over it: nobody will take it now, unless a game is in it ([joined]). */
fun <R> replacedRoom(staged: R?, next: R, joined: R?, tokenOf: (R) -> String): R? =
    staged?.takeIf { tokenOf(it) != tokenOf(next) && tokenOf(it) != joined?.let(tokenOf) }

/** A room a game's process entered, on record until it leaves by itself. */
data class JoinedRoom<R>(val session: R, val pid: Int)

/** The rooms to leave for games that died without doing it, and whether the staged file goes too. */
data class DeadGameRooms<R>(val leave: List<R>, val unstage: Boolean)

/**
 * The room of a game whose process is gone ([joined]), and the one staged at [stagedAt] when a run just found dead
 * started after it: that game fell before it entered. One staged while a game ran, and that it did not enter, waits
 * for the next game.
 */
fun <R> roomsOfDeadGames(
    joined: JoinedRoom<R>?,
    alive: (Int) -> Boolean,
    staged: R?,
    stagedAt: Long,
    dead: List<SessionRun>,
    tokenOf: (R) -> String,
    isFor: (R, String?) -> Boolean,
): DeadGameRooms<R> {
    val left = joined?.takeIf { !alive(it.pid) }?.session
    val same = staged != null && joined != null && tokenOf(staged) == tokenOf(joined.session)
    val fell = staged != null && !same && stagedAt > 0 && dead.any { stagedAt <= it.startedAt && isFor(staged, it.titleId) }
    return DeadGameRooms(listOfNotNull(left, staged.takeIf { fell }), unstage = fell || same && left != null)
}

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
