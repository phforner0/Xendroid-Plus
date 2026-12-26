package xendroid.compose.sessions

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import xendroid.compose.archive.ArchiveFiles
import xendroid.compose.archive.withDirectoryLock
import xendroid.compose.settings.GameValues
import xendroid.compose.settings.ProfileBootGuard
import xendroid.compose.settings.sameValue

/** What came of asking to change a game's settings. */
sealed interface Applied {
    /** The game holds the new values, and [entry] can undo them. */
    data class Done(val entry: HelpEntry) : Applied
    /** The game's settings are as they were. */
    data class Not(val why: NotApplied) : Applied
}

enum class NotApplied {
    /** Another change of this game is not finished. */
    BUSY,
    /** The game has a test in progress: one at a time, or neither says anything. */
    TESTING,
    /** The game already has these values. */
    ALREADY,
    /** Its settings changed at the same time, or one of them cannot be written. */
    CHANGED,
    /** The notebook was written by a newer app. */
    NEWER,
    /** The notebook or the settings could not be read or written. */
    FAILED,
}

/**
 * One notebook per title ([GameHelp]) in one directory (internal storage; both app processes):
 * what self-help changed in the game, with what it takes to undo it, and what was tried.
 *
 * A change is written down before the setting is touched and closed after it, all under one lock
 * (the TOML's is taken inside it). Whatever died in between is settled by the next look
 * ([reconcile]), which asks the game's settings and never guesses. What the player, a restored
 * backup or the boot guard wrote since is never overwritten. Reads files: off the main thread,
 * and never inside [SessionRunStore]'s lock.
 */
class GameHelpStore(
    private val root: File,
    private val values: GameValues,
    /** This phone ([deviceOf]). */
    private val device: String = "",
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxGames: Int = 300,
    /** The last rollback the boot guard decided for a title ([ProfileBootGuard.GameGuardRecord.lastRollback]). */
    private val rollback: (titleId: String) -> ProfileBootGuard.Rollback? = { null },
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** [damaged]: something in the file could not be read, so a copy is kept before it is replaced. */
    private class Loaded(val help: GameHelp, val damaged: Boolean = false)

    private fun <T> locked(block: () -> T): T {
        // Two first callers at once: only one of them creates it, and the lock takes that for an error.
        root.mkdirs()
        return withDirectoryLock(root, block)
    }

    /** The game's notebook as it is on disk; empty when it has none. */
    fun help(titleId: String): GameHelp = locked { onThisPhone(load(name(titleId)).help) }

    /**
     * Settles what a dead process left half done and what changed in the game's settings since:
     * when the app comes back, before a game opens and after its boot guard put settings back.
     */
    fun reconcile(titleId: String): GameHelp = locked { settle(name(titleId)).help }

    /**
     * [reconcile] for every game with a change that is not finished; true when that changed a
     * notebook. For every return to the app: with none, it only looks for the word in the files.
     */
    fun reconcileOpen(): Boolean {
        var changed = false
        for (file in root.listFiles { f -> f.name.endsWith(JSON) }.orEmpty()) attempt {
            if (UNFINISHED.containsMatchIn(file.readText())) locked {
                val title = name(file.name.removeSuffix(JSON))
                val was = load(title).help
                if (settle(title).help != was) changed = true
            }
        }
        return changed
    }

    /** The games with a test (waiting for a session, or with its answer waiting for the player). */
    fun testing(): List<Pair<String, HelpEntry>> = root.listFiles { f -> f.name.endsWith(JSON) }.orEmpty().mapNotNull { file ->
        attempt {
            if (!UNFINISHED.containsMatchIn(file.readText())) null
            else name(file.name.removeSuffix(JSON)).let { title -> help(title).takeIf { !it.readOnly }?.active?.let { title to it } }
        }
    }

    /**
     * Changes the game's own values to [writes] (null: back to the global one). [base]: the
     * session that suggested it, then the earlier ones it compares with. [trial]: the change waits
     * for a session to be judged by; without it, it is kept at once.
     */
    fun apply(titleId: String, rule: String, writes: Map<String, String?>, base: List<SessionDigest>,
              source: Source = Source.RULE, trial: Boolean = true): Applied =
        attempt { locked { applyLocked(name(titleId), rule, writes, base, source, trial) } } ?: Applied.Not(NotApplied.FAILED)

    private fun applyLocked(title: String, rule: String, writes: Map<String, String?>, base: List<SessionDigest>,
                            source: Source, trial: Boolean): Applied {
        val loaded = settle(title)
        val help = loaded.help
        if (help.readOnly) return Applied.Not(NotApplied.NEWER)
        if (help.active != null) return Applied.Not(NotApplied.TESTING)
        if (help.entries.any { !it.state.final }) return Applied.Not(NotApplied.BUSY)
        val before = values.read(title, writes.keys)
        val global = values.inherited(writes.keys)
        val now = clock()
        val change = writes.mapValues { (key, wrote) -> Change(before[key], wrote, global[key]) }
        val entry = HelpEntry(id = UUID.randomUUID().toString(), rule = rule, source = source, change = change, state = State.APPLYING,
            base = base.take(MAX_BASE).map(::bounded), appliedAt = now, updatedAt = now, trial = trial)
        if (changing(entry).isEmpty()) return Applied.Not(NotApplied.ALREADY)
        // Without a record there would be no way back: if this fails, the setting is not touched.
        save(title, help.copy(entries = help.entries + entry), loaded.damaged)
        val swapped = attempt { values.swap(title, before, writes) }
        // It failed somewhere: the settings say whether it was before or after they were replaced.
        val written = swapped ?: attempt { holds(entry, values.read(title, writes.keys)) }
            ?: return Applied.Not(NotApplied.FAILED)      // not even readable now: the next look settles it
        if (!written) {
            attempt { save(title, help) }
            return Applied.Not(if (swapped == null) NotApplied.FAILED else NotApplied.CHANGED)
        }
        // From here on it is done: if this write fails, the next look makes it from the settings.
        val done = clock().let { entry.copy(state = applied(entry), appliedAt = it, updatedAt = it) }
        attempt { save(title, help.copy(entries = help.entries + done)) }
        return Applied.Done(done)
    }

    /** The entries that can be undone: the game still holds something they wrote, whatever became of them. */
    fun undoable(titleId: String): Set<String> = standing(titleId).undoable

    /** [undoable], and the entries kept that have no undo to offer though nothing says the game changed since ([stays]). */
    class Standing(val undoable: Set<String> = emptySet(), val stays: Set<String> = emptySet())

    fun standing(titleId: String): Standing = locked {
        val title = name(titleId)
        val help = onThisPhone(load(title).help)
        if (help.readOnly || help.entries.isEmpty()) return@locked Standing()
        val kept = help.entries.filter { it.state == State.KEPT }
        // Unreadable settings offer no undo; the history is still there to see.
        val now = attempt { values.read(title, help.entries.flatMap { it.change.keys }.toSet()) }
            ?: return@locked Standing(stays = kept.map { it.id }.toSet())
        val undoable = help.entries.filter { ours(help, it, now).isNotEmpty() }.map { it.id }.toSet()
        val stays = kept.filter { e -> e.id !in undoable && changing(e).any { (key, c) ->
            lost(key, c) && now[key] == null && help.entries.last { key in changing(it) }.id == e.id
        } }
        Standing(undoable, stays.map { it.id }.toSet())
    }

    /**
     * Puts back what the entry replaced, where the game still holds what it wrote. Returns it
     * UNDONE; UNDOING when the settings could not be written now (the next look finishes it); null
     * when there is nothing left to undo. Throws when not even that could be written down.
     */
    fun undo(titleId: String, entryId: String): HelpEntry? = locked {
        val title = name(titleId)
        val asked = load(title).help.entries.any { it.id == entryId && it.state == State.UNDOING }
        val loaded = settle(title)
        val help = loaded.help
        val entry = help.entries.firstOrNull { it.id == entryId }
        if (help.readOnly || entry == null) return@locked null
        // Asked for before, and finished only now.
        if (asked && entry.state == State.UNDONE) return@locked entry
        if (entry.state == State.UNDOING) return@locked entry
        if (ours(help, entry, values.read(title, entry.change.keys)).isEmpty()) return@locked null
        val undoing = entry.copy(state = State.UNDOING, updatedAt = clock())
        val intent = replace(help, entry, undoing)
        save(title, intent, loaded.damaged)
        val done = attempt { finishUndo(title, intent, undoing) } ?: return@locked undoing
        attempt { save(title, replace(intent, undoing, done)) }
        done
    }

    /**
     * Moves the entry being tested on: [next] gets it WAITING or READY and returns what it becomes
     * (null: forgotten; the setting stays). Returns the entry as it is left, also when it was no
     * longer being tested and [next] was not asked. Undoing is [undo]'s alone.
     */
    fun update(titleId: String, entryId: String, next: (HelpEntry) -> HelpEntry?): HelpEntry? = locked {
        val title = name(titleId)
        val loaded = settle(title)
        val entry = loaded.help.entries.firstOrNull { it.id == entryId } ?: return@locked null
        if (loaded.help.readOnly || entry.state != State.WAITING && entry.state != State.READY) return@locked entry
        val after = next(entry)
        require(after == null || after.id == entry.id && after.change == entry.change && after.state != State.APPLYING && after.state != State.UNDOING) {
            "Only apply and undo touch the settings"
        }
        val kept = after?.copy(base = after.base.map(::bounded), result = after.result?.let(::bounded))
        if (kept != entry) save(title, replace(loaded.help, entry, kept), loaded.damaged)
        kept
    }

    // ---- what the settings say ----

    private fun applied(entry: HelpEntry): State = if (entry.trial) State.WAITING else State.KEPT

    /** The settings the entry really changed. */
    private fun changing(entry: HelpEntry): Map<String, Change> = entry.change.filter { !sameValue(it.value.before, it.value.wrote) }

    private fun holds(entry: HelpEntry, now: Map<String, String?>): Boolean = changing(entry).any { (key, c) -> sameValue(now[key], c.wrote) }

    /**
     * The settings an undo of [entry] puts back; everything that undoes or offers to asks here. A
     * value in the game belongs to the newest entry that wrote it, whose "before" is the last thing
     * the player had there; what a test in progress holds is that test's to undo. A driver taken
     * out and since deleted is not there to go back to: the global value it left is where it stays.
     */
    private fun ours(help: GameHelp, entry: HelpEntry, now: Map<String, String?>): Set<String> = changing(entry).filter { (key, c) ->
        sameValue(now[key], c.wrote) && !lost(key, c) &&
            help.entries.none { !it.state.final && it.id != entry.id && key in it.change } &&
            help.entries.last { e -> changing(e)[key]?.let { sameValue(now[key], it.wrote) } == true }.id == entry.id
    }.keys

    /** Taken out of the game ([Change.wrote] null), and no longer on the phone to be put back. */
    private fun lost(key: String, c: Change): Boolean = c.wrote == null && c.before != null && !values.usable(key, c.before)

    private fun finishUndo(title: String, help: GameHelp, entry: HelpEntry): HelpEntry {
        val now = values.read(title, entry.change.keys)
        val ours = ours(help, entry, now)
        val gone = ours.filter { key -> entry.change[key]?.before?.let { !values.usable(key, it) } == true }.toSet()
        val left = values.revertIfOurs(title, ours.associateWith { key -> entry.change.getValue(key).let { if (key in gone) it.copy(before = null) else it } }) +
            entry.change.filter { (key, c) -> key !in ours && !sameValue(now[key], c.before) && !(lost(key, c) && now[key] == null) }.keys
        val global = gone + changing(entry).filter { (key, c) -> lost(key, c) && now[key] == null }.keys
        return entry.copy(state = State.UNDONE, kept = left.sorted(), toGlobal = (global - left).sorted(), updatedAt = clock())
    }

    /** [load], with every entry brought up to date and written back if any changed. Unreadable settings settle nothing. */
    private fun settle(title: String): Loaded {
        val loaded = load(title)
        if (loaded.help.readOnly) return loaded
        // One already written down says nothing of what came later. Told by being the same: the clock may have gone back.
        val back = rollback(title)?.takeIf { it.atMs != loaded.help.guardAt }
        var help = loaded.help
        for (entry in loaded.help.entries) {
            // A kept change is only looked at for a rollback not written down yet.
            if (entry.state.final && (entry.state != State.KEPT || back == null)) continue
            attempt { help = replace(help, entry, settled(title, help, entry, back)) }
        }
        if (back != null) attempt { help = recorded(title, loaded.help, help, back) }
        help = onThisPhone(help)
        if (help == loaded.help) return loaded
        save(title, help, loaded.damaged)
        return Loaded(help)
    }

    private fun settled(title: String, help: GameHelp, entry: HelpEntry, back: ProfileBootGuard.Rollback?): HelpEntry? {
        if (entry.state == State.UNDOING) return finishUndo(title, help, entry)
        val now = values.read(title, entry.change.keys)
        if (entry.state == State.APPLYING) {
            // Replaced whole or not at all: none of it there means it was not written.
            if (!holds(entry, now)) return null
            return settled(title, help, entry.copy(state = applied(entry), updatedAt = clock()), back)
        }
        val gone = entry.change.filter { (key, c) -> !sameValue(now[key], c.wrote) }
        if (gone.isEmpty()) return entry
        val byTheGuard = back != null && back.atMs >= entry.appliedAt && gone.any { (key, c) ->
            sameValue(back.from[key], c.wrote) && sameValue(now[key], back.to[key])
        }
        return when {
            byTheGuard -> entry.copy(state = State.CLOSED, verdict = Verdict.NOT_OPEN, why = listOf(Why.AUTO_REVERTED), updatedAt = clock())
            entry.state == State.KEPT -> entry
            else -> entry.copy(state = State.CLOSED, why = listOf(Why.CHANGED_BY_HAND), updatedAt = clock())
        }
    }

    /**
     * Writes down what the boot guard took from the game, the only copy of it there is. Settings
     * of a change it has just ended ([was]: before that) count from before that change.
     */
    private fun recorded(title: String, was: GameHelp, help: GameHelp, back: ProfileBootGuard.Rollback): GameHelp {
        val moved = (back.from.keys + back.to.keys).filter { !sameValue(back.from[it], back.to[it]) }.toSet()
        val now = values.read(title, moved)
        // Decided, but the settings were not replaced (yet).
        if (moved.all { sameValue(now[it], back.from[it]) }) return help
        val ended = help.entries.filter { Why.AUTO_REVERTED in it.why && it !in was.entries }
        val global = values.inherited(moved)
        val change = moved.filter { sameValue(now[it], back.to[it]) }.associateWith { key ->
            val theirs = ended.lastOrNull { e -> e.change[key]?.let { sameValue(it.wrote, back.from[key]) } == true }?.change?.get(key)
            Change(if (theirs != null) theirs.before else back.from[key], back.to[key], global[key])
        }.filter { !sameValue(it.value.before, it.value.wrote) }
        if (change.isEmpty()) return help.copy(guardAt = back.atMs)
        return help.copy(guardAt = back.atMs, entries = help.entries + HelpEntry(id = UUID.randomUUID().toString(), rule = SessionAdvice.Rule.RESET_GAME.id,
            source = Source.GUARD, change = change, state = State.CLOSED, verdict = Verdict.NOT_OPEN, why = listOf(Why.AUTO_REVERTED),
            appliedAt = back.atMs, updatedAt = clock(), trial = false))
    }

    // ---- what was tried ----

    /** [help] with [entry] become [after] (null: gone), and what that teaches, in the same write. */
    private fun replace(help: GameHelp, entry: HelpEntry, after: HelpEntry?): GameHelp = help.copy(
        entries = help.entries.mapNotNull { if (it.id == entry.id) after else it },
        tried = (if (after != null && undoneLater(entry, after)) help.tried.map { if (isAbout(it, after)) it.copy(undone = true) else it } else help.tried) +
            listOfNotNull(after?.let { lesson(entry, it) }))

    /**
     * What [was] leaves in the memory of what was tried on becoming [now]: once per change, when
     * it is given up or kept in spite of a bad verdict. The driver, app and game version are those
     * of the session that suggested it: a test may change the driver itself.
     */
    private fun lesson(was: HelpEntry, now: HelpEntry): Tried? {
        val tells = when (now.state) {
            State.UNDOING, State.CLOSED -> was.state != now.state && Why.DEVICE !in now.why
            State.KEPT -> was.state != now.state && now.verdict in DID_NOT_SERVE
            else -> false
        }
        if (told(was) || !tells) return null
        val from = now.base.firstOrNull()
        return Tried(now.rule, wrote(now), now.verdict ?: Verdict.INCONCLUSIVE,
            from?.driverKey, from?.build.orEmpty(), from?.gameHash, clock(), undone = now.state == State.UNDOING)
    }

    private fun told(entry: HelpEntry): Boolean = entry.state == State.UNDOING || entry.state == State.UNDONE ||
        entry.state == State.CLOSED || entry.state == State.KEPT && entry.verdict in DID_NOT_SERVE

    /** Undone by the player after it was already told of. What the guard took out was no suggestion. */
    private fun undoneLater(was: HelpEntry, now: HelpEntry): Boolean =
        now.state == State.UNDOING && was.state != State.UNDOING && told(was) && now.source != Source.GUARD

    private fun isAbout(tried: Tried, entry: HelpEntry): Boolean = entry.base.firstOrNull().let { from ->
        tried.rule == entry.rule && tried.wrote == wrote(entry) && tried.driverKey == from?.driverKey &&
            tried.build == from?.build.orEmpty() && tried.gameHash == from?.gameHash
    }

    private fun wrote(entry: HelpEntry): String = SessionAdvice.wrote(entry.change.mapValues { it.value.wrote })

    /** Android's own backup brings the notebook to another phone, where no test goes on and nothing was tried yet. */
    private fun onThisPhone(help: GameHelp): GameHelp {
        if (help.readOnly || help.device == device) return help
        if (samePhone(help.device, device)) return help.copy(device = device.ifEmpty { help.device })
        return help.copy(device = device, tried = emptyList(), entries = help.entries.map { e ->
            if (e.state != State.WAITING && e.state != State.READY) e
            else e.copy(state = State.CLOSED, why = listOf(Why.DEVICE), updatedAt = clock())
        })
    }

    // ---- the file ----

    private fun name(titleId: String): String = requireNotNull(ProfileBootGuard.normalizeTitleId(titleId)) { "Invalid Title ID" }

    private fun file(title: String) = File(root, title + JSON)

    private fun aside(title: String) = File(root, title + BAD)

    /** An I/O error is thrown, never taken for a damaged file: an empty notebook would replace a good one. */
    private fun load(title: String): Loaded {
        val file = file(title)
        val empty = GameHelp(titleId = title, device = device)
        if (!file.isFile || file.length() == 0L) return Loaded(empty)
        if (file.length() <= MAX_BYTES) parse(title, file.readText())?.let { return it }
        Files.move(file.toPath(), aside(title).toPath(), StandardCopyOption.REPLACE_EXISTING)
        return Loaded(empty)
    }

    /** Piece by piece, so a damaged entry does not take the others with it; null when it is no notebook at all. */
    private fun parse(title: String, text: String): Loaded? {
        val o = attempt { json.parseToJsonElement(text) as? JsonObject } ?: return null
        fun <T> list(key: String, read: (JsonElement) -> T?): Pair<List<T>, Boolean> {
            val raw = o[key] ?: return emptyList<T>() to false
            val all = raw as? JsonArray ?: return emptyList<T>() to true
            val read = all.mapNotNull(read)
            return read to (read.size < all.size)
        }
        val (entries, entriesLost) = list("entries", ::entry)
        val (tried, triedLost) = list("tried", ::tried)
        return Loaded(GameHelp(version = (o["version"] as? JsonPrimitive)?.intOrNull ?: GameHelp.VERSION, titleId = title,
            device = o.word("device").orEmpty(), entries = entries.distinctBy { it.id }, tried = tried,
            guardAt = (o["guardAt"] as? JsonPrimitive)?.longOrNull ?: 0), entriesLost || triedLost)
    }

    private fun JsonObject.word(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

    private inline fun <reified E : Enum<E>> known(name: String?): Boolean = enumValues<E>().any { it.name == name }

    /** Words this version does not know end the entry without an answer; its values are still there to undo. */
    private fun entry(element: JsonElement): HelpEntry? = attempt {
        val o = element as? JsonObject ?: return null
        val clean = o.toMutableMap()
        if (!known<Source>(o.word("source"))) clean -= "source"
        val sessions = (o["base"] as? JsonArray).orEmpty().filter(::isDigest)
        clean["base"] = JsonArray(sessions)
        if (o["result"]?.let(::isDigest) != true) clean -= "result"
        val why = (o["why"] as? JsonArray).orEmpty()
        val knownWhy = why.filter { known<Why>((it as? JsonPrimitive)?.contentOrNull) }
        val verdict = o["verdict"]
        val understood = known<State>(o.word("state")) && knownWhy.size == why.size &&
            (verdict == null || verdict is JsonNull || known<Verdict>(o.word("verdict")))
        if (!understood) {
            clean["state"] = JsonPrimitive(State.CLOSED.name)
            clean["verdict"] = JsonPrimitive(Verdict.INCONCLUSIVE.name)
            clean["why"] = JsonArray(knownWhy)
        }
        json.decodeFromJsonElement<HelpEntry>(JsonObject(clean))
    }

    private fun isDigest(element: JsonElement): Boolean = attempt { json.decodeFromJsonElement<SessionDigest>(element) } != null

    private fun tried(element: JsonElement): Tried? = attempt {
        val o = element as? JsonObject ?: return null
        json.decodeFromJsonElement<Tried>(if (known<Verdict>(o.word("verdict"))) o
            else JsonObject(o + ("verdict" to JsonPrimitive(Verdict.INCONCLUSIVE.name))))
    }

    /** On disk (fsync) when this returns. Past the limits the oldest finished entries go; what was tried outlives them. */
    private fun save(title: String, help: GameHelp, damaged: Boolean = false) {
        check(!help.readOnly) { "Written by a newer app" }
        val file = file(title)
        val isNew = !file.isFile
        if (damaged && !isNew) Files.copy(file.toPath(), aside(title).toPath(), StandardCopyOption.REPLACE_EXISTING)
        var fit = help.copy(tried = help.tried.takeLast(MAX_TRIED))
        while (fit.entries.count { it.state.final } > MAX_FINISHED) fit = withoutOldest(fit)
        var text = json.encodeToString(fit)
        while (text.toByteArray().size > MAX_BYTES) {
            check(fit.entries.any { it.state.final }) { "The notebook does not fit" }
            fit = withoutOldest(fit)
            text = json.encodeToString(fit)
        }
        ArchiveFiles.atomicText(file, text)
        if (isNew) attempt { prune(title) }
    }

    private fun withoutOldest(help: GameHelp): GameHelp =
        help.copy(entries = help.entries - help.entries.first { it.state.final })

    /** Over [maxGames], the notebooks written longest ago go, never one that is testing or that a newer app wrote. */
    private fun prune(title: String) {
        val all = root.listFiles { f -> f.name.endsWith(JSON) }.orEmpty().sortedBy { it.lastModified() }
        var excess = all.size - maxGames
        for (file in all) {
            if (excess <= 0) break
            val other = file.name.removeSuffix(JSON)
            if (other == title) continue
            val help = attempt { parse(other, file.readText()) }?.help
            if (help != null && (help.readOnly || help.entries.any { !it.state.final })) continue
            if (file.delete()) { aside(other).delete(); excess-- }
        }
        // A writer that died between creating and renaming its temp file leaves it behind.
        val stale = clock() - SessionAdvice.DAY_MS
        root.listFiles { f -> f.name.endsWith(".tmp") && f.lastModified() < stale }.orEmpty().forEach { it.delete() }
    }

    /** The core's words and the lists of a session, bounded: a notebook keeps many of them. */
    private fun bounded(d: SessionDigest) = d.copy(driverLabel = d.driverLabel?.take(MAX_CHARS), endReason = d.endReason?.take(MAX_CHARS),
        // What makes a session answer for no test is not what gets cut.
        changedInGame = d.changedInGame.sortedBy(SessionFacts::neverMeasured).take(MAX_LISTED), fpsLimits = d.fpsLimits.take(MAX_LISTED), displayHz = d.displayHz.take(MAX_LISTED))

    /** Null when [block] throws: what is on disk decides then. */
    private inline fun <T> attempt(block: () -> T): T? = try { block() } catch (_: Exception) { null }

    companion object {
        const val DIRECTORY = "session-help"
        private const val JSON = ".json"
        private const val BAD = ".bad"
        /** A state that is not [State.final], as [save] writes it. */
        private val UNFINISHED = Regex("\"state\"\\s*:\\s*\"(" + State.entries.filter { !it.final }.joinToString("|") { it.name } + ")\"")
        private const val MAX_BYTES = 64 * 1024
        private const val MAX_FINISHED = 24
        private const val MAX_TRIED = 32
        private const val MAX_BASE = 3
        private const val MAX_CHARS = 160
        private const val MAX_LISTED = 16
        private val DID_NOT_SERVE = setOf(Verdict.WORSE, Verdict.SAME, Verdict.NOT_OPEN, Verdict.CLOSED_ITSELF)

        /** A phone by its model and SoC, no serial number; Android tells the SoC only from version 12 on. */
        fun deviceOf(model: String, soc: String?): String = "${model.trim()}|${soc.orEmpty().trim()}"

        /** What is not known does not make two phones different. */
        private fun samePhone(a: String, b: String): Boolean {
            fun same(x: String, y: String) = x.isEmpty() || y.isEmpty() || x == y
            return same(a.substringBefore('|'), b.substringBefore('|')) && same(a.substringAfter('|', ""), b.substringAfter('|', ""))
        }
    }
}

/** The app's notebooks, the same in both processes. */
object GameHelps {
    fun store(context: android.content.Context): GameHelpStore {
        val data = xendroid.compose.Application.get_internal_data_dir()
        val phone = SessionRuns.reportDevice("")
        return GameHelpStore(File(data, GameHelpStore.DIRECTORY), xendroid.compose.settings.ConfigGameValues(xendroid.compose.settings.ConfigStore(context)),
            GameHelpStore.deviceOf("${phone.manufacturer} ${phone.model}", phone.soc),
            rollback = { ProfileBootGuard(File(data, ProfileBootGuard.FILE_NAME)).recordFor(it)?.lastRollback })
    }
}
