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

    internal fun write(file: File, session: WorkerSession, pid: Int?): Boolean = runCatching {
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
     * asked may be gone); with no network it stays listed until its place is given to another or
     * the room expires, 5 minutes after its host was last seen.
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

    /** Unstages the room for something else to be played, and leaves it unless a game is in it: that one leaves by itself. */
    fun drop(context: Context) {
        val unclaimed = unclaimedIn(fileFor(context), fileFor(context, JOINED_FILE))
        clear(context)
        unclaimed?.let(::leave)
    }

    internal fun unclaimedIn(staged: File, joined: File): WorkerSession? =
        unclaimedRoom(read(staged)?.first, read(joined)?.first?.token) { it.token }

    /** The room of [token] is gone from the server: off the records, unless they hold another one by now. */
    @Synchronized
    fun forget(context: Context, token: String) {
        deleteIfOf(fileFor(context, JOINED_FILE), token)
        deleteIfOf(fileFor(context), token)
    }

    internal fun deleteIfOf(file: File, token: String) {
        if (read(file)?.first?.token == token) runCatching { file.delete() }
    }

    /** From the game's process [pid], as it enters the room; [clearJoined] as it leaves. */
    @Synchronized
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

    /** A signal read from the room and not settled yet; [answer] is the client's reply to it, once made. */
    private class PendingSignal(val seq: Long, val from: String, val sdp: String) {
        var attempts = 0

        /** Repeated as is when only its delivery failed: accepting again would start another ICE agent. */
        @Volatile
        var answer: String? = null
    }

    private val stateLock = Any()
    private val resetGeneration = java.util.concurrent.atomic.AtomicInteger(0)
    private val offeredPeerIds = HashSet<String>()

    /** Peers offered before a reset and not again yet: what they answer is for a session that is gone. */
    private val staleAnswerPeers = HashSet<String>()
    private val lastSeqFrom = HashMap<String, Long>()

    /** The newest unsettled signal of each peer, tried again at every step. */
    private val pending = HashMap<String, PendingSignal>()

    /**
     * Thread-safely follows a Reset P2P; any in-flight [stepOnce] from an earlier generation discards
     * its update. The cursor stays: signals already read belong to the sessions just destroyed, and
     * the ICE agent refuses a second remote description, so replaying them ruins the new session.
     * - Host: every peer gets a new offer; answers to the old ones are dropped.
     * - Client: waits for the host's next offer; one it had not answered yet is accepted anew.
     */
    fun resetTracking() {
        synchronized(stateLock) {
            resetGeneration.incrementAndGet()
            if (isHost) {
                staleAnswerPeers += offeredPeerIds
                offeredPeerIds.clear()
                pending.clear()
            } else {
                pending.values.forEach {
                    it.answer = null
                    it.attempts = 0
                }
            }
        }
    }

    /** Files [poll]'s signals and moves the cursor past them, whatever comes of each. Under [stateLock]. */
    private fun takeSignals(poll: P2pSignalingClient.PollResult): List<PendingSignal> {
        val kind = if (isHost) "answer" else "offer"
        val prefix = if (isHost) SystemLink.P2P_ANSWER_PREFIX else SystemLink.P2P_OFFER_PREFIX
        for (sig in poll.signals) {
            if (sig.seq <= (lastSeqFrom[sig.from] ?: -1L)) continue
            lastSeqFrom[sig.from] = sig.seq
            val sdp = sig.sdp.trim()
            if (!sig.kind.equals(kind, ignoreCase = true)) continue
            if (!sdp.startsWith(prefix) || !SystemLink.isValidP2pToken(sdp)) continue
            if (sig.from in staleAnswerPeers) continue
            pending[sig.from] = PendingSignal(sig.seq, sig.from, sdp)
        }
        sinceSeq = maxOf(sinceSeq, poll.seq)
        return pending.values.sortedBy { it.seq }
    }

    /** True when [signal] is settled: applied on the host, answered and delivered on the client. */
    private suspend fun handle(signal: PendingSignal, gen: Int): Boolean {
        if (isHost) return applyAnswer(signal.sdp)
        val answer = signal.answer ?: acceptOffer(signal.sdp)?.trim().orEmpty()
        if (!answer.startsWith(SystemLink.P2P_ANSWER_PREFIX) || !SystemLink.isValidP2pToken(answer)) return false
        val current = synchronized(stateLock) {
            (resetGeneration.get() == gen).also { if (it) signal.answer = answer }
        }
        return current && client.sendSignal(
            baseUrl = baseUrl,
            roomCode = room,
            token = token,
            to = signal.from,
            kind = "answer",
            sdp = answer,
        ).isSuccess
    }

    suspend fun stepOnce(): Result<StepSummary> {
        val (gen, startSeq) = synchronized(stateLock) {
            resetGeneration.get() to sinceSeq
        }
        val pollRes = client.poll(baseUrl, room, token, startSeq)
        val poll = pollRes.getOrElse { return Result.failure(it) }
        peers = poll.peers

        val signals = synchronized(stateLock) {
            if (resetGeneration.get() == gen) takeSignals(poll) else null
        } ?: return Result.success(
            StepSummary(
                seq = sinceSeq,
                peers = peers,
                offersSent = 0,
                answersSent = 0,
                answersApplied = 0,
            )
        )

        var offersSent = 0
        var settled = 0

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
                                staleAnswerPeers -= peer.peerId
                                true
                            } else {
                                false
                            }
                        }
                        if (recorded) offersSent++
                    }
                }
            }
        }

        // One that fails (e.g. the core still booting) waits for the next step without holding the others.
        for (signal in signals) {
            if (resetGeneration.get() != gen) break
            val done = handle(signal, gen)
            val recorded = synchronized(stateLock) {
                if (resetGeneration.get() == gen) {
                    signal.attempts++
                    if (done || signal.attempts >= MAX_SIGNAL_ATTEMPTS) pending.remove(signal.from)
                    true
                } else {
                    false
                }
            }
            if (done && recorded) settled++
        }

        return Result.success(
            StepSummary(
                seq = sinceSeq,
                peers = peers,
                offersSent = offersSent,
                answersSent = if (isHost) 0 else settled,
                answersApplied = if (isHost) settled else 0,
            )
        )
    }

    suspend fun leave(): Result<Unit> = client.leaveRoom(baseUrl, room, token)

    companion object {
        /** About a minute at the caller's 2.5 s pace: longer than a game takes to accept signals after it opens. */
        internal const val MAX_SIGNAL_ATTEMPTS = 24
    }
}
