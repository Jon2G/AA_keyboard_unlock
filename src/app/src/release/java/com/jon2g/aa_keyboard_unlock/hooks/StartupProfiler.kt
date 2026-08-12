package com.jon2g.aa_keyboard_unlock.hooks

import com.jon2g.aa_keyboard_unlock.ModuleLog

/** Release no-op stub (`src/release/java`). Real profiler is in `src/debug/java` only. */
object StartupProfiler {
    class Session(
        val process: ModuleLog.Process,
        val processName: String,
    ) {
        var cacheResult: String = "unknown"
        var retry: String = "no"
        var enrichFastPath: Boolean = false

        fun <T> phase(name: String, block: () -> T): T = block()

        fun markRetry(kind: String) {}

        internal fun finish() {}
    }

    private val noop = Session(ModuleLog.Process.MAPS, "")

    fun begin(process: ModuleLog.Process, processName: String): Session = noop

    fun current(): Session? = null

    fun finish(@Suppress("UNUSED_PARAMETER") session: Session) {}
}
