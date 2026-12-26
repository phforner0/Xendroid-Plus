package xendroid.compose.sessions

/** Brings the tests in progress up to date with what was played since. Off the main thread. */
class TrialWatch(
    private val store: GameHelpStore,
    private val facts: (SessionRun, List<SessionRun>) -> SessionFacts,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Judges the sessions of [titleId] among [runs] its test has not seen; true when the test moved on. */
    fun follow(titleId: String, runs: List<SessionRun>): Boolean {
        val test = store.help(titleId).active?.takeIf { it.state == State.WAITING } ?: return false
        // Of a game that never got to name its title, the session that suggested the change is the one that tells.
        val base = test.base.map { it.runId }
        val files = runs.filter { it.titleId.equals(titleId, ignoreCase = true) || it.runId in base }.map { it.gamePath }.toSet()
        // One that ended before it named its title goes by its file.
        val (closed, open) = runs.filter { r ->
            (r.titleId.equals(titleId, ignoreCase = true) || r.titleId == null && r.gamePath in files) &&
                r.startedAt >= test.testedFrom && r.startedAt > test.seenTo
        }.partition { it.state.final }
        var after: HelpEntry? = test
        for (run in closed.sortedBy { it.startedAt }) {
            val seen = facts(if (run.titleId == null) run.copy(titleId = titleId) else run, runs)
            val event = TrialEvent.Session(seen.digest(), SessionAdvice.didNotOpen(run), seen.outsideKill != null && seen.inBackground != true,
                SessionAdvice.driverMayAnswer(run))
            after = store.update(titleId, test.id) { HelpTrial.next(it, event, clock()) }
            if (after?.state != State.WAITING) break
        }
        // Its time is not up while a session that may answer is still closing.
        if (after?.state == State.WAITING && open.isEmpty()) after = store.update(titleId, test.id) { HelpTrial.next(it, TrialEvent.Look, clock()) }
        return after != test
    }

    /** [follow] for every game with a test. */
    fun followAll(runs: () -> List<SessionRun>): Boolean {
        val titles = store.testing().filter { it.second.state == State.WAITING }.map { it.first }
        if (titles.isEmpty()) return false
        val all = runs()
        return titles.count { runCatching { follow(it, all) }.getOrDefault(false) } > 0
    }
}
