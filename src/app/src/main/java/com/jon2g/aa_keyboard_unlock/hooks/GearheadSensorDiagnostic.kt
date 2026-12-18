package com.jon2g.aa_keyboard_unlock.hooks

import android.os.SystemClock
import com.jon2g.aa_keyboard_unlock.BuildConfig
import com.jon2g.aa_keyboard_unlock.ModuleLog
import com.jon2g.aa_keyboard_unlock.prefs.ModulePrefs
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Log-only sensor ingress diagnostic (Phase 1 / #4).
 *
 * Strictly read-only: records raw numeric sensor IDs, process name, hook-attach relative
 * timing, pre/post values, and downstream consumer snapshots without introducing any new
 * spoofing mutations. Active only when BuildConfig.MODULE_DEBUG && sensor_diagnostic=true.
 */
object GearheadSensorDiagnostic {
    private const val SENSOR_TYPE_LOCATION = 10
    private const val LOCATION_BIT_HAS_SPEED = 0x10
    private const val LOCATION_SPEED_FLOAT_INDEX = 4
    private const val HEARTBEAT_MS = 5_000L
    private const val MAX_LOGGED_ELEMENTS = 4

    @Volatile
    private var hookInstallElapsedMs: Long = -1L

    @Volatile
    private var processName: String = ""

    private data class EmitRecord(
        val signature: String,
        val lastEmitMs: Long,
        val suppressedCount: Int = 0,
    )

    private val emitCache = ConcurrentHashMap<String, EmitRecord>()

    fun isActive(): Boolean = BuildConfig.MODULE_DEBUG && ModulePrefs.isSensorDiagnosticEnabled()

    fun beginInstall(proc: String) {
        processName = proc
        if (hookInstallElapsedMs < 0L) {
            hookInstallElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    fun markInstall(proc: String, summary: String) {
        beginInstall(proc)
        if (!isActive()) return
        ModuleLog.gearhead(
            "GH-DIAG-INIT",
            "proc=$proc enabled=${ModulePrefs.isEnabled()} $summary",
            always = true,
        )
    }

    fun recordCallbackEvent(
        via: String,
        rawId: Int,
        moduleEnabled: Boolean,
        preFloats: FloatArray?,
        preBytes: ByteArray?,
        postFloats: FloatArray?,
        postBytes: ByteArray?,
    ) {
        if (!isActive()) return
        val nowMs = SystemClock.elapsedRealtime()
        val pre = formatPayload(rawId, preFloats, preBytes)
        val post = formatPayload(rawId, postFloats, postBytes)
        val mutated = pre != post
        val signature = "en=$moduleEnabled|pre=$pre|post=$post"
        val decision = checkEmit("cb:$via:$rawId", signature, nowMs)
        if (!decision.emit) return
        val tRelMs = if (hookInstallElapsedMs >= 0L) nowMs - hookInstallElapsedMs else -1L
        val sup = if (decision.suppressed > 0) " sup=${decision.suppressed}" else ""
        ModuleLog.gearhead(
            "GH-DIAG-SENSOR",
            "tRelMs=$tRelMs proc=$processName via=$via rawId=$rawId enabled=$moduleEnabled " +
                "mutated=$mutated pre=($pre) post=($post)$sup",
            always = true,
        )
    }

    fun recordConsumer(consumer: String, detail: String) {
        if (!isActive()) return
        val nowMs = SystemClock.elapsedRealtime()
        val decision = checkEmit("consumer:$consumer", detail, nowMs)
        if (!decision.emit) return
        val tRelMs = if (hookInstallElapsedMs >= 0L) nowMs - hookInstallElapsedMs else -1L
        val sup = if (decision.suppressed > 0) " sup=${decision.suppressed}" else ""
        ModuleLog.gearhead(
            "GH-DIAG-CONSUMER",
            "tRelMs=$tRelMs proc=$processName consumer=$consumer $detail$sup",
            always = true,
        )
    }

    internal data class EmitDecision(val emit: Boolean, val suppressed: Int)

    internal fun checkEmit(
        key: String,
        signature: String,
        nowMs: Long,
        heartbeatMs: Long = HEARTBEAT_MS,
    ): EmitDecision {
        val prev = emitCache[key]
        if (prev == null) {
            emitCache[key] = EmitRecord(signature, nowMs, 0)
            return EmitDecision(emit = true, suppressed = 0)
        }
        if (prev.signature != signature || (nowMs - prev.lastEmitMs) >= heartbeatMs) {
            emitCache[key] = EmitRecord(signature, nowMs, 0)
            return EmitDecision(emit = true, suppressed = prev.suppressedCount)
        }
        emitCache[key] = prev.copy(suppressedCount = prev.suppressedCount + 1)
        return EmitDecision(emit = false, suppressed = 0)
    }

    internal fun resetForTest() {
        emitCache.clear()
        hookInstallElapsedMs = -1L
        processName = ""
    }

    /**
     * Format sensor payload safely. Location (rawId=10) is strictly redacted to coarse
     * derived booleans (present, hasSpeed, speedNonZero) — zero coordinates or raw bytes.
     */
    internal fun formatPayload(rawId: Int, floats: FloatArray?, bytes: ByteArray?): String {
        if (rawId == SENSOR_TYPE_LOCATION) {
            val mask = if (bytes != null && bytes.isNotEmpty()) bytes[0].toInt() and 0xff else 0
            val present = mask != 0 || (floats != null && floats.isNotEmpty())
            val hasSpeed = (mask and LOCATION_BIT_HAS_SPEED) != 0
            val speedNonZero = hasSpeed &&
                floats != null &&
                floats.size > LOCATION_SPEED_FLOAT_INDEX &&
                !floats[LOCATION_SPEED_FLOAT_INDEX].isNaN() &&
                abs(floats[LOCATION_SPEED_FLOAT_INDEX]) > 0.01f
            return "locPresent=$present hasSpeed=$hasSpeed speedNonZero=$speedNonZero"
        }

        val bStr = if (bytes == null || bytes.isEmpty()) {
            "[]"
        } else {
            val limit = minOf(bytes.size, MAX_LOGGED_ELEMENTS)
            val items = (0 until limit).joinToString(",") { idx ->
                val v = bytes[idx].toInt() and 0xff
                "0x${v.toString(16)}"
            }
            val suffix = if (bytes.size > limit) ",+${bytes.size - limit}" else ""
            "[$items$suffix]"
        }

        val fStr = if (floats == null || floats.isEmpty()) {
            "[]"
        } else {
            val limit = minOf(floats.size, MAX_LOGGED_ELEMENTS)
            val items = (0 until limit).joinToString(",") { idx ->
                String.format(Locale.US, "%.2f", floats[idx])
            }
            val suffix = if (floats.size > limit) ",+${floats.size - limit}" else ""
            "[$items$suffix]"
        }
        return "b=$bStr f=$fStr"
    }
}
