package xendroid.compose.sessions

import java.util.zip.ZipFile
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xendroid.compose.compatibility.CompatStatus
import xendroid.compose.compatibility.CompatibilityReport

class RunReportTest {
    @get:Rule val folder = TemporaryFolder()

    private val device = ReportDevice("Xiaomi", "POCO F7", "QTI SM8735", "15", 35, "77011a0c+local.abc-debug")
    private val run = SessionRun(
        runId = "0f8fad5b-d9cb-469f-a165-70867728950e", state = RunState.FAILED, launchSource = "library",
        gamePath = "/storage/emulated/0/Games/Forza Horizon (Pedro's copy).iso", buildVersion = "77011a0c+local.abc-debug",
        pid = 4242, startedAt = 1_000, titleId = "4D5309C9", runningAt = 2_000, lastSeenAt = 62_000, endedAt = 62_000,
        endReason = "fatal error: could not open /storage/emulated/0/Android/data/x/cache.bin",
        performance = RunPerformance(fpsHistogram = List(31) { if (it == 30) 60 else 0 }),
        profileXuid = "E03000002B7C4D1A",
    )
    private val events = RunEventLog(events = listOf(
        RunEvent(0, "boot", "run started"),
        RunEvent(5_000, "error", "pedro@example.com wrote to /sdcard/notes.txt"),
    ))
    private val notes = listOf(CompatibilityReport(CompatStatus.PLAYABLE, "ok, ask me at pedro@example.com", "b", "g", createdAt = 1))

    @Test fun theShareCopyKeepsTheFormatButNoPathsOrAddresses() {
        val report = RunReports.build(run, events, notes, device, now = 99)
        assertEquals("[game file].iso", report.run.gamePath)
        assertEquals("fatal error: could not open [storage-path]", report.run.endReason)
        assertEquals("[email] wrote to [storage-path]", report.events!!.events[1].detail)
        assertEquals("ok, ask me at [email]", report.compatibility.single().note)
        assertEquals("4D5309C9", report.run.titleId)
        assertEquals(null, report.run.profileXuid)                          // who played stays on the device
        // Unknown formats and content URIs keep no name either.
        assertEquals("[game file]", RunReports.build(run.copy(gamePath = "/x/game"), null, emptyList(), device, 0).run.gamePath)
        assertEquals("[game file].zar", RunReports.build(run.copy(
            gamePath = "content://com.android.externalstorage.documents/document/primary%3AGames%2FForza.ZAR"), null, emptyList(), device, 0)
            .run.gamePath)
    }

    @Test fun thePreviewNamesEverythingTheReportCarries() {
        val lines = RunReports.preview(RunReports.build(run, events, notes, device, now = 99))
        assertTrue(lines.first().startsWith("Device: Xiaomi POCO F7 · QTI SM8735 · Android 15 (API 35)"))
        assertTrue(lines.any { it.startsWith("Game: Title ID 4D5309C9 · [game file].iso") })
        assertTrue(lines.any { it == "Timeline: 2 events" })
        assertTrue(lines.any { it == "Your compatibility results: 1 (with your notes)" })
        assertTrue(lines.none { "Pedro" in it || "/storage" in it })
        assertTrue(lines.none { it.startsWith("Settings") })               // an older run: not recorded
    }

    @Test fun aNativeCrashShowsItsBacktraceWithTheFreeTextRedacted() {
        val crash = NativeBacktrace(thread = "GPU Commands (tid 4321)", signal = "SIGABRT (SI_TKILL)",
            abortMessage = "could not open /storage/emulated/0/Games/save.bin",
            frames = listOf("#00 pc 000000000004f5c8  libc.so (abort+168)", "#01 pc 00000000001a2b3c  libe.so (_ZN2xe3FooEv+40)"))
        val report = RunReports.build(run.copy(nativeBacktrace = crash), events, notes, device, now = 99)
        assertEquals("could not open [storage-path]", report.run.nativeBacktrace!!.abortMessage)
        val lines = RunReports.preview(report)
        val head = lines.indexOf("Native crash: GPU Commands (tid 4321) · SIGABRT (SI_TKILL)")
        assertTrue(head > 0)
        assertEquals("  abort: could not open [storage-path]", lines[head + 1])
        assertEquals("  #00 pc 000000000004f5c8  libc.so (abort+168)", lines[head + 2])
        assertTrue(RunReports.preview(RunReports.build(run, events, notes, device, 99)).none { it.startsWith("Native crash") })
    }

    @Test fun theBootsChangedSettingsAreListedAndRedacted() {
        val settings = listOf("GPU|framerate_limit = 30 (default 60) · this game",
            "Network|api_address = \"10.0.0.7:36000\" (default \"127.0.0.1:36000\")",
            "(more settings changed, not listed)")
        val report = RunReports.build(run.copy(changedSettings = settings), events, notes, device, now = 99)
        assertEquals("Network|api_address = \"[ip]:36000\" (default \"[ip]:36000\")", report.run.changedSettings!![1])
        val lines = RunReports.preview(report)
        val head = lines.indexOf("Settings changed from defaults: 2")
        assertTrue(head > 0)
        assertEquals("  GPU|framerate_limit = 30 (default 60) · this game", lines[head + 1])
        assertEquals("  (more settings changed, not listed)", lines[head + 3])
        assertTrue(RunReports.preview(RunReports.build(run.copy(changedSettings = emptyList()), null, emptyList(), device, 0))
            .contains("Settings: all at the core's defaults"))
    }

    @Test fun theZipHoldsTheJsonAndTheTimeline() {
        val report = RunReports.build(run, events, notes, device, now = 99)
        val zip = RunReports.write(folder.root.resolve("share/run.zip"), report)
        ZipFile(zip).use { file ->
            assertEquals(setOf("run-report.json", "timeline.txt"), file.entries().asSequence().map { it.name }.toSet())
            val text = file.getInputStream(file.getEntry("run-report.json")).readBytes().toString(Charsets.UTF_8)
            assertEquals(report, Json.decodeFromString(RunReport.serializer(), text))
            val timeline = file.getInputStream(file.getEntry("timeline.txt")).readBytes().toString(Charsets.UTF_8)
            assertTrue(timeline.contains("0:05 error · [email] wrote to [storage-path]"))
        }
        assertFalse(folder.root.resolve("share/.run.zip.tmp").exists())
    }

    @Test fun theStripGoesWithTheReportAndSaysNothingPersonal() {
        val strip = SessionStripRecorder().apply { repeat(25) { second(StripSecond(fps = 30, slow = 1, thermal = 0)) } }.snapshot()
        val shared = run.copy(patchesKey = "0a1b2c3d", opened = true,
            changedInGame = listOf("GPU|framerate_limit", "pedro@example.com"))
        val report = RunReports.build(shared, events, notes, device, now = 99, strip = strip)
        assertEquals(strip, report.strip)
        assertEquals(listOf("GPU|framerate_limit", "[email]"), report.run.changedInGame)
        val lines = RunReports.preview(report)
        assertTrue(lines.contains("Second by second: 3 slices of 10 s (FPS, hitches, pipelines, audio, heat)"))
        assertTrue(lines.contains("Changed in the game's menu: GPU|framerate_limit, [email]"))
        assertTrue(lines.contains("Patches at the start: 0a1b2c3d"))
        assertTrue(lines.contains("Boot guard: the game opened"))
        val zip = RunReports.write(folder.root.resolve("share/run.zip"), report)
        ZipFile(zip).use { file ->
            val text = file.getInputStream(file.getEntry("run-report.json")).readBytes().toString(Charsets.UTF_8)
            assertEquals(report, Json.decodeFromString(RunReport.serializer(), text))
            assertFalse("pedro" in text.lowercase())
        }
        // An older run: nothing recorded, nothing said.
        val old = RunReports.build(run, events, notes, device, now = 99)
        assertNull(old.strip)
        assertTrue(RunReports.preview(old).none { "Second by second" in it || "menu" in it || "Patches" in it || "guard" in it })
    }

    @Test fun whatSelfHelpChangedGoesWithoutPathsOrSessions() {
        val path = "/data/user/0/xendroid/files/drivers/turnip/libvulkan_freedreno.so"
        val entry = HelpEntry(id = "secret-id", rule = "system-driver", state = State.KEPT, appliedAt = 5, updatedAt = 5,
            change = mapOf(SessionAdvice.DRIVER to Change(path, ""), "GPU|framerate_limit" to Change(null, "30")),
            base = listOf(SessionDigest(runId = "secret-run", startedAt = 0, build = "v", driverLabel = "Turnip", tested = mapOf(SessionAdvice.DRIVER to path))))
        val report = RunReports.build(run, events, notes, device, now = 99, help = GameHelp(titleId = "4D5309C9", device = "d", entries = listOf(entry)))
        assertEquals("(a path)", report.help.single().change.getValue(SessionAdvice.DRIVER).before)
        val json = kotlinx.serialization.json.Json.encodeToString(RunReport.serializer(), report)
        assertTrue(json, listOf("drivers/turnip", "secret-id", "secret-run").none { it in json })
        assertTrue(RunReports.preview(report).any { it == "Self-help changes in this game: 1" })
        assertTrue(RunReports.preview(report).any { "system-driver · kept" in it && "GPU|framerate_limit: global -> 30" in it })
        assertTrue(RunReports.build(run, events, notes, device, now = 99).help.isEmpty())
    }

    @Test fun theHistoryLeavesOutStorageAndProfilesAndHidesPathsAndTheNetwork() {
        val private = mapOf(
            "Storage|content_loose_dirs" to "/storage/emulated/0/Joao Silva/DLC",
            "Storage|content_root_secondary" to "/mnt/media_rw/1A2B/Joao/content",
            "Profiles|profile_slot_0_xuid" to "E03000002B7C4D1A",
            "Network|systemlink_signaling_url" to "https://joao.example.workers.dev",
            "Network|systemlink_relay" to "relay.joao.net:30740",
            "Network|systemlink_stun_server" to "stun.joao.net:19302",
            "Network|systemlink_peers" to "joao-pc, casa.joao.net",
            "Network|systemlink_room" to "JOAOHOUSE",
            "Live|api_address" to "https://api.joao.net/",
            "Live|api_list" to "api.joao.net,backup.joao.net",
            "General|some_folder" to "/mnt/media_rw/1A2B/Joao Silva/x",
            "General|a_windows_one" to "C:\\Joao\\x",
            "GPU|framerate_limit" to "30",
        )
        val entry = HelpEntry(id = "i", rule = "reset-game", state = State.KEPT, appliedAt = 5, updatedAt = 5,
            change = private.mapValues { Change(before = it.value, wrote = null, globalBefore = it.value) },
            kept = listOf("Storage|content_loose_dirs", "GPU|framerate_limit"), toGlobal = listOf("Profiles|profile_slot_0_xuid"))
        // The core's own list of the session has the network's too (it leaves out only Storage and Profiles, and the paths).
        val said = run.copy(changedSettings = private.filterKeys { "Network" in it || "Live" in it }.map { "${it.key} = ${it.value}" } + "GPU|framerate_limit = 30")
        val report = RunReports.build(said, events, notes, device, now = 99,
            help = GameHelp(titleId = "4D5309C9", device = "d", entries = listOf(entry)))
        assertTrue("Network|systemlink_room = (hidden)" in report.run.changedSettings!! && "GPU|framerate_limit = 30" in report.run.changedSettings!!)
        val shared = report.help.single()
        val text = Json.encodeToString(RunReport.serializer(), report) + RunReports.preview(report).joinToString("\n")
        for (leak in listOf("Joao", "joao", "JOAO", "media_rw", "content_", "profile_slot", "E03000002B7C4D1A")) {
            assertFalse("$leak in $text", leak in text)
        }
        assertEquals("30", shared.change.getValue("GPU|framerate_limit").before)
        assertEquals("(a path)", shared.change.getValue("General|some_folder").before)
        assertEquals("(a path)", shared.change.getValue("General|a_windows_one").globalBefore)
        assertEquals("(hidden)", shared.change.getValue("Network|systemlink_room").before)
        assertNull(shared.change.getValue("Network|systemlink_room").wrote)         // "back to global" is still said
        assertEquals(listOf("GPU|framerate_limit"), shared.kept)
        assertTrue(shared.toGlobal.isEmpty())
    }
}
