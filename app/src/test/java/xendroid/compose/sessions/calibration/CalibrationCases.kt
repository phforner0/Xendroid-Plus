package xendroid.compose.sessions.calibration

import xendroid.compose.sessions.Certainty
import xendroid.compose.sessions.GpuLossReport
import xendroid.compose.sessions.OutsideKill
import xendroid.compose.sessions.RunState
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionAdvice.Game
import xendroid.compose.sessions.SessionAdvice.Guard
import xendroid.compose.sessions.SessionAdvice.Rule
import xendroid.compose.sessions.SessionFacts
import xendroid.compose.sessions.Tried
import xendroid.compose.sessions.Verdict
import xendroid.compose.sessions.calibration.Sessions.asOf060
import xendroid.compose.sessions.calibration.Sessions.crash
import xendroid.compose.sessions.calibration.Sessions.saved
import xendroid.compose.sessions.calibration.Sessions.scale
import xendroid.compose.sessions.calibration.Sessions.session

/** What a case's session deserves. */
sealed interface Answer {
    /** Nothing at all. */
    data object Nothing : Answer
    /** [rule] cannot be told from what was recorded: silence, or a finding that says so. */
    data class CannotTell(val rule: Rule) : Answer
    /** [rule], at most this sure; [writes]: the keys it changes (empty: it only explains). */
    data class Finds(val rule: Rule, val atMost: Certainty, val writes: Set<String>) : Answer
}

/** [good]: a session with nothing wrong, where any finding is a false alarm. */
class Case(val id: String, val answer: Answer, val facts: SessionFacts, val game: Game, val good: Boolean = false)

/**
 * Made-up sessions, each with the answer a careful person would give, written before the rules ran
 * on them. Shapes follow the defects found in 0.6.0 and the reports in causas-raiz; none is a
 * recording of a real phone, so passing here is not proof of the rates players will see.
 */
object CalibrationCases {
    private val LIMIT = setOf(SessionAdvice.FPS_LIMIT)
    private val SCALE = setOf(SessionAdvice.SCALE_X, SessionAdvice.SCALE_Y)
    private val DRIVER = setOf(SessionAdvice.DRIVER)
    private val BURSTS = setOf(SessionAdvice.AUDIO_BURSTS)
    private val NONE = emptySet<String>()
    private val turnip = mapOf(SessionAdvice.DRIVER to Sessions.TURNIP_PATH)
    private fun limit(fps: Int) = mapOf(SessionAdvice.FPS_LIMIT to "$fps")
    private fun game(own: Map<String, String> = emptyMap(), guard: Guard = Guard.IDLE, tried: List<Tried> = emptyList()) = Game(own.keys, saved(own), guard, tried)

    private fun good(id: String, facts: SessionFacts, own: Map<String, String> = emptyMap()) = Case(id, Answer.Nothing, facts, game(own), good = true)
    private fun case(id: String, answer: Answer, facts: SessionFacts, own: Map<String, String> = emptyMap(), guard: Guard = Guard.IDLE, tried: List<Tried> = emptyList()) =
        Case(id, answer, facts, game(own, guard, tried))
    private fun finds(rule: Rule, atMost: Certainty, writes: Set<String> = NONE) = Answer.Finds(rule, atMost, writes)
    private fun fell(play: Play?, reason: String, vararg stack: String, driver: Boolean = true, opened: Boolean = true, seconds: Int = play?.seconds ?: 20) =
        session(play, if (driver) turnip else emptyMap(), RunState.FAILED, reason, if (driver) Sessions.TURNIP else Sessions.QUALCOMM,
            if (stack.isEmpty()) null else crash(*stack), opened, seconds = seconds)

    private const val CRASH = "native crash"
    private const val TU = "libvulkan_freedreno.so (tu_CmdDraw+4)"
    private const val XE = "libe.so (_ZN2xe3gpu6vulkan23VulkanCommandProcessor13IssueDrawEv+40)"

    val all: List<Case> = goodOnes() + errors() + performance()

    private fun goodOnes(): List<Case> = listOf(
        good("30-at-1x", session(Play(1).go(2400, 30))),
        good("30-at-1x-limit-60", session(Play(2, 60).go(2400, 30), limit(60)), limit(60)),
        good("30-at-2x-no-limit", session(Play(3).go(2400, 30), scale(2)), scale(2)),
        good("30-at-2x-limit-60", session(Play(4, 60).go(2400, 30), scale(2) + limit(60)), scale(2) + limit(60)),
        good("30-at-3x-limit-60", session(Play(5, 60).go(1200, 30), scale(3) + limit(60)), scale(3) + limit(60)),
        good("30-at-2x-menus-60-5", session(Play(6, 60).go(120, 60).go(2280, 30), scale(2) + limit(60)), scale(2) + limit(60)),
        good("30-at-2x-menus-60-10", session(Play(7, 60).go(120, 60).go(2160, 30).go(120, 60), scale(2) + limit(60)), scale(2) + limit(60)),
        good("30-at-2x-menus-60-15", session(Play(8).go(360, 60).go(2040, 30), scale(2)), scale(2)),
        good("60-at-1x", session(Play(9).go(2400, 60))),
        good("60-at-2x-limit-60", session(Play(10, 60).go(2400, 59), scale(2) + limit(60)), scale(2) + limit(60)),
        good("60-with-cutscenes-at-30", session(Play(11, 60).go(700, 60).go(300, 30).go(900, 60).go(200, 30), limit(60)), limit(60)),
        good("60-with-heavy-moments", session(Play(12, 60).go(1500, 59).go(60, 48, 4).go(600, 59).go(20, 36, 4), limit(60)), limit(60)),
        good("60-limited-to-30-by-choice", session(Play(13, 30).go(1800, 30), scale(2) + limit(30)), scale(2) + limit(30)),
        good("40-limited-to-40-by-choice", session(Play(14, 40).go(1800, 40), scale(2) + limit(40)), scale(2) + limit(40)),
        good("53-minutes-many-pipelines-cached", session(Play(15).go(50, 30, each = 5, shaderMs = 350, pipelines = 180).go(3130, 30, each = 25, hitches = 8))),
        good("new-places-few-hitches", session(Play(16).go(1800, 60, each = 120, hitches = 1, shaderMs = 200, pipelines = 20))),
        good("loading-stalls", session(Play(17).go(1800, 30, each = 300, hitches = 5))),
        good("hot-battery-charging-30", session(Play(18).go(2400, 30, battery = 37f to 46.5f))),
        good("hot-battery-charging-60", session(Play(19, 60).go(2400, 60, battery = 39f to 47f), limit(60)), limit(60)),
        good("warm-phone-60", session(Play(20).go(1200, 60, battery = 33f to 41f).go(1200, 60, battery = 41f to 42f, heat = 1))),
        good("severe-and-still-30", session(Play(21).go(1200, 30, battery = 35f to 42f).go(900, 30, battery = 42f to 43f, heat = 3))),
        good("left-for-another-app-and-killed", session(Play(22).go(900, 30).background(), scale(2), RunState.INTERRUPTED, OutsideKill.MEMORY_REASON), scale(2)),
        good("swiped-away-signal-9", session(Play(23).go(900, 60).background(), state = RunState.INTERRUPTED, reason = "killed (signal 9)", tellsMemory = false)),
        good("stopped-by-the-player", session(Play(24).go(700, 60), state = RunState.INTERRUPTED, reason = "stopped by the user", tellsMemory = false)),
        good("cancelled-at-once", session(null, reason = "cancelled while starting", opened = false, seconds = 12), limit(60)),
        good("closed-after-90-seconds", session(Play(25).go(60, 22, 8).go(30, 30), scale(2)), scale(2)),
        good("generation-doubles-30", session(Play(26, 60).go(200, 58).go(1600, 30, generation = true, limit = 30), scale(2) + limit(60)), scale(2) + limit(60)),
        good("generation-half-the-time", session(Play(27).go(900, 55, 5).go(900, 30, generation = true, limit = 30), scale(2)), scale(2)),
        good("sound-broke-while-opening", session(Play(28).go(25, 60, each = 1, late = 170).go(1200, 60))),
        good("a-few-late-blocks", session(Play(29).go(1800, 60, each = 10, late = 9))),
        good("0.6.0-record-30-at-2x", session(Play(30, 60).go(1800, 30), scale(2) + limit(60)).asOf060(), scale(2) + limit(60)),
        good("0.6.0-record-hot-60", session(Play(31).go(1800, 60, battery = 38f to 45.5f)).asOf060()),
        good("crash-while-leaving", session(Play(32).go(1800, 60), turnip, RunState.ENDED, "exited from the menu", Sessions.TURNIP, crash(TU)), turnip),
        good("60-at-2x-automatic-threads", session(Play(33).go(1800, 60, each = 200, hitches = 2, shaderMs = 150, pipelines = 90),
            scale(2) + (SessionAdvice.PIPELINE_THREADS to "-1")), scale(2) + (SessionAdvice.PIPELINE_THREADS to "-1")),
        good("27-at-2x-menus-60-6", session(Play(34).go(108, 60).go(1700, 27), scale(2)), scale(2)),
        good("27-at-2x-menus-60-20", session(Play(35, 60).go(450, 60).go(1800, 27, 2), scale(2) + limit(60)), scale(2) + limit(60)),
        good("film-at-24-after-60", session(Play(36).go(900, 60).go(1100, 24), scale(2)), scale(2)),
        good("film-at-24-in-a-60-game", session(Play(37).go(900, 60).go(1100, 24), scale(2), earlier = listOf(session(Play(38).go(2400, 60), scale(2)).digest())), scale(2)),
        good("25-at-2x-menus-50", session(Play(39).go(200, 50).go(1800, 25, 0), scale(2)), scale(2)),
        good("25-at-2x-in-a-60-game", session(Play(110).go(200, 50).go(1800, 25), scale(2), earlier = listOf(session(Play(111).go(2400, 60)).digest())), scale(2)),
        good("severe-and-a-film-at-30", session(Play(112).go(1200, 60).go(180, 30, heat = 3).go(900, 60, heat = 3))),
        good("severe-and-a-long-film-at-30", session(Play(113, 60).go(1200, 60).go(420, 30, heat = 3).go(600, 60, heat = 3), limit(60)), limit(60)),
        good("severe-and-left-during-a-film", session(Play(114).go(1500, 60).go(400, 24, heat = 3))),
        good("severe-and-a-heavy-scene", session(Play(115).go(1200, 60).go(300, 44, 4, heat = 3).go(900, 60, heat = 3))),
        good("hot-battery-and-a-film-at-30", session(Play(116).go(1200, 60, battery = 37f to 44.9f).go(300, 30, battery = 45f to 45.5f).go(900, 60, battery = 45.5f to 46f))),
    )

    private fun errors(): List<Case> {
        val fine = session(Play(40).go(1200, 60), turnip, driver = Sessions.TURNIP).digest()
        val lost = fell(Play(41).go(600, 60), GpuLossReport.REASON).digest()
        val hour = session(Play(42).go(4000, 60), turnip, driver = Sessions.TURNIP).digest()
        val own = scale(2) + limit(60)
        fun earlier(facts: SessionFacts, vararg before: xendroid.compose.sessions.SessionDigest) = facts.copy(earlier = before.toList())
        val likely = finds(Rule.SYSTEM_DRIVER, Certainty.LIKELY, DRIVER)
        val possible = finds(Rule.SYSTEM_DRIVER, Certainty.POSSIBLE, DRIVER)
        val place = finds(Rule.CRASH, Certainty.PROVEN)
        return listOf(
            case("driver-crash", likely, fell(Play(43).go(1200, 60), CRASH, "libc.so (memcpy+8)", TU, XE), turnip),
            case("driver-crash-compiler", likely, fell(Play(44).go(900, 30), CRASH, "libllvm-glnext.so (x+4)", TU), turnip),
            case("driver-crash-after-a-clean-hour", possible, earlier(fell(Play(45).go(900, 60), CRASH, TU), hour), turnip),
            case("driver-crash-on-the-phones-own-too", Answer.Nothing, earlier(fell(Play(46).go(900, 60), CRASH, TU),
                fell(Play(47).go(600, 60), CRASH, "vulkan.adreno.so (x+4)", driver = false).digest()), turnip),
            case("driver-crash-already-tried", Answer.Nothing, fell(Play(48).go(900, 60), CRASH, TU), turnip,
                tried = listOf(Tried("system-driver", SessionAdvice.wrote(mapOf(SessionAdvice.DRIVER to "")), Verdict.CLOSED_ITSELF, Sessions.TURNIP.key, "0.6.1"))),
            case("own-driver-crash", Answer.Nothing, fell(Play(49).go(900, 60), CRASH, "vulkan.adreno.so (x+4)", driver = false)),
            case("emulator-crash", place, fell(Play(50).go(900, 60), CRASH, "libc.so (abort+168)", XE, TU), turnip),
            case("emulator-crash-android-10", place, fell(Play(51).go(900, 60), "native crash: SIGSEGV, fault address 0x10, pc libe.so+0x1a2b3c"), turnip),
            case("emulator-crash-own-driver", place, fell(Play(52).go(900, 60), CRASH, XE, driver = false)),
            case("game-code-crash", place, fell(Play(53).go(900, 60), CRASH, "memfd:xenia_code_cache_71318475488210 (deleted)", XE), turnip),
            case("java-crash", place, fell(Play(54).go(900, 60), "Java crash"), turnip),
            case("frozen", place, fell(Play(55).go(900, 60), "not responding (ANR)"), turnip),
            case("crash-nowhere", Answer.CannotTell(Rule.SYSTEM_DRIVER), fell(Play(56).go(900, 60), CRASH), turnip),
            case("crash-out-of-memory", Answer.Nothing, fell(Play(57).go(900, 60), CRASH,
                "libc.so (scudo::die()+8)", "libc.so (scudo::reportMapError+4)", TU), turnip),
            case("crash-heap-corrupted", Answer.CannotTell(Rule.SYSTEM_DRIVER), fell(Play(120).go(900, 60), CRASH,
                "libc.so (scudo::die()+8)", "libc.so (scudo::reportHeaderCorruption+4)", XE), turnip),
            case("crash-through-a-broken-pointer", likely, fell(Play(121).go(900, 60), CRASH, "<unknown>", TU), turnip),
            case("crash-at-an-unknown-place", Answer.CannotTell(Rule.SYSTEM_DRIVER), fell(Play(122).go(900, 60), CRASH, "<unknown>"), turnip),
            case("gpu-lost-once", possible, earlier(fell(Play(58).go(900, 60), "GPU device lost (VK_ERROR_DEVICE_LOST, exit 86)"), fine), turnip),
            case("gpu-lost-twice", likely, earlier(fell(Play(59).go(900, 60), "GPU device lost (VK_ERROR_DEVICE_LOST, exit 86)"), fine, lost), turnip),
            case("gpu-lost-on-the-phones-own", Answer.Nothing, fell(Play(60).go(900, 60), GpuLossReport.REASON, driver = false)),
            case("did-not-open", finds(Rule.RESET_GAME, Certainty.POSSIBLE, own.keys), fell(null, CRASH, driver = false, opened = false), own),
            case("did-not-open-black-screen", finds(Rule.RESET_GAME, Certainty.POSSIBLE, own.keys),
                session(null, reason = "cancelled while starting", opened = false, seconds = 70), own),
            case("did-not-open-guard-acts", finds(Rule.RESET_GAME, Certainty.POSSIBLE), fell(null, CRASH, driver = false, opened = false), own, Guard.LAST_GOOD),
            case("did-not-open-opened-before", Answer.Nothing, fell(null, CRASH, driver = false, opened = false), own, Guard.OPENED_BEFORE),
            case("did-not-open-nothing-own", Answer.Nothing, fell(null, CRASH, driver = false, opened = false)),
            case("file-did-not-open", Answer.Nothing, fell(null, "The emulator could not open the game's file: C000000F", driver = false, opened = false), own),
            case("crash-17-seconds-after-opening", place, fell(null, CRASH, XE, driver = false, seconds = 17), own),
            case("memory-at-2x", finds(Rule.MEMORY, Certainty.POSSIBLE, SCALE),
                session(Play(61).go(900, 30), scale(2), RunState.INTERRUPTED, OutsideKill.MEMORY_REASON), scale(2)),
            case("memory-at-1x", finds(Rule.MEMORY, Certainty.PROVEN), session(Play(62).go(900, 60), state = RunState.INTERRUPTED, reason = OutsideKill.MEMORY_REASON)),
            case("memory-in-40-seconds", finds(Rule.MEMORY, Certainty.PROVEN), session(Play(63).go(40, 30), state = RunState.INTERRUPTED, reason = OutsideKill.MEMORY_REASON)),
            case("memory-at-2x-and-at-1x", finds(Rule.MEMORY, Certainty.PROVEN), earlier(session(Play(64).go(900, 30), scale(2), RunState.INTERRUPTED, OutsideKill.MEMORY_REASON),
                session(Play(65).go(900, 30), state = RunState.INTERRUPTED, reason = OutsideKill.MEMORY_REASON).digest()), scale(2)),
            case("signal-9-on-screen", Answer.CannotTell(Rule.MEMORY), session(Play(66).go(900, 60), state = RunState.INTERRUPTED, reason = "killed (signal 9)", tellsMemory = false)),
        )
    }

    private fun performance(): List<Case> {
        val scaleDown = finds(Rule.SCALE_DOWN, Certainty.POSSIBLE, SCALE)
        val steady = finds(Rule.STEADY_30, Certainty.POSSIBLE, LIMIT)
        val explained = finds(Rule.PIPELINES, Certainty.LIKELY)
        val sync = mapOf(SessionAdvice.ASYNC_SHADERS to "false")
        val one = mapOf(SessionAdvice.PIPELINE_THREADS to "1")
        val automatic = mapOf(SessionAdvice.PIPELINE_THREADS to "-1")
        val deepest = mapOf(SessionAdvice.AUDIO_BURSTS to "8")
        fun visit(seed: Int, apart: Boolean = false) = Play(seed).go(1800, 30, each = 60, hitches = 22, shaderMs = 500, pipelines = 40, apart = apart)
        val swing = { seed: Int, limit: Int -> Play(seed, limit).go(500, 58).go(700, 46, 3).go(500, 33, 2) }
        return listOf(
            case("slow-at-2x-limit-60", scaleDown, session(Play(70, 60).go(200, 58).go(1600, 41, 4), scale(2) + limit(60)), scale(2) + limit(60)),
            case("slow-at-2x-no-limit", scaleDown, session(Play(71).go(200, 58).go(1600, 41, 4), scale(2)), scale(2)),
            case("slow-at-3x", scaleDown, session(Play(72).go(1500, 21, 2), scale(3)), scale(3)),
            case("slow-at-2x-47", scaleDown, session(Play(73).go(1500, 46, 1), scale(2)), scale(2)),
            case("nearly-60-at-2x-50", Answer.Nothing, session(Play(74).go(1500, 50, 1), scale(2)), scale(2)),
            case("30-game-at-2x-21", scaleDown, session(Play(75, 60).go(1500, 21, 1), scale(2) + limit(60)), scale(2) + limit(60)),
            case("30-game-at-2x-26", Answer.Nothing, session(Play(76, 60).go(1500, 26, 1), scale(2) + limit(60)), scale(2) + limit(60)),
            case("slow-for-four-minutes", Answer.Nothing, session(Play(77).go(240, 41, 3), scale(2)), scale(2)),
            case("slow-at-2x-and-at-1x", Answer.Nothing, session(Play(78, 60).go(1500, 45, 2), scale(2) + limit(60),
                earlier = listOf(session(Play(79).go(1500, 47, 2)).digest())), scale(2) + limit(60)),
            case("slow-started-once-at-2x", Answer.Nothing, session(Play(80).go(1500, 44, 2), scale(2))),
            case("saved-2x-started-once-at-1x", Answer.Nothing, session(Play(81, 60).go(1500, 44, 2), limit(60)), scale(2) + limit(60)),
            case("unstable-40-at-2x", scaleDown, session(Play(130).go(1800, 40, 8), scale(2)), scale(2)),
            case("unstable-40-at-2x-and-a-film", scaleDown, session(Play(131, 60).go(1200, 41, 4).go(500, 24), scale(2) + limit(60)), scale(2) + limit(60)),
            case("unstable-27-at-2x-and-58-at-1x", scaleDown, session(Play(132).go(1800, 27, 4), scale(2),
                earlier = List(3) { session(Play(133 + it).go(1800, 27, 4), scale(2)).digest() } + session(Play(136).go(1200, 58)).digest()), scale(2)),
            case("30-game-at-2x-20-menus-60", scaleDown, session(Play(137).go(150, 60).go(1500, 20, 2), scale(2)), scale(2)),
            case("swings-limit-60", steady, session(swing(82, 60), limit(60)), limit(60)),
            case("swings-no-limit", steady, session(swing(83, 0))),
            case("swings-low-42", Answer.Nothing, session(Play(84, 60).go(600, 58).go(1000, 47, 3), limit(60)), limit(60)),
            case("swings-median-55", Answer.Nothing, session(Play(85, 60).go(1200, 56, 2).go(300, 34, 2), limit(60)), limit(60)),
            case("swings-limit-tried", Answer.Nothing, session(swing(86, 60), limit(60)), limit(60),
                tried = listOf(Tried("fps-30", SessionAdvice.wrote(mapOf(SessionAdvice.FPS_LIMIT to "30")), Verdict.WORSE, Sessions.QUALCOMM.key, "0.6.1"))),
            case("shaders-first-visit", explained, session(visit(87))),
            case("shaders-automatic-threads", explained, session(visit(88), automatic), automatic),
            case("shaders-waited-for", finds(Rule.PIPELINES, Certainty.LIKELY, sync.keys), session(visit(89), sync), sync),
            case("shaders-on-one-thread", finds(Rule.PIPELINES, Certainty.LIKELY, one.keys), session(visit(90), one), one),
            case("shaders-and-hitches-apart", Answer.Nothing, session(visit(91, apart = true))),
            case("shaders-all-the-time", Answer.Nothing, session(Play(92).go(1800, 30, each = 2, hitches = 2, shaderMs = 200, pipelines = 1))),
            case("shaders-0.6.0-record", Answer.CannotTell(Rule.PIPELINES), session(visit(93)).asOf060()),
            case("crackle-at-60", finds(Rule.AUDIO_BUFFER, Certainty.LIKELY, BURSTS), session(Play(94).go(1800, 60, each = 2, late = 9))),
            case("crackle-at-30", finds(Rule.AUDIO_BUFFER, Certainty.LIKELY, BURSTS), session(Play(95).go(1200, 30, each = 3, late = 12))),
            case("crackle-when-slow", finds(Rule.AUDIO_BUFFER, Certainty.LIKELY), session(Play(96).go(1300, 60).go(420, 19, 3, each = 2, late = 50))),
            case("crackle-at-the-deepest", Answer.Nothing, session(Play(97).go(1800, 60, each = 2, late = 9), deepest), deepest),
            case("crackle-0.6.0-record", Answer.CannotTell(Rule.AUDIO_BUFFER), session(Play(98).go(1800, 60, each = 2, late = 9)).asOf060()),
            case("hot-60-to-46", finds(Rule.HEAT, Certainty.LIKELY, LIMIT), session(Play(99, 60).go(1500, 60, battery = 35f to 43f).go(900, 46, 2, battery = 43f to 44f, heat = 3), limit(60)), limit(60)),
            case("hot-30-to-23-at-2x", finds(Rule.HEAT, Certainty.LIKELY, SCALE), session(Play(100).go(1500, 30).go(900, 23, heat = 4), scale(2)), scale(2)),
            case("hot-30-to-23-at-1x", finds(Rule.HEAT, Certainty.LIKELY), session(Play(101).go(1500, 30).go(900, 23, heat = 3))),
            case("hot-battery-60-to-48", finds(Rule.HEAT, Certainty.POSSIBLE, LIMIT), session(Play(102).go(1500, 60, battery = 36f to 44.9f).go(900, 48, 2, battery = 45f to 46f))),
            case("hot-60-to-55", Answer.Nothing, session(Play(103, 60).go(1500, 60).go(900, 55, heat = 3), limit(60)), limit(60)),
            case("hot-60-to-46-until-it-cooled", finds(Rule.HEAT, Certainty.LIKELY, LIMIT), session(Play(140).go(1200, 60).go(700, 46, 2, heat = 3).go(700, 60, heat = 1))),
            case("hot-60-to-46-and-a-film", finds(Rule.HEAT, Certainty.LIKELY, LIMIT), session(Play(141).go(1500, 60).go(160, 30, heat = 3).go(900, 46, 2, heat = 3))),
            case("hot-60-to-26-most-of-the-time", finds(Rule.HEAT, Certainty.LIKELY), session(Play(142).go(700, 60).go(1400, 27, 3, heat = 4))),
            case("hot-0.6.0-record", Answer.CannotTell(Rule.HEAT), session(Play(104).go(1500, 60).go(900, 46, 2, heat = 3)).asOf060()),
        )
    }
}
