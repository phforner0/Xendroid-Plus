package xendroid.compose.sessions

/** What moves a test on. Undoing is not here: it writes settings ([GameHelpStore.undo]). */
sealed interface TrialEvent {
    /** A finished session of the game. [didNotOpen]: [SessionAdvice.didNotOpen]. [byDriver]: [SessionAdvice.driverMayAnswer]. */
    class Session(val digest: SessionDigest, val didNotOpen: Boolean = false, val closedFromOutside: Boolean = false, val byDriver: Boolean = false) : TrialEvent
    /** The app came back, with nothing new played. */
    object Look : TrialEvent
    object Keep : TrialEvent
    object GoOn : TrialEvent
}

/** The states of a test, as one pure function: the notebook writes what it returns. */
object HelpTrial {
    /** After this many sessions that do not compare, or this long, it ends without an answer. */
    const val MAX_IGNORED = 5
    const val MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000

    fun next(entry: HelpEntry, event: TrialEvent, now: Long): HelpEntry = when (event) {
        is TrialEvent.Session -> if (entry.state == State.WAITING) played(entry, event, now) else entry
        TrialEvent.Look -> if (entry.state == State.WAITING && now - entry.testedFrom >= MAX_AGE_MS) entry.ready(now, Verdict.INCONCLUSIVE, Why.TIME) else entry
        TrialEvent.Keep -> if (entry.state == State.READY) entry.copy(state = State.KEPT, updatedAt = now) else entry
        // Counted from here on: what was played until now had its say.
        TrialEvent.GoOn -> if (entry.state != State.READY) entry
            else entry.copy(state = State.WAITING, verdict = null, why = emptyList(), result = null, ignored = 0,
                // Time without closing that was only too short still counts.
                cleanMs = if (entry.why == listOf(Why.TIME)) entry.cleanMs else 0, goneOnAt = now, updatedAt = now)
    }

    private fun played(entry: HelpEntry, event: TrialEvent.Session, now: Long): HelpEntry {
        val d = event.digest
        // Started before the change, or looked at already.
        if (d.startedAt < entry.testedFrom || d.startedAt <= entry.seenTo) return entry
        val seen = entry.copy(seenTo = d.startedAt, updatedAt = now,
            openedWith = entry.openedWith || d.opened == true && !d.oneTime && SessionCompare.ranWith(entry, d) == true)
        val base = entry.base.firstOrNull() ?: return seen.ready(now, Verdict.INCONCLUSIVE, Why.SETTINGS)
        val ran = SessionCompare.ranWith(entry, d)
        // With options for one time it did not run as the game is set, whatever came of it.
        if (ran == false || d.oneTime) return seen.skipped(now)
        val closing = SessionCompare.aboutClosing(entry.rule)
        // What else changed may have been what stopped it.
        val reset = entry.rule == SessionAdvice.Rule.RESET_GAME.id
        val known = SessionCompare.knownDifferences(base, d, entry) - (if (reset) setOf(Why.SETTINGS) else emptySet())
        fun answer(verdict: Verdict) = if (known.isEmpty()) seen.ready(now, verdict, result = d) else seen.ready(now, Verdict.INCONCLUSIVE, *known.toTypedArray(), result = d)
        // A game that did not open before the change either has no news of it.
        if (event.didNotOpen) return answer(if (closing && !reset && base.opened == false) Verdict.SAME else Verdict.NOT_OPEN)
        // Without its settings on record, not even a crash can be laid at the change's door.
        if (ran == null) return seen.skipped(now)
        // On its way out, or behind another app, it did not close on the player.
        val closedItself = d.endState == RunState.FAILED && d.opened != false && !d.inBackground
        // The game that did not open opens now, whatever came of it later.
        if (reset) {
            return SessionCompare.judge(entry, d)?.let(::answer) ?: seen.skipped(now)
        }
        // The memory test is about being closed from outside: a crash is news.
        val memory = entry.rule == SessionAdvice.Rule.MEMORY.id
        if (closing && (closedItself && !memory || event.closedFromOutside)) {
            // It fell the same way before the change: that is no news of it, and no help either. Another way is another problem.
            val again = if (memory) event.closedFromOutside else closedItself && event.byDriver
            // What it lasted until then is not time without closing.
            return if (again) answer(Verdict.SAME) else seen.copy(cleanMs = 0).skipped(now)
        }
        if (closedItself && (memory || entry.base.none { it.endState == RunState.FAILED })) return answer(Verdict.CLOSED_ITSELF)
        // Many short starts are not one session that did not close.
        val short = if (closing) d.playedMs < SessionCompare.MIN_SECONDS * 1000L else !SessionCompare.longEnough(d)
        // Killed on the screen by nobody knows what: not proof that it stays open.
        val left = d.endState == RunState.ENDED || d.endState == RunState.INTERRUPTED && d.inBackground
        if (short || closing && (d.opened == false || !left)) return seen.skipped(now)
        val different = SessionCompare.mismatches(base, d, entry)
        val lasting = different - setOf(Why.PACE, Why.HEAT)
        if (lasting.isNotEmpty()) return seen.ready(now, Verdict.INCONCLUSIVE, *lasting.toTypedArray(), result = d)
        if (different.isNotEmpty()) return seen.skipped(now)
        if (!closing) return SessionCompare.judge(entry, d)?.let { seen.ready(now, it, result = d) } ?: seen.skipped(now)
        val clean = seen.copy(cleanMs = entry.cleanMs + d.playedMs)
        return SessionCompare.judge(entry, d, clean.cleanMs)?.let { clean.ready(now, it, result = d) } ?: clean
    }

    private fun HelpEntry.skipped(now: Long): HelpEntry =
        copy(ignored = ignored + 1).let { if (it.ignored >= MAX_IGNORED) it.ready(now, Verdict.INCONCLUSIVE, Why.TIME) else it }

    private fun HelpEntry.ready(now: Long, verdict: Verdict, vararg why: Why, result: SessionDigest? = null): HelpEntry =
        copy(state = State.READY, verdict = verdict, why = why.toList(), result = result, updatedAt = now)
}
