package com.jon2g.aa_keyboard_unlock.hooks

import com.jon2g.aa_keyboard_unlock.ModuleLog

/**
 * Phase timings for module install / discovery (debug and logging APKs only).
 * This file is compiled only for the `debug` and `logging` build types — not release.
 */
object StartupProfiler {
    private val noop = Session(ModuleLog.Process.MAPS, "", active = false)

    private val currentSession = ThreadLocal<Session>()

    class Session internal constructor(
        val process: ModuleLog.Process,
        val processName: String,
        private val active: Boolean,
    ) {
        private val startNs = System.nanoTime()
        private val phaseMs = linkedMapOf<String, Long>()

        var cacheResult: String = "unknown"
        var retry: String = "no"
        var enrichFastPath: Boolean = false

        fun <T> phase(name: String, block: () -> T): T {
            if (!active) return block()
            val t0 = System.nanoTime()
            return try {
                block()
            } finally {
                val ms = (System.nanoTime() - t0) / 1_000_000
                addPhaseMs(name, ms)
            }
        }

        private fun addPhaseMs(name: String, ms: Long) {
            phaseMs[name] = (phaseMs[name] ?: 0L) + ms
        }

        fun markRetry(kind: String) {
            retry = kind
        }

        internal fun finish() {
            if (!active) return
            val totalMs = (System.nanoTime() - startNs) / 1_000_000
            val eventId = when (process) {
                ModuleLog.Process.MAPS -> "STARTUP-001"
                ModuleLog.Process.GH -> "GH-STARTUP-001"
            }
            val discoverMs = phaseMs["discover_total"]
                ?: ((phaseMs["discover_cache"] ?: 0L) +
                    (phaseMs["discover_scan"] ?: 0L) +
                    (phaseMs["discover_enrich"] ?: 0L))
            val line = buildString {
                append("process=$processName total=${totalMs}ms cache=$cacheResult ")
                append("discover=${discoverMs}ms ")
                append("enrich=${phaseMs["discover_enrich"] ?: 0L}ms ")
                append("scan=${phaseMs["discover_scan"] ?: 0L}ms ")
                append("collect_dex=${phaseMs["discover_collect_dex"] ?: 0L}ms ")
                append("hooks=${phaseMs["hooks_install"] ?: 0L}ms ")
                append("probe=${phaseMs["install_probe"] ?: 0L}ms ")
                append("retry=$retry ")
                append("enrich_fast_path=${if (enrichFastPath) "yes" else "no"}")
            }
            when (process) {
                ModuleLog.Process.MAPS -> ModuleLog.maps(eventId, line, always = true)
                ModuleLog.Process.GH -> ModuleLog.gearhead(eventId, line, always = true)
            }
        }
    }

    fun begin(process: ModuleLog.Process, processName: String): Session {
        val session = Session(process, processName, active = true)
        currentSession.set(session)
        return session
    }

    fun current(): Session? = currentSession.get()?.takeIf { it !== noop }

    fun finish(session: Session) {
        if (session !== noop) {
            session.finish()
        }
        if (currentSession.get() === session) {
            currentSession.remove()
        }
    }
}
