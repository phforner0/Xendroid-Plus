package xendroid.compose.sessions

/**
 * Whose code a native crash was in: the first frame of the crashing thread that is not of a
 * library everyone calls. Where it fell, not whose fault it is: a driver may fall on a bad
 * request of the emulator's.
 */
enum class CrashOrigin {
    DRIVER,
    EMULATOR,
    /** The game's own code, as the emulator translated it. */
    GUEST_CODE,
    UNKNOWN;

    companion object {
        /** Null when [run] did not end in a native crash. */
        fun of(run: SessionRun): CrashOrigin? {
            val reason = run.endReason.orEmpty()
            if (run.nativeBacktrace == null && !reason.startsWith(NATIVE_CRASH, ignoreCase = true)) return null
            // No tombstone (Android 10 and 11): the core's own line names no library but its own.
            return ofStack(run) ?: if (OWN_PC in reason) EMULATOR else UNKNOWN
        }

        /** [UNKNOWN], but the phone did say where: in neither the emulator, the driver nor the game. */
        fun elsewhere(run: SessionRun): Boolean = ofStack(run) == UNKNOWN

        /** The memory allocator gave up for lack of memory, by its message or by the function it died in. */
        fun outOfMemory(run: SessionRun): Boolean {
            val trace = run.nativeBacktrace ?: return false
            return trace.abortMessage?.let { it.startsWith(SCUDO_SAID) && NO_MEMORY.containsMatchIn(it) } == true ||
                trace.frames.any { line -> ALLOCATORS.any { it in line } && NO_MEMORY_IN.any { it in line } }
        }

        /** Null when no frame of the crash says anything. */
        private fun ofStack(run: SessionRun): CrashOrigin? {
            if (run.nativeBacktrace?.abortMessage?.startsWith(SCUDO_SAID) == true) return UNKNOWN
            for (line in run.nativeBacktrace?.frames.orEmpty()) {
                // The allocator gave up (no memory left, or a heap someone else broke): the caller only asked for some.
                if (ALLOCATORS.any { it in line }) return UNKNOWN
                val file = FRAME.find(line)?.groupValues?.get(1) ?: continue
                return ofFile(file, run.driver?.library.orEmpty()) ?: continue
            }
            return null
        }

        /** Null for a frame that says nothing: the next one is its caller. */
        private fun ofFile(text: String, driver: String): CrashOrigin? {
            // "libe.so (function+40) (BuildId: …)", "memfd:name (deleted)", "base.apk!libe.so (offset 0x4000)".
            val file = text.substringBefore(" (").substringAfterLast('!').trim()
            return when {
                file == "libc.so" || file.startsWith("libc++") || file.startsWith("linker") || file.startsWith("[vdso") -> null
                // A call through a null or broken pointer: the game's own code is always in a mapping.
                file == NOWHERE -> null
                driver.isNotBlank() && file == driver -> DRIVER
                file == "libe.so" -> EMULATOR
                DRIVER_FILE.containsMatchIn(file) -> DRIVER
                // A mapping named for someone else (the Java runtime's, the heap, a stack) is not the game's.
                GUEST_FILE.containsMatchIn(file) || file.startsWith("<anonymous") -> GUEST_CODE
                else -> UNKNOWN
            }
        }

        private const val NATIVE_CRASH = "native crash"
        /** How xe_crash_record.cpp writes a pc inside the emulator's library. */
        private const val OWN_PC = ", pc libe.so+"
        /** What [Tombstones] writes for a frame in no mapping. */
        private const val NOWHERE = "<unknown>"
        /** Android's, in libc and in the linker, by their function names. */
        private val ALLOCATORS = listOf("scudo", "BionicAllocator")
        private const val SCUDO_SAID = "Scudo ERROR"
        private val NO_MEMORY = Regex("map failure|out of memory|no memory", RegexOption.IGNORE_CASE)
        /** Where they die without memory; the other ways to die there are a broken heap. */
        private val NO_MEMORY_IN = listOf("reportMapError", "dieOnMapUnmapError", "reportOutOfMemory", "alloc_mmap")
        private val FRAME = Regex("^#\\d+ pc [0-9a-f]+ +(.+)$")
        private val DRIVER_FILE = Regex("^(libvulkan.*|vulkan\\..+\\.so|libgsl.*|libllvm-.*|libGLES_mali.*)$")
        /** The code cache's file (code_cache_base.h), or the name memory_posix.cc gives one without a name. */
        private val GUEST_FILE = Regex("xenia[_-](code[_-]cache|jit)")
    }
}
