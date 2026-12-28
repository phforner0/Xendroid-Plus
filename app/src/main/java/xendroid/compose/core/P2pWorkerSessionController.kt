package xendroid.compose.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import xendroid.compose.sessions.SessionRun
import java.io.File

/**
 * Cross-process store (`:main` -> `:emu`) for an active Cloudflare Worker signaling room.
 */
object StagedP2pWorkerStore {
    private const val FILE_NAME = "p2p_worker_session.json"

    /** The room the game's process is in: only it writes this one, so a room staged meanwhile is never overwritten. */
    private const val JOINED_FILE = "p2p_worker_joined.json"

    data class WorkerSession(
        val baseUrl: String,
        val room: String,
        val peerId: String,
        val token: String,
        val virtualIp: String,
        val isHost: Boolean,
        /** The game an invite's room is for; empty for a room made in the hub, which goes to the game opened next. */
        val titleId: String = "",
    ) {
        /** A room staged for one game is not joined by another that happens to open next. */
        fun isFor(runningTitleId: String?): Boolean {
            val wanted = SystemLink.normalizeTitleId(titleId) ?: return true
            val running = SystemLink.normalizeTitleId(runningTitleId) ?: return true
            return wanted == running
        }
    }

    private fun fileFor(context: Context, name: String = FILE_NAME): File =
        File(context.applicationContext.filesDir, name)

    private val leaving = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** False when the session is not on disk: the game would open outside the room. */
    fun save(context: Context, session: WorkerSession): Boolean {
        val replaced = replacedRoom(load(context), session, read(fileFor(context, JOINED_FILE))?.first) { it.token }
        return write(fileFor(context), session, null).also { saved -> if (saved) replaced?.let(::leave) }
    }

    private fun write(file: File, session: WorkerSession, pid: Int?): Boolean = runCatching {
        val json = buildJsonObject {
            put("base_url", session.baseUrl.trim())
            put("room", SystemLink.normalizeRoomCode(session.room))
            put("peer_id", session.peerId)
            put("token", session.token)
            put("virtual_ip", session.virtualIp)
            put("is_host", session.isHost)
            put("title_id", session.titleId)
            pid?.let { put("pid", it) }
        }.toString()
        replaceFileText(file, json)
    }.getOrDefault(false)

    /**
     * Takes this device off the room's list. Best effort and off the caller's scope (the screen that
     * asked may be gone); with no network it stays listed until the room itself expires, which the
     * others' polls keep putting off.
     */
    fun leave(session: WorkerSession) {
        leaving.launch { P2pSignalingClient().leaveRoom(session.baseUrl, session.room, session.token) }
    }

    fun load(context: Context): WorkerSession? = read(fileFor(context))?.first

    /** The session in [file] and the process it says is in the room (0 when it says none). */
    private fun read(file: File): Pair<WorkerSession, Int>? = runCatching {
        if (!file.exists()) return null
        val obj = Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
        val baseUrl = obj.jStr("base_url")
        val room = SystemLink.normalizeRoomCode(obj.jStr("room"))
        val peerId = obj.jStr("peer_id")
        val token = obj.jStr("token")
        if (baseUrl.isBlank() || room.length < 4 || peerId.isBlank() || token.isBlank()) {
            return null
        }
        WorkerSession(
            baseUrl = baseUrl,
            room = room,
            peerId = peerId,
            token = token,
            virtualIp = obj.jStr("virtual_ip"),
            isHost = obj.jBool("is_host", false),
            titleId = obj.jStr("title_id"),
        ) to (obj["pid"]?.jsonPrimitive?.intOrNull ?: 0)
    }.getOrNull()

    fun clear(context: Context) {
        runCatching { fileFor(context).delete() }
    }

    /** From the game's process [pid], as it enters the room; [clearJoined] as it leaves. */
    fun markJoined(context: Context, session: WorkerSession, pid: Int): Boolean =
        write(fileFor(context, JOINED_FILE), session, pid)

    fun clearJoined(context: Context) {
        runCatching { fileFor(context, JOINED_FILE).delete() }
    }

    /** A game that crashed or was killed could not leave its room: done from the app or the next game, with the runs just found [dead]. */
    fun leaveAfter(context: Context, dead: List<SessionRun>, alive: (Int) -> Boolean) {
        fun joinedNow() = read(fileFor(context, JOINED_FILE))?.let { (session, pid) -> JoinedRoom(session, pid) }
        val joined = joinedNow()
        // Its time after it: a room staged between the two only looks newer, and is kept.
        val staged = load(context)
        val rooms = roomsOfDeadGames(joined, alive, staged, stagedAt(context), dead, { it.token }, WorkerSession::isFor)
        // What was written meanwhile is another room's.
        if (joined != null && joined.session in rooms.leave && joinedNow() == joined) clearJoined(context)
        if (rooms.unstage && load(context) == staged) clear(context)
        rooms.leave.forEach(::leave)
    }

    /** When the staged room was written, 0 with none. */
    fun stagedAt(context: Context): Long = fileFor(context).lastModified()
}

/**
 * Pure JVM-testable coordinator that automates end-to-end ICE offer/answer exchange over
 * the Cloudflare Worker signaling room:
 * - Host discovers new room peers, calls [createOffer], and sends `offer` signals to each.
 * - Client receives `offer`, calls [acceptOffer], and sends `answer` back to `sig.from`.
 * - Host receives `answer` and calls [applyAnswer].
 */
class P2pWorkerCoordinator(
    private val client: P2pSignalingClient,
    private val baseUrl: String,
    private val room: String,
    private val myPeerId: String,
    private val token: String,
    val isHost: Boolean,
    private val createOffer: suspend () -> String?,
    private val acceptOffer: suspend (String) -> String?,
    private val applyAnswer: suspend (String) -> Boolean,
) {
    data class StepSummary(
        val seq: Long,
        val peers: List<P2pSignalingClient.PeerSummary>,
        val offersSent: Int,
        val answersSent: Int,
        val answersApplied: Int,
    )

    @Volatile
    var sinceSeq: Long = 0L
        private set
    @Volatile
    var peers: List<P2pSignalingClient.PeerSummary> = emptyList()
        private set

    private val stateLock = Any()
    private val resetGeneration = java.util.concurrent.atomic.AtomicInteger(0)
    private val offeredPeerIds = HashSet<String>()
    private val acceptedOfferKeys = HashSet<String>()
    private val appliedAnswerKeys = HashSet<String>()

    /**
     * Thread-safely resets local dedup/cursor state (e.g. after Reset P2P) so signals are
     * re-exchanged. Any in-flight [stepOnce] from an earlier generation discards its stale update.
     */
    fun resetTracking() {
        synchronized(stateLock) {
            resetGeneration.incrementAndGet()
            sinceSeq = 0L
            offeredPeerIds.clear()
            acceptedOfferKeys.clear()
            appliedAnswerKeys.clear()
        }
    }

    suspend fun stepOnce(): Result<StepSummary> {
        val (gen, startSeq) = synchronized(stateLock) {
            resetGeneration.get() to sinceSeq
        }
        val pollRes = client.poll(baseUrl, room, token, startSeq)
        val poll = pollRes.getOrElse { return Result.failure(it) }
        peers = poll.peers

        if (resetGeneration.get() != gen) {
            return Result.success(
                StepSummary(
                    seq = sinceSeq,
                    peers = peers,
                    offersSent = 0,
                    answersSent = 0,
                    answersApplied = 0,
                )
            )
        }

        var offersSent = 0
        var answersSent = 0
        var answersApplied = 0
        var allSignalsHandled = true
        var maxHandledSeq = startSeq

        if (isHost) {
            for (peer in poll.peers) {
                if (resetGeneration.get() != gen) break
                if (peer.peerId.isBlank() || peer.peerId == myPeerId) continue
                val alreadyOffered = synchronized(stateLock) {
                    resetGeneration.get() != gen || peer.peerId in offeredPeerIds
                }
                if (alreadyOffered) continue
                val offer = createOffer()?.trim().orEmpty()
                if (resetGeneration.get() != gen) break
                if (offer.startsWith(SystemLink.P2P_OFFER_PREFIX) && SystemLink.isValidP2pToken(offer)) {
                    val sent = client.sendSignal(
                        baseUrl = baseUrl,
                        roomCode = room,
                        token = token,
                        to = peer.peerId,
                        kind = "offer",
                        sdp = offer,
                    )
                    if (sent.isSuccess) {
                        val recorded = synchronized(stateLock) {
                            if (resetGeneration.get() == gen) {
                                offeredPeerIds += peer.peerId
                                true
                            } else {
                                false
                            }
                        }
                        if (recorded) offersSent++
                    }
                }
            }
            for (sig in poll.signals) {
                if (resetGeneration.get() != gen) break
                if (!sig.kind.equals("answer", ignoreCase = true)) {
                    maxHandledSeq = maxOf(maxHandledSeq, sig.seq)
                    continue
                }
                val key = "${sig.seq}:${sig.from}"
                val alreadyApplied = synchronized(stateLock) {
                    resetGeneration.get() == gen && key in appliedAnswerKeys
                }
                if (alreadyApplied) {
                    maxHandledSeq = maxOf(maxHandledSeq, sig.seq)
                    continue
                }
                val sdp = sig.sdp.trim()
                if (sdp.startsWith(SystemLink.P2P_ANSWER_PREFIX) && SystemLink.isValidP2pToken(sdp)) {
                    if (applyAnswer(sdp)) {
                        val recorded = synchronized(stateLock) {
                            if (resetGeneration.get() == gen) {
                                appliedAnswerKeys += key
                                true
                            } else {
                                false
                            }
                        }
                        if (!recorded) break
                        answersApplied++
                        maxHandledSeq = maxOf(maxHandledSeq, sig.seq)
                    } else {
                        // Do not advance sinceSeq past an answer that failed to apply
                        // (e.g. during boot race); retry on the next poll.
                        allSignalsHandled = false
                        break
                    }
                } else {
                    maxHandledSeq = maxOf(maxHandledSeq, sig.seq)
                }
            }
        } else {
            for (sig in poll.signals) {
                if (resetGeneration.get() != gen) break
                if (!sig.kind.equals("offer", ignoreCase = true)) {
                    maxHandledSeq = maxOf(maxHandledSeq, sig.seq)
                    continue
                }
                val key = "${sig.seq}:${sig.from}"
                val alreadyAccepted = synchronized(stateLock) {
                    resetGeneration.get() == gen && key in acceptedOfferKeys
                }
                if (alreadyAccepted) {
                    maxHandledSeq = maxOf(maxHandledSeq, sig.seq)
                    continue
                }
                val sdp = sig.sdp.trim()
                if (sdp.startsWith(SystemLink.P2P_OFFER_PREFIX) && SystemLink.isValidP2pToken(sdp)) {
                    val answer = acceptOffer(sdp)?.trim().orEmpty()
                    if (resetGeneration.get() != gen) break
                    if (answer.startsWith(SystemLink.P2P_ANSWER_PREFIX) && SystemLink.isValidP2pToken(answer)) {
                        val sent = client.sendSignal(
                            baseUrl = baseUrl,
                            roomCode = room,
                            token = token,
                            to = sig.from,
                            kind = "answer",
                            sdp = answer,
                        )
                        if (sent.isSuccess) {
                            val recorded = synchronized(stateLock) {
                                if (resetGeneration.get() == gen) {
                                    acceptedOfferKeys += key
                                    true
                                } else {
                                    false
                                }
                            }
                            if (!recorded) break
                            answersSent++
                            maxHandledSeq = maxOf(maxHandledSeq, sig.seq)
                        } else {
                            // Keep sinceSeq behind this offer so answer delivery retries next tick.
                            allSignalsHandled = false
                            break
                        }
                    } else {
                        allSignalsHandled = false
                        break
                    }
                } else {
                    maxHandledSeq = maxOf(maxHandledSeq, sig.seq)
                }
            }
        }

        // Only advance sinceSeq if no concurrent resetTracking() invalidated this generation.
        val finalSeq = synchronized(stateLock) {
            if (resetGeneration.get() == gen) {
                sinceSeq = if (allSignalsHandled) maxOf(sinceSeq, poll.seq) else maxHandledSeq
            }
            sinceSeq
        }

        return Result.success(
            StepSummary(
                seq = finalSeq,
                peers = peers,
                offersSent = offersSent,
                answersSent = answersSent,
                answersApplied = answersApplied,
            )
        )
    }

    suspend fun leave(): Result<Unit> = client.leaveRoom(baseUrl, room, token)
}
