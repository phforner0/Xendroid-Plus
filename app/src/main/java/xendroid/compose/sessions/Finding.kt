package xendroid.compose.sessions

/** How sure a suggestion is, always shown as a word. Proven is only what the phone or the core reported. */
enum class Certainty { PROVEN, LIKELY, POSSIBLE, UNKNOWN }

/** One line of proof: the name of a string resource (the rules know no Android) and what fills it. */
data class Evidence(val text: String, val args: List<String> = emptyList())

/**
 * What a session shows: [evidence] for it, what weighs [against] it and the [values] that would be
 * written for the game (null: back to the global value). No values: it only explains.
 */
data class Finding(
    val rule: SessionAdvice.Rule,
    val certainty: Certainty,
    val evidence: List<Evidence>,
    val against: Evidence? = null,
    val values: Map<String, String?> = emptyMap(),
)
