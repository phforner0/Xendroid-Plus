package xendroid.compose.sessions

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** Who proposed a change. */
@Serializable
enum class Source { RULE, QUESTION, GUARD }

@Serializable
enum class State {
    /** The change is on record; the setting may not hold it yet. */
    APPLYING,
    /** The setting holds it, and a session that serves to compare is awaited. */
    WAITING,
    /** There is a verdict, and the player has not chosen yet. */
    READY,
    KEPT,
    /** Undoing was asked for; it may be incomplete. */
    UNDOING,
    UNDONE,
    /** Over without a choice: [HelpEntry.why]. */
    CLOSED;

    val final: Boolean get() = this == KEPT || this == UNDONE || this == CLOSED
}

@Serializable
enum class Verdict { BETTER, WORSE, SAME, INCONCLUSIVE, NOT_OPEN, CLOSED_ITSELF }

/** Why a test ended without an answer. */
@Serializable
enum class Why { SETTINGS, CHANGED_BY_HAND, DRIVER, APP, GAME, PACE, HEAT, TIME, AUTO_REVERTED, DEVICE }

/**
 * One setting's values before and after a change; null = the game has no value of its own.
 * [globalBefore]: what the game followed then without one; null = not known.
 */
@Serializable
data class Change(val before: String?, val wrote: String?, val globalBefore: String? = null)

/** What was already tried and did not serve: not offered again while the driver, the app and the game are the same. */
@Serializable
data class Tried(
    val rule: String,
    val wrote: String,
    val verdict: Verdict,
    val driverKey: String? = null,
    val build: String = "",
    val gameHash: String? = null,
    val at: Long = 0,
    /** The player undid it, whatever the verdict: that is an answer too. */
    val undone: Boolean = false,
)

/** All a comparison needs from a session, so the session itself may be gone. */
@Serializable
data class SessionDigest(
    val runId: String,
    val startedAt: Long,
    val build: String,
    val driverKey: String? = null,
    val driverLoader: String? = null,
    val driverLabel: String? = null,
    val gameHash: String? = null,
    val patchesKey: String? = null,
    /** Values the session ran with, of the settings a test may touch. */
    val tested: Map<String, String?> = emptyMap(),
    /** Every other setting away from its default, hashed; null = not recorded, never comparable. */
    val otherSettings: String? = null,
    val medianFps: Int? = null,
    val lowFps: Int? = null,
    val p99Ms: Int? = null,
    val sampledSeconds: Int = 0,
    /** Share (0..1) of the seconds at 33 FPS or less, and within 2 FPS of the median. */
    val shareUpTo33: Double? = null,
    val shareNearMedian: Double? = null,
    val slowPerMinute: Double? = null,
    val concealedPerThousand: Double? = null,
    val batteryStartC: Float? = null,
    val batteryMaxC: Float? = null,
    /** Minute of the first "severe" (or worse) heat warning; null = none. */
    val severeAtMinute: Int? = null,
    val generationShare: Double = 0.0,
    val fpsLimits: List<Int> = emptyList(),
    val displayHz: List<Int> = emptyList(),
    /** The game drew real frames (the boot guard confirmed it); null in records without it. */
    val opened: Boolean? = null,
    val endState: RunState = RunState.ENDED,
    val endReason: String? = null,
    /** [SessionRun.oneTime]. */
    val oneTime: Boolean = false,
    val inBackground: Boolean = false,
    /** Without pauses, when the session was measured. */
    val playedMs: Long = 0,
    /** Changed in the game's own menu during the session: it answers for no test. */
    val changedInGame: List<String> = emptyList(),
)

@Serializable
data class HelpEntry(
    val id: String,
    /** [SessionAdvice.Rule.id]. */
    val rule: String,
    val source: Source = Source.RULE,
    val change: Map<String, Change>,
    val state: State,
    val verdict: Verdict? = null,
    val why: List<Why> = emptyList(),
    val base: List<SessionDigest> = emptyList(),
    val result: SessionDigest? = null,
    /** Time played without closing by itself, over the sessions that served. */
    val cleanMs: Long = 0,
    /** Sessions since the change that did not serve to compare. */
    val ignored: Int = 0,
    /** When the last session the test looked at started: each has its say once. */
    val seenTo: Long = 0,
    /** The game opened with the change at least once: a later failure is not its first. */
    val openedWith: Boolean = false,
    /** When the player asked to go on testing; 0 = never. */
    val goneOnAt: Long = 0,
    val appliedAt: Long,
    val updatedAt: Long,
    /** Settings an undo left alone because the player had changed them. */
    val kept: List<String> = emptyList(),
    /** Settings an undo sends to the global value: the driver file they pointed at is gone. */
    val toGlobal: List<String> = emptyList(),
    /** False: applied with no test to follow, so it is kept at once. */
    val trial: Boolean = true,
) {
    /** Since when its sessions count. */
    val testedFrom: Long get() = maxOf(appliedAt, goneOnAt)

    /** What a session that ran with the change booted with for [key]; null = not known. */
    fun expected(key: String): String? = change[key]?.let { it.wrote ?: it.globalBefore }
}

/** A game's notebook: what self-help changed in it and what came of it. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GameHelp(
    @EncodeDefault val version: Int = VERSION,
    val titleId: String,
    /** Model and SoC, no serial number. */
    val device: String,
    val entries: List<HelpEntry> = emptyList(),
    val tried: List<Tried> = emptyList(),
    /** When the last boot guard rollback written down here happened. */
    val guardAt: Long = 0,
) {
    /** Written by a newer app: shown as far as it is understood, never changed. */
    val readOnly: Boolean get() = version > VERSION

    /** The change being tested; a game has one at a time. */
    val active: HelpEntry? get() = entries.lastOrNull { it.state == State.APPLYING || it.state == State.WAITING || it.state == State.READY }

    /** The same without file paths, for a report that leaves the phone. */
    fun withoutPaths(): GameHelp {
        fun hide(value: String?) = if (value.isNullOrEmpty()) value else SessionFacts.A_PATH
        return copy(
            entries = entries.map { e ->
                e.copy(change = e.change.mapValues { (key, c) ->
                    if (key == SessionAdvice.DRIVER) Change(hide(c.before), hide(c.wrote), hide(c.globalBefore)) else c
                })
            },
            tried = tried.map { it.copy(wrote = it.wrote.replace(A_DRIVER, "$1" + SessionFacts.A_PATH)) },
        )
    }

    companion object {
        const val VERSION = 1
        /** Up to the next "Section|name" of [Tried.wrote]: a path may have a ';' of its own. */
        private val A_DRIVER = Regex("(" + Regex.escape(SessionAdvice.DRIVER) + "=)(?!;[^;|]+\\|).+?(?=;[^;|]+\\||$)")
    }
}
