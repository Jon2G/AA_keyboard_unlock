package com.jon2g.aa_keyboard_unlock.hooks

import com.jon2g.aa_keyboard_unlock.ModuleLog
import com.jon2g.aa_keyboard_unlock.prefs.ModulePrefs
import com.jon2g.aa_keyboard_unlock.xposed.HookChains
import com.jon2g.aa_keyboard_unlock.xposed.HookContext
import com.jon2g.aa_keyboard_unlock.xposed.HookParam
import com.jon2g.aa_keyboard_unlock.xposed.MethodHook
import com.jon2g.aa_keyboard_unlock.xposed.Reflect
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Modifier

/**
 * Gearhead-process **driving-signal** hooks on stable FQCNs (not R8 short names).
 *
 * Complements shape-discovered sensor callbacks: clears type 11 / zeros type 2 on
 * GMS [CarSensorEvent] and zeroes [CarUxRestrictions] so Car Apps (GameSnacks, etc.)
 * see “not moving / keyboard allowed” even when obfuscated callback discovery drifts.
 */
object GearheadDrivingSignalHooks {
    private const val SENSOR_TYPE_CAR_SPEED = 2
    private const val SENSOR_TYPE_DRIVING_STATUS = 11
    private const val CAR_SENSOR_EVENT = "com.google.android.gms.car.CarSensorEvent"

    @Volatile
    private var installed = false

    fun install(ctx: HookContext, xposed: XposedInterface) {
        if (installed) return
        installed = true
        var hooked = 0
        hooked += hookCarSensorEventValidate(ctx, xposed)
        hooked += hookCarUxRestrictions(ctx, xposed)
        ModuleLog.gearhead(
            "GH-SENSOR-011",
            "stable FQCN signal hooks installed count=$hooked process=${ctx.processName}",
            always = true,
        )
    }

    private fun signalActive(): Boolean = ModulePrefs.isEnabled()

    private fun hookCarSensorEventValidate(ctx: HookContext, xposed: XposedInterface): Int {
        val clazz = Reflect.findClassIfExists(CAR_SENSOR_EVENT, ctx.classLoader) ?: run {
            ModuleLog.gearhead("GH-SENSOR-011", "WARN $CAR_SENSOR_EVENT not in gearhead CL", always = true)
            return 0
        }
        // Prefer historical e(int); fall back to any void(int) validate-shaped method (GMS renames).
        val method = clazz.declaredMethods.firstOrNull {
            it.name == "e" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.returnType == Void.TYPE
        } ?: clazz.declaredMethods.firstOrNull {
            it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.returnType == Void.TYPE &&
                !Modifier.isStatic(it.modifiers)
        } ?: run {
            ModuleLog.gearhead(
                "GH-SENSOR-011",
                "WARN CarSensorEvent void(int) validate missing methods=" +
                    clazz.declaredMethods.joinToString { "${it.name}/${it.parameterCount}" },
                always = true,
            )
            return 0
        }
        method.isAccessible = true
        HookChains.hookMethod(xposed, method, object : MethodHook() {
            override fun beforeHookedMethod(param: HookParam) {
                val expected = param.args.getOrNull(0) as? Int ?: return
                val diagActive = GearheadSensorDiagnostic.isActive()
                val event = param.thisObject
                val floats = extractFloats(event)
                val bytes = extractBytes(event)
                val preFloats = if (diagActive) floats?.copyOf() else null
                val preBytes = if (diagActive) bytes?.copyOf() else null
                val policy = GearheadSensorNormalizer.Policy.fromPrefs()
                val result = GearheadSensorNormalizer.normalize(expected, floats, bytes, policy)
                if (result.mutated) {
                    val eventId = when (expected) {
                        GearheadSensorNormalizer.SENSOR_TYPE_CAR_SPEED -> "GH-SENSOR-002"
                        GearheadSensorNormalizer.SENSOR_TYPE_PARKING_BRAKE -> "GH-SENSOR-006"
                        GearheadSensorNormalizer.SENSOR_TYPE_GEAR -> "GH-SENSOR-007"
                        GearheadSensorNormalizer.SENSOR_TYPE_DRIVING_STATUS -> "GH-SENSOR-011"
                        else -> "GH-SENSOR"
                    }
                    ModuleLog.gearhead(eventId, "${result.detail} via=CarSensorEvent", always = true)
                }
                if (diagActive) {
                    GearheadSensorDiagnostic.recordCallbackEvent(
                        via = "CarSensorEvent.${method.name}",
                        rawId = expected,
                        moduleEnabled = policy.keyboardEnabled,
                        preFloats = preFloats,
                        preBytes = preBytes,
                        postFloats = floats,
                        postBytes = bytes,
                    )
                }
            }
        })
        ModuleLog.gearhead("GH-SENSOR-011", "hooked CarSensorEvent.e(int) (stable)", always = true)
        return 1
    }

    private fun hookCarUxRestrictions(ctx: HookContext, xposed: XposedInterface): Int {
        val clazz = Reflect.findClassIfExists(
            "android.car.drivingstate.CarUxRestrictions",
            ctx.classLoader,
        ) ?: return 0
        val method = clazz.declaredMethods.firstOrNull {
            it.name == "getActiveRestrictions" &&
                it.parameterCount == 0 &&
                it.returnType == Int::class.javaPrimitiveType
        } ?: return 0
        method.isAccessible = true
        HookChains.hookMethod(xposed, method, object : MethodHook() {
            override fun afterHookedMethod(param: HookParam) {
                val value = param.result as? Int ?: return
                val enabled = signalActive()
                if (enabled && value != 0) {
                    ModuleLog.gearhead(
                        "GH-SENSOR-011",
                        "CarUxRestrictions.getActiveRestrictions() $value -> 0",
                        always = true,
                    )
                    param.result = 0
                }
                GearheadSensorDiagnostic.recordConsumer(
                    "CarUxRestrictions.getActiveRestrictions",
                    "enabled=$enabled orig=$value out=${param.result}",
                )
            }
        })
        ModuleLog.gearhead("GH-SENSOR-011", "hooked CarUxRestrictions.getActiveRestrictions", always = true)
        return 1
    }

    private fun extractBytes(event: Any?): ByteArray? {
        event ?: return null
        return runCatching { Reflect.getObjectField(event, "e") as? ByteArray }.getOrNull()
    }

    private fun extractFloats(event: Any?): FloatArray? {
        event ?: return null
        for (fieldName in listOf("d", "f", "c", "b")) {
            val floats = runCatching {
                Reflect.getObjectField(event, fieldName) as? FloatArray
            }.getOrNull()
            if (floats != null) return floats
        }
        return null
    }
}
