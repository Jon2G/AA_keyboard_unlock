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
                if (!signalActive()) return
                val expected = param.args.getOrNull(0) as? Int ?: return
                when (expected) {
                    SENSOR_TYPE_DRIVING_STATUS -> clearDrivingStatusBytes(param.thisObject)
                    SENSOR_TYPE_CAR_SPEED -> zeroSpeedFloats(param.thisObject)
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
                if (!signalActive()) return
                val value = param.result as? Int ?: return
                if (value != 0) {
                    ModuleLog.gearhead(
                        "GH-SENSOR-011",
                        "CarUxRestrictions.getActiveRestrictions() $value -> 0",
                        always = true,
                    )
                    param.result = 0
                }
            }
        })
        ModuleLog.gearhead("GH-SENSOR-011", "hooked CarUxRestrictions.getActiveRestrictions", always = true)
        return 1
    }

    private fun clearDrivingStatusBytes(event: Any?) {
        event ?: return
        val bytes = runCatching { Reflect.getObjectField(event, "e") as? ByteArray }.getOrNull()
            ?: return
        if (bytes.isEmpty()) return
        val original = bytes[0].toInt() and 0xff
        if (original == 0) return
        val kbdLocked = (original and 0x02) != 0
        val cfgLocked = (original and 0x08) != 0
        bytes[0] = 0
        ModuleLog.gearhead(
            "GH-SENSOR-011",
            "orig=0x${original.toString(16)} cleared=0x0 kbdBit=$kbdLocked cfgBit=$cfgLocked via=CarSensorEvent",
            always = true,
        )
    }

    private fun zeroSpeedFloats(event: Any?) {
        event ?: return
        // CarSensorEvent float payload field is also named "e" on some builds for bytes;
        // speed uses float array — try common field names without version tables.
        for (fieldName in listOf("f", "d", "c", "b")) {
            val floats = runCatching {
                Reflect.getObjectField(event, fieldName) as? FloatArray
            }.getOrNull() ?: continue
            if (floats.isNotEmpty() && floats[0] != 0f) {
                ModuleLog.gearhead(
                    "GH-SENSOR-002",
                    "CarSensorEvent speed ${floats[0]} -> 0 via=field.$fieldName",
                    always = true,
                )
                floats[0] = 0f
                return
            }
        }
    }
}
