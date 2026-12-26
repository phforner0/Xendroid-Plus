package xendroid.compose.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xendroid.compose.driver.DriverIdentity

/** Whose code a native crash was in, from frames as the platform and the core write them. */
class CrashOriginTest {
    private fun driver(library: String) = DriverIdentity(vendorId = "0x5143", deviceId = "0x44050000", driverVersion = "1",
        api = "1.3", uuid = "00", loader = "custom", library = library)

    private fun crash(vararg files: String, reason: String = "native crash", library: String = "libvulkan_freedreno.so") =
        SessionRun(runId = "r1", state = RunState.FAILED, launchSource = "library", gamePath = "/g.iso", buildVersion = "v1", pid = 1,
            startedAt = 0, lastSeenAt = 60_000, endReason = reason, driver = driver(library),
            nativeBacktrace = files.takeIf { it.isNotEmpty() }?.let {
                NativeBacktrace(frames = it.mapIndexed { i, file -> "#%02d pc %016x  %s".format(i, 0x1a2b3c + i, file) })
            })

    @Test fun aCrashInsideTheEmulatorIsNotTheDrivers() {
        assertEquals(CrashOrigin.EMULATOR, CrashOrigin.of(crash(
            "libe.so (_ZN2xe3gpu6vulkan23VulkanCommandProcessor13IssueDrawEv+40) (BuildId: deadbeefcafe)",
            "libvulkan_freedreno.so (tu_CmdDraw+4)")))
        // A library mapped straight from the APK.
        assertEquals(CrashOrigin.EMULATOR, CrashOrigin.of(crash("base.apk!libe.so (offset 0x4000) (xe::Foo+4)")))
    }

    @Test fun theLibrariesEveryoneCallsAreSkipped() {
        assertEquals(CrashOrigin.EMULATOR, CrashOrigin.of(crash("libc.so (abort+168)", "libc++_shared.so (_ZSt9terminatev+8)",
            "linker64 (__dl_x+4)", "[vdso] (__kernel_clock_gettime+4)", "libe.so (_ZN2xe10FatalErrorEv+40)")))
        assertEquals(CrashOrigin.DRIVER, CrashOrigin.of(crash("libc.so (__memcpy_aarch64_simd+200)", "libvulkan_freedreno.so (tu_x+4)", "libe.so")))
        assertEquals(CrashOrigin.UNKNOWN, CrashOrigin.of(crash("libc.so (abort+168)", "(1 more frame)")))
    }

    @Test fun driversAreKnownByTheirLibraries() {
        for (file in listOf("vulkan.adreno.so (!!!0000!17412be581!+40) (BuildId: 2240af97)", "libgsl.so (ioctl_kgsl+4)", "libllvm-glnext.so",
            "libGLES_mali.so", "libvulkan.so (deleted) (x+4)", "libvulkan_freedreno.so")) {
            assertEquals(file, CrashOrigin.DRIVER, CrashOrigin.of(crash(file, library = "")))
        }
        // The installed one goes by whatever name its package gave it.
        assertEquals(CrashOrigin.DRIVER, CrashOrigin.of(crash("my_turnip.so (x+4)", library = "my_turnip.so")))
        assertEquals(CrashOrigin.UNKNOWN, CrashOrigin.of(crash("my_turnip.so (x+4)", library = "")))
    }

    @Test fun theGamesOwnCodeIsNeitherTheDriversNorTheCores() {
        // The names the code cache had in stored tombstones and ANR traces, with their last component only.
        for (file in listOf("memfd:xenia_code_cache_71318475488210 (deleted)", "xenia_code_cache_47219331075 (deleted)",
            "memfd:xenia_jit (deleted)", "[anon:xenia-code-cache]", "<anonymous:7a3c5f1000>")) {
            assertEquals(file, CrashOrigin.GUEST_CODE, CrashOrigin.of(crash(file, "libe.so (_ZN2xe3cpu9ProcessorEv+4)")))
        }
    }

    @Test fun aNamedMappingOrAJavaFrameSaysNothing() {
        for (file in listOf("[anon_shmem:dalvik-jit-code-cache] (offset 0x2000000) (a.b.c+12)", "memfd:jit-cache (deleted)",
            "[anon:scudo:primary]", "[anon:stack_and_tls:26618]", "libart.so (nterp_helper+4)")) {
            assertEquals(file, CrashOrigin.UNKNOWN, CrashOrigin.of(crash(file, "libe.so")))
        }
    }

    @Test fun aJumpToNullIsTheCallers() {
        val run = crash("libvulkan_freedreno.so (tu_x+4)").copy(nativeBacktrace = NativeBacktrace(frames = listOf(
            "#00 pc 0000000000000000  <unknown>", "#01 pc 00000000001a2b3c  libvulkan_freedreno.so (tu_x+4)")))
        assertEquals(CrashOrigin.DRIVER, CrashOrigin.of(run))
        assertEquals(CrashOrigin.UNKNOWN, CrashOrigin.of(run.copy(nativeBacktrace = NativeBacktrace(frames = listOf("#00 pc 0000000000000000  <unknown>")))))
    }

    /** The game's translated code is always mapped: an address in no mapping is a broken pointer, whoever followed it. */
    @Test fun aJumpToNowhereIsTheCallers() {
        assertEquals(CrashOrigin.DRIVER, CrashOrigin.of(crash("<unknown>", "libvulkan_freedreno.so (tu_CmdDraw+40)")))
        assertEquals(CrashOrigin.GUEST_CODE, CrashOrigin.of(crash("<unknown>", "memfd:xenia_code_cache_1 (deleted)", "libe.so")))
        assertEquals(CrashOrigin.UNKNOWN, CrashOrigin.of(crash("<unknown>")))
    }

    @Test fun whatTheStackSaysOfAnUnknownOrigin() {
        assertEquals(false, CrashOrigin.elsewhere(crash()))
        assertEquals(false, CrashOrigin.elsewhere(crash("libc.so (abort+168)", "<unknown>")))
        assertEquals(false, CrashOrigin.elsewhere(crash("libe.so (x+4)")))
        assertEquals(true, CrashOrigin.elsewhere(crash("libart.so (nterp_helper+4)")))
        assertEquals(true, CrashOrigin.elsewhere(crash("libc.so (scudo::die()+4)", "libe.so (x+4)")))
        assertEquals(true, CrashOrigin.outOfMemory(crash("libc.so (scudo::die()+4)", "libc.so (scudo::reportMapError(unsigned long)+4)")))
        assertEquals(false, CrashOrigin.outOfMemory(crash("libc.so (scudo::die()+4)", "libc.so (scudo::reportHeaderCorruption(void*)+4)")))
        assertEquals("the driver's own word is not the allocator's", false, CrashOrigin.outOfMemory(crash("libvulkan_freedreno.so (reportOutOfMemory+4)")))
    }

    /** Two stored crashes ("Scudo ERROR: internal map failure (NO MEMORY)"): memory had run out, whoever asked for some. */
    @Test fun anAllocatorThatGaveUpDoesNotBlameWhoAsked() {
        val asked = "libvulkan_freedreno.so (BuildId: 4aee6037cf9e1d7a)"
        assertEquals(CrashOrigin.UNKNOWN, CrashOrigin.of(crash("libc.so (abort+168)", "libc.so (scudo::die()+12)",
            "libc.so (scudo::dieOnMapUnmapError(unsigned long)+100)", "libc.so (scudo_malloc+40)", "libc.so (malloc+40)", asked)))
        assertEquals(CrashOrigin.UNKNOWN, CrashOrigin.of(crash("linker64 (__dl_abort+172)",
            "linker64 (__dl__ZN15BionicAllocator10alloc_mmapEmm+528)", asked)))
        // Without function names, by what it said.
        val named = crash("libc.so", asked)
        assertEquals(CrashOrigin.DRIVER, CrashOrigin.of(named))
        assertEquals(CrashOrigin.UNKNOWN, CrashOrigin.of(named.copy(nativeBacktrace = named.nativeBacktrace!!.copy(
            abortMessage = "Scudo ERROR: internal map failure (NO MEMORY) requesting 72KB"))))
    }

    /** Android 10 and 11 give no tombstone: there is only the core's line (xe_crash_record.cpp). */
    @Test fun withoutABacktraceTheCoresLineCounts() {
        val line = "native crash: SIGSEGV (SEGV_MAPERR) at 0x0000000000000010, thread 'GPU Commands', pc "
        assertEquals(CrashOrigin.EMULATOR, CrashOrigin.of(crash(reason = line + "libe.so+0x1a2b3c")))
        assertEquals(CrashOrigin.UNKNOWN, CrashOrigin.of(crash(reason = line + "0x7a3c5f1234")))
        assertEquals(CrashOrigin.UNKNOWN, CrashOrigin.of(crash()))
    }

    @Test fun whatIsNotANativeCrashHasNoOrigin() {
        for (reason in listOf("not responding (ANR)", "Java crash", GpuLossReport.REASON, "launch C000000F")) {
            assertNull(reason, CrashOrigin.of(crash(reason = reason)))
        }
    }
}
