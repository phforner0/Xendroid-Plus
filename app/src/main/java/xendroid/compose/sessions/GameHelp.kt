package xendroid.compose.sessions

import kotlinx.serialization.Serializable

/** Who proposed a change. */
@Serializable
enum class Source { RULE, QUESTION, GUARD }

@Serializable
enum class State { APPLYING, WAITING, READY, KEPT, UNDOING, UNDONE, CLOSED }

@Serializable
enum class Verdict { BETTER, WORSE, SAME, INCONCLUSIVE, NOT_OPEN, CLOSED_ITSELF }

/** Why a test ended without an answer. */
@Serializable
enum class Why { SETTINGS, CHANGED_BY_HAND, DRIVER, APP, GAME, PACE, HEAT, TIME, AUTO_REVERTED, DEVICE }

/** One setting's values before and after a change; null = the game has no value of its own. */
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
    val inBackground: Boolean = false,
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
    val appliedAt: Long,
    val updatedAt: Long,
    /** Settings an undo left alone because the player had changed them. */
    val kept: List<String> = emptyList(),
)

/** A game's notebook: what self-help changed in it and what came of it. */
@Serializable
data class GameHelp(
    val version: Int = 1,
    val titleId: String,
    /** Model and SoC, no serial number. */
    val device: String,
    val entries: List<HelpEntry> = emptyList(),
    val tried: List<Tried> = emptyList(),
)
