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
            val frames = run.nativeBacktrace?.frames.orEmpty()
            if (run.nativeBacktrace == null && !reason.startsWith(NATIVE_CRASH, ignoreCase = true)) return null
            if (run.nativeBacktrace?.abortMessage?.startsWith("Scudo ERROR") == true) return UNKNOWN
            for (line in frames) {
                // The allocator gave up (no memory left, or a heap someone else broke): the caller only asked for some.
                if (ALLOCATORS.any { it in line }) return UNKNOWN
                val (pc, file) = FRAME.find(line)?.destructured ?: continue
                return ofFile(pc.toULongOrNull(16) ?: 0u, file, run.driver?.library.orEmpty()) ?: continue
            }
            // No tombstone (Android 10 and 11): the core's own line names no library but its own.
            return if (OWN_PC in reason) EMULATOR else UNKNOWN
        }

        /** Null for a frame that says nothing: the next one is its caller. */
        private fun ofFile(pc: ULong, text: String, driver: String): CrashOrigin? {
            // "libe.so (function+40) (BuildId: …)", "memfd:name (deleted)", "base.apk!libe.so (offset 0x4000)".
            val file = text.substringBefore(" (").substringAfterLast('!').trim()
            return when {
                file == "libc.so" || file.startsWith("libc++") || file.startsWith("linker") || file.startsWith("[vdso") -> null
                // A call through a null pointer.
                file == NOWHERE && pc < FIRST_PAGE -> null
                driver.isNotBlank() && file == driver -> DRIVER
                file == "libe.so" -> EMULATOR
                DRIVER_FILE.containsMatchIn(file) -> DRIVER
                // A mapping named for someone else (the Java runtime's, the heap, a stack) is not the game's.
                GUEST_FILE.containsMatchIn(file) || file == NOWHERE || file.startsWith("<anonymous") -> GUEST_CODE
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
        private const val FIRST_PAGE = 0x1000u
        private val FRAME = Regex("^#\\d+ pc ([0-9a-f]+) +(.+)$")
        private val DRIVER_FILE = Regex("^(libvulkan.*|vulkan\\..+\\.so|libgsl.*|libllvm-.*|libGLES_mali.*)$")
        /** The code cache's file (code_cache_base.h), or the name memory_posix.cc gives one without a name. */
        private val GUEST_FILE = Regex("xenia[_-](code[_-]cache|jit)")
    }
}
