package com.jon2g.aa_keyboard_unlock.hooks

import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import com.jon2g.aa_keyboard_unlock.BuildConfig
import com.jon2g.aa_keyboard_unlock.MapsNativeIme
import com.jon2g.aa_keyboard_unlock.ModuleLog
import com.jon2g.aa_keyboard_unlock.prefs.ModulePrefs
import com.jon2g.aa_keyboard_unlock.xposed.HookChains
import com.jon2g.aa_keyboard_unlock.xposed.HookContext
import com.jon2g.aa_keyboard_unlock.xposed.HookParam
import com.jon2g.aa_keyboard_unlock.xposed.MethodHook
import com.jon2g.aa_keyboard_unlock.xposed.MethodReplacement
import com.jon2g.aa_keyboard_unlock.xposed.Reflect
import com.jon2g.aa_keyboard_unlock.xposed.declaredMethodsOrEmpty
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Gearhead hooks: spoof parked/driving sensors, unlock stock projection IME, and
 * block Maps search voice so the native projected QWERTY can open (no custom overlay).
 */
object GearheadHooks {
    private const val SENSOR_TYPE_CAR_SPEED = 2
    private const val SENSOR_TYPE_DRIVING_STATUS = 11
    private const val VOICE_SEARCH_TRIGGER_MAPS = 10
    private const val VOICE_SESSION_TYPE_VOICE = 1
    private const val VOICE_SESSION_TYPE_DIRECT_REPLY = 2
    private const val VOICE_SESSION_TYPE_START_TRANSCRIPTION = 3
    private const val VOICE_SESSION_TYPE_TRANSCRIPTION = 6

    @Volatile
    private lateinit var xposed: XposedInterface

    @Volatile
    private var installedForProcess = false

    @Volatile
    private var targets: GearheadSignatureDiscovery.DiscoveredTargets =
        GearheadSignatureDiscovery.DiscoveredTargets()

    @Volatile
    private var activeInputFragment: WeakReference<Any>? = null

    @Volatile
    private var activeImeService: WeakReference<Any>? = null

    @Volatile
    private var mapsSearchBlockUntilMs = 0L

    @Volatile
    private var mapsMicUntilMs = 0L

    @Volatile
    private var micDictationActive = false

    @Volatile
    private var gearheadImeReceiverRegistered = false

    fun install(ctx: HookContext) {
        if (installedForProcess) return
        installedForProcess = true
        xposed = ctx.xposed
        installHooks(ctx)
    }

    private fun installHooks(ctx: HookContext) {
        val profiler = StartupProfiler.begin(ModuleLog.Process.GH, ctx.processName)
        try {
            ModuleLog.install(
                ModuleLog.Process.GH,
                "enabled=${ModulePrefs.isEnabled()} debug=${ModulePrefs.isDebug()} " +
                    "pref=${ModulePrefs.lastPrefSource} build=${BuildConfig.BUILD_TYPE} pkg=${ctx.packageName}"
            )
            targets = profiler.phase("discover_total") {
                GearheadSignatureDiscovery.discover(ctx)
            }
            profiler.cacheResult = if (targets.fromCache) "HIT" else "MISS"
            GearheadSensorDiagnostic.beginInstall(ctx.processName)
            profiler.phase("hooks_install") {
                // Stable FQCN path first (survives R8 renames of qqe/lhs-shaped callbacks).
                GearheadDrivingSignalHooks.install(ctx, xposed)
                hookSensorCallbacks(ctx)
                hookKeyboardForceDisabled(ctx)
                hookLocationManager(ctx)
                hookLocationExtraBools(ctx)
                hookBaseSpeedProvider(ctx)
                hookVideoAppsSupported(ctx)
                hookFusedParkingLiveData(ctx)
                hookParkedAppStop(ctx)
                hookInputMethodFragment(ctx)
                hookParkingAndAssistantSettings(ctx)
                hookCarUiConstraints(ctx)
                hookCarAppKeyboardGate(ctx)
                hookParkedOnlyGate(ctx)
                hookMapsNativeSearchKeyboard(ctx)
                hookGearheadImeRequestReceiver(ctx)
            }
            GearheadSensorDiagnostic.markInstall(
                ctx.processName,
                "sensorCbs=${targets.sensorCallbacks.joinToString(",") { "${it.declaringClass.simpleName}.${it.name}" }} " +
                    "baseSpeed=${targets.baseSpeedUpdateMethod?.declaringClass?.simpleName}.${targets.baseSpeedUpdateMethod?.name} " +
                    "videoSup=${targets.videoAppsSupportedMethod?.declaringClass?.simpleName}.${targets.videoAppsSupportedMethod?.name} " +
                    "locC=${targets.locationParkingState?.declaringClass?.simpleName}.${targets.locationParkingState?.name} " +
                    "fusedLd=${targets.fusedParkingLiveDataClass?.simpleName} " +
                    "parkedStop=${targets.parkedAppStopMethod?.declaringClass?.simpleName}.${targets.parkedAppStopMethod?.name} " +
                    "parkedOnly=${targets.parkedOnlyRestricted?.declaringClass?.simpleName}.${targets.parkedOnlyRestricted?.name}",
            )
            ModuleLog.gearhead(
                "GH-INSTALL",
                "hooks installed for ${ctx.packageName} discoveryCache=${targets.fromCache}",
                always = true
            )
        } finally {
            StartupProfiler.finish(profiler)
        }
    }

    private val sensorSpoofHook = object : MethodHook() {
        override fun beforeHookedMethod(param: HookParam) {
            val args = param.args ?: return
            if (args.size < 4) return

            val sensorType = args[0] as? Int ?: return
            val floats = args[2] as? FloatArray
            val bytes = args[3] as? ByteArray

            val diagActive = GearheadSensorDiagnostic.isActive()
            val preFloats = if (diagActive) floats?.copyOf() else null
            val preBytes = if (diagActive) bytes?.copyOf() else null
            val policy = GearheadSensorNormalizer.Policy.fromPrefs()
            val result = GearheadSensorNormalizer.normalize(sensorType, floats, bytes, policy)

            if (result.mutated) {
                val eventId = when (sensorType) {
                    GearheadSensorNormalizer.SENSOR_TYPE_CAR_SPEED -> "GH-SENSOR-002"
                    GearheadSensorNormalizer.SENSOR_TYPE_PARKING_BRAKE -> "GH-SENSOR-006"
                    GearheadSensorNormalizer.SENSOR_TYPE_GEAR -> "GH-SENSOR-007"
                    GearheadSensorNormalizer.SENSOR_TYPE_DRIVING_STATUS -> "GH-SENSOR-011"
                    else -> "GH-SENSOR"
                }
                ModuleLog.gearhead(
                    eventId,
                    "${result.detail} via=${param.method.declaringClass.simpleName}",
                    always = true,
                )
            } else if (policy.keyboardEnabled && sensorType == SENSOR_TYPE_DRIVING_STATUS && bytes != null && bytes.isNotEmpty()) {
                val original = bytes[0].toInt() and 0xff
                val kbdLocked = (original and GearheadSensorNormalizer.BIT_NO_KEYBOARD_INPUT) != 0
                val cfgLocked = (original and GearheadSensorNormalizer.BIT_NO_CONFIG) != 0
                ModuleLog.gearhead(
                    "GH-SENSOR-011",
                    "orig=0x${original.toString(16)} cleared=0x${original.toString(16)} " +
                        "kbdBit=$kbdLocked cfgBit=$cfgLocked " +
                        "via=${param.method.declaringClass.simpleName}",
                    always = true,
                )
            }

            if (diagActive) {
                GearheadSensorDiagnostic.recordCallbackEvent(
                    via = "cb:${param.method.declaringClass.simpleName}.${param.method.name}",
                    rawId = sensorType,
                    moduleEnabled = policy.keyboardEnabled,
                    preFloats = preFloats,
                    preBytes = preBytes,
                    postFloats = floats,
                    postBytes = bytes,
                )
            }
        }
    }

    private fun hookSensorCallbacks(ctx: HookContext) {
        val methods = targets.sensorCallbacks
        if (methods.isNotEmpty()) {
            for (method in methods) {
                runCatching {
                    HookChains.hookMethod(xposed, method, sensorSpoofHook)
                    log("Hooked sensor ${method.declaringClass.name}.${method.name}")
                }.onFailure {
                    log("Failed sensor ${method.declaringClass.name}.${method.name}: ${it.message}")
                }
            }
            return
        }
        log("WARN no discovered sensor callbacks — skip sensor spoof hooks")
    }

    private fun hookLocationManager(ctx: HookContext) {
        val q = targets.locationKeyboardEnabled
        val s = targets.locationWheelSpeedNonZero
        val f = targets.locationSpeed
        if (q != null) {
            runCatching {
                HookChains.hookMethod(xposed, q, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.result != true) {
                            debug("loc.q() forced true (was ${param.result})")
                            param.result = true
                        }
                    }
                })
                log("Hooked location q (${q.declaringClass.name})")
            }.onFailure { log("Failed loc.q: ${it.message}") }
        } else {
            log("WARN no discovered locationKeyboardEnabled")
        }

        // AA 17.4: lib.s() is UnlimitedPrvdr (parked ∧ type-11 keyboard OK), not "speed ≠ 0".
        // Force true so LocationManager reports unlimited/parked-allowed.
        if (s != null) {
            runCatching {
                HookChains.hookMethod(xposed, s, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.result != true) {
                            debug("loc.s() forced true/unlimited (was ${param.result})")
                            param.result = true
                        }
                    }
                })
                log("Hooked location s/unlimited (${s.declaringClass.name})")
            }.onFailure { log("Failed loc.s: ${it.message}") }
        } else {
            log("WARN no discovered locationWheelSpeedNonZero (lib.s unlimited)")
        }

        val r = targets.locationConfigAllowed
        if (r != null) {
            runCatching {
                HookChains.hookMethod(xposed, r, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled() || !ModulePrefs.isUnlockLauncherParkedAppsEnabled()) return
                        if (param.result != true) {
                            debug("loc.r() forced true (was ${param.result})")
                            param.result = true
                        }
                    }
                })
                log("Hooked location r (${r.declaringClass.name})")
            }.onFailure { log("Failed loc.r: ${it.message}") }
        } else {
            log("WARN no discovered locationConfigAllowed")
        }

        if (f != null) {
            runCatching {
                HookChains.hookMethod(xposed, f, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        val speed = param.result as? Float ?: return
                        if (speed != 0f) {
                            debug("loc.f() speed $speed -> 0")
                            param.result = 0f
                        }
                    }
                })
                log("Hooked location f (${f.declaringClass.name})")
            }.onFailure { log("Failed loc.f: ${it.message}") }
        }
    }

    /** Force remaining LM bools true (covers video-allowed / type-11 bit 0 on AA 18.3). */
    private fun hookLocationExtraBools(@Suppress("UNUSED_PARAMETER") ctx: HookContext) {
        val extras = targets.locationExtraBools
        if (extras.isEmpty()) {
            log("WARN no discovered locationExtraBools (video)")
            return
        }
        for (method in extras) {
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled() || !ModulePrefs.isUnlockVideoParkedOnlyEnabled()) return
                        if (param.result != true) {
                            debug(
                                "loc.extra ${method.declaringClass.simpleName}." +
                                    "${method.name}() forced true (was ${param.result})",
                            )
                            param.result = true
                        }
                    }
                })
                log(
                    "Hooked location extra bool ${method.name}() " +
                        "(${method.declaringClass.name})",
                )
            }.onFailure {
                log("Failed loc.extra ${method.name}: ${it.message}")
            }
        }
    }

    /**
     * GH.BaseSpeedProvider void(Float, long): normalizes speed input to 0f for Gearhead's
     * internal speed-to-parking state machine (covering HU wheel speed, HU car location rawId=10,
     * and phone FusedLocationProvider) without touching raw Location objects used by Maps nav.
     */
    private fun hookBaseSpeedProvider(@Suppress("UNUSED_PARAMETER") ctx: HookContext) {
        val method = targets.baseSpeedUpdateMethod
        if (method == null) {
            log("WARN no discovered baseSpeedUpdateMethod (graceful degrade)")
            return
        }
        runCatching {
            method.isAccessible = true
            HookChains.hookMethod(xposed, method, object : MethodHook() {
                override fun beforeHookedMethod(param: HookParam) {
                    val active = ModulePrefs.isAnyParkedCompositeEnabled()
                    val orig = param.args.getOrNull(0) as? Float
                    if (active && orig != null && orig != 0f) {
                        param.args[0] = 0f
                    }
                    GearheadSensorDiagnostic.recordConsumer(
                        "BaseSpeedProvider.update",
                        "enabled=$active orig=$orig out=${param.args.getOrNull(0)}",
                    )
                }
            })
            log("Hooked BaseSpeedProvider ${method.declaringClass.name}.${method.name}(Float, long)")
        }.onFailure { log("Failed BaseSpeedProvider: ${it.message}") }
    }

    /**
     * CAR.VALIDATOR / AA Settings head-unit video-app eligibility gate:
     * `static boolean *(CarInfo, CarUiInfo, boolean)`.
     * On real head units reporting AA protocol < 6 (non-PDK6), stock Gearhead hides video apps
     * (YouTube) from both the AA launcher and Customize launcher even when parked, while DHU
     * bypasses this check via devHU allowlist. Force true when video unlock is enabled.
     */
    private fun hookVideoAppsSupported(@Suppress("UNUSED_PARAMETER") ctx: HookContext) {
        val method = targets.videoAppsSupportedMethod
        if (method == null) {
            log("WARN no discovered videoAppsSupportedMethod (graceful degrade)")
            return
        }
        runCatching {
            method.isAccessible = true
            HookChains.hookMethod(xposed, method, object : MethodHook() {
                override fun afterHookedMethod(param: HookParam) {
                    val active = ModulePrefs.isEnabled() && ModulePrefs.isUnlockVideoParkedOnlyEnabled()
                    val orig = param.result
                    if (active && orig != true) {
                        param.result = true
                    }
                    GearheadSensorDiagnostic.recordConsumer(
                        "VideoAppsSupported",
                        "enabled=$active orig=$orig out=${param.result}",
                    )
                }
            })
            log("Hooked videoAppsSupported ${method.declaringClass.name}.${method.name}(CarInfo, CarUiInfo, boolean)")
        }.onFailure { log("Failed videoAppsSupported: ${it.message}") }
    }

    /**
     * GH.FusedParkingLD LiveData getValue + setValue/postValue — force Boolean.TRUE so
     * parked-only launcher tiles and YouTube's fused∧video AND succeed without cold-start latch.
     */
    private fun hookFusedParkingLiveData(@Suppress("UNUSED_PARAMETER") ctx: HookContext) {
        val fusedClass = targets.fusedParkingLiveDataClass
        if (fusedClass == null) {
            log("WARN no discovered fusedParkingLiveDataClass")
            return
        }
        // Prefer LiveData getValue shape (fef.e); never Object.clone()/getClass().
        val getValueCandidates = generateSequence(fusedClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethodsOrEmpty().asSequence() }
            .filter {
                it.parameterCount == 0 &&
                    !Modifier.isStatic(it.modifiers) &&
                    !Modifier.isAbstract(it.modifiers) &&
                    it.returnType == Any::class.java &&
                    it.name != "clone" &&
                    it.name != "getClass"
            }
            .toList()
        val getValue = getValueCandidates.firstOrNull { it.name == "e" }
            ?: getValueCandidates.firstOrNull { it.name == "getValue" }
            ?: getValueCandidates.firstOrNull()
        if (getValue == null) {
            log("WARN fusedParkingLD ${fusedClass.name} has no Object getValue/e()")
        } else {
            runCatching {
                getValue.isAccessible = true
                HookChains.hookMethod(xposed, getValue, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        val self = param.thisObject ?: return
                        if (!fusedClass.isInstance(self)) return
                        val orig = param.result
                        val active = ModulePrefs.isAnyParkedCompositeEnabled()
                        if (active && orig != true) {
                            debug(
                                "fusedParking ${fusedClass.simpleName}.${getValue.name}() " +
                                    "forced true (was $orig)",
                            )
                            param.result = java.lang.Boolean.TRUE
                        }
                        GearheadSensorDiagnostic.recordConsumer(
                            "FusedParkingLD.${getValue.name}",
                            "enabled=$active orig=$orig out=${param.result}",
                        )
                    }
                })
                log(
                    "Hooked fused parking LiveData ${fusedClass.name}.${getValue.name}()",
                )
            }.onFailure { log("Failed fusedParkingLD getValue: ${it.message}") }
        }

        // Also normalize LiveData push emissions (setValue / postValue / void(Object)) on fusedClass
        // superclasses so cold-start/observer pushes never latch false when parked composite is active.
        val pushMethods = generateSequence(fusedClass.superclass) { it.superclass }
            .takeWhile { it != Any::class.java }
            .flatMap { it.declaredMethodsOrEmpty().asSequence() }
            .filter {
                !Modifier.isStatic(it.modifiers) &&
                    !Modifier.isAbstract(it.modifiers) &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == Any::class.java &&
                    it.returnType == Void.TYPE
            }
            .toList()
        for (push in pushMethods) {
            runCatching {
                push.isAccessible = true
                HookChains.hookMethod(xposed, push, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        val self = param.thisObject ?: return
                        if (!fusedClass.isInstance(self)) return
                        val orig = param.args.getOrNull(0)
                        if (orig !is Boolean) return
                        val active = ModulePrefs.isAnyParkedCompositeEnabled()
                        if (active && !orig) {
                            param.args[0] = java.lang.Boolean.TRUE
                        }
                        GearheadSensorDiagnostic.recordConsumer(
                            "FusedParkingLD.push.${push.name}",
                            "enabled=$active orig=$orig out=${param.args.getOrNull(0)}",
                        )
                    }
                })
                log("Hooked fused parking LiveData push ${push.declaringClass.name}.${push.name}(Object)")
            }.onFailure { log("Failed fusedParkingLD push ${push.name}: ${it.message}") }
        }
    }

    /** No-op ParkedAppMgr stop observer so isParkedOnly native apps stay open. */
    private fun hookParkedAppStop(@Suppress("UNUSED_PARAMETER") ctx: HookContext) {
        val method = targets.parkedAppStopMethod
        if (method == null) {
            log("WARN no discovered parkedAppStopMethod")
            return
        }
        runCatching {
            HookChains.hookMethod(
                xposed,
                method,
                object : MethodReplacement() {
                    override fun replaceHookedMethod(param: HookParam): Any? {
                        val active = ModulePrefs.isAnyParkedCompositeEnabled()
                        GearheadSensorDiagnostic.recordConsumer(
                            "ParkedAppMgr.stop",
                            "enabled=$active action=${if (active) "skipped" else "orig"}",
                        )
                        if (!active) {
                            return HookChains.invokeOriginal(xposed, param)
                        }
                        debug(
                            "parkedAppStop ${method.declaringClass.simpleName}." +
                                "${method.name}() skipped",
                        )
                        return null
                    }
                },
            )
            log(
                "Hooked ParkedAppMgr stop ${method.declaringClass.name}.${method.name}()",
            )
        }.onFailure { log("Failed parkedAppStop: ${it.message}") }
    }

    private fun hookParkingAndAssistantSettings(ctx: HookContext) {
        val carParked = targets.carParkedValue()
        val parking = targets.locationParkingState
        if (parking != null && carParked != null) {
            runCatching {
                HookChains.hookMethod(xposed, parking, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        val orig = param.result
                        val active = ModulePrefs.isAnyParkedCompositeEnabled()
                        if (active && orig != carParked) {
                            debug(
                                "loc.parking ${parking.name}() forced CAR_PARKED (was $orig)",
                            )
                            param.result = carParked
                        }
                        GearheadSensorDiagnostic.recordConsumer(
                            "LocationManager.parking",
                            "enabled=$active orig=$orig out=${param.result}",
                        )
                    }
                })
                log(
                    "Hooked location parking ${parking.name}() " +
                        "(${parking.declaringClass.name})",
                )
            }.onFailure { log("Failed loc.parking: ${it.message}") }
        } else {
            log(
                "WARN no discovered locationParkingState / CAR_PARKED " +
                    "(parking=${parking != null} carParked=${carParked != null})",
            )
        }

        targets.assistantKeyboardEnabled?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.result != true) {
                            debug("assist.a() forced true (was ${param.result})")
                            param.result = true
                        }
                    }
                })
                log("Hooked assistant keyboard a (${method.declaringClass.name})")
            }.onFailure { log("Failed assist.a: ${it.message}") }
        }

        // Force keyboard-enable callbacks (lha.a(boolean)) when discovered.
        targets.keyboardCallbackInterface?.let { iface ->
            runCatching {
                HookChains.hookAllMethods(xposed, iface, "a", object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.args.getOrNull(0) == false) {
                            debug("kbd callback a() forced true")
                            param.args[0] = true
                        }
                    }
                })
                log("Hooked keyboard callback interface ${iface.name}")
            }.onFailure { log("Failed kbd callback: ${it.message}") }
        }
    }

    private fun hookCarUiConstraints(ctx: HookContext) {
        val a = targets.carUiTouchscreen
        val b = targets.carUiTouchpad
        if (a != null || b != null) {
            for (method in listOfNotNull(a, b)) {
                runCatching {
                    HookChains.hookMethod(xposed, method, object : MethodHook() {
                        override fun beforeHookedMethod(param: HookParam) {
                            debugEntry("carUi.${method.name}()")
                        }

                        override fun afterHookedMethod(param: HookParam) {
                            if (!ModulePrefs.isEnabled()) return
                            if (param.result == true) {
                                debug("carUi.${method.name}() forced false (was true)")
                                param.result = false
                            }
                        }
                    })
                    log("Hooked carUi ${method.declaringClass.name}.${method.name}")
                }.onFailure { log("Failed carUi.${method.name}: ${it.message}") }
            }
            return
        }
        log("WARN no discovered carUi touchscreen/touchpad methods")
    }

    private fun hookCarAppKeyboardGate(ctx: HookContext) {
        hookStaticBooleanGate(
            targets.carAppKeyboardBlocked,
            "carApp blocked",
            "carApp.blocked() forced false (was %s)",
        ) ?: log("WARN no discovered carAppKeyboardBlocked")

        hookStaticBooleanGate(
            targets.carAppHostKeyboardBlocked,
            "carApp host blocked",
            "carAppHost.blocked() forced false (was %s)",
        ) ?: log("WARN no discovered carAppHostKeyboardBlocked")

        targets.carAppConstraintsClass?.let { clazz ->
            runCatching {
                HookChains.hookAllConstructors(xposed, clazz, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        runCatching {
                            Reflect.setBooleanField(param.thisObject, "b", true)
                            val state = Reflect.getObjectField(param.thisObject, "g")
                            if (state != null) {
                                runCatching { Reflect.callMethod(state, "d", true) }
                            }
                            val gij = Reflect.getObjectField(param.thisObject, "h")
                            if (gij != null) {
                                runCatching { Reflect.callMethod(gij, "a", 6) }
                            }
                            debug("carApp constraints init: keyboard state forced true")
                        }
                    }
                })
                log("Hooked carApp constraints ctors (${clazz.name})")
            }.onFailure { log("Failed carApp constraints ctors: ${it.message}") }
        }

        targets.searchHintMethod?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        debugEntry("searchHint.d()")
                        if (!ModulePrefs.isEnabled()) return
                        if (param.args.getOrNull(1) == false) {
                            debug("searchHint.d() isKeyboardAllowed forced true")
                            param.args[1] = true
                        }
                    }
                })
                log("Hooked searchHint (${method.declaringClass.name}.${method.name})")
            }.onFailure { log("Failed searchHint: ${it.message}") }
        }

        targets.keyboardRestrictionCtor?.let { ctor ->
            runCatching {
                HookChains.hookExecutable(xposed, ctor, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.args.size >= 2 && param.args[1] != true) {
                            debug("kbdRestriction isKeyboardAllowed forced true")
                            param.args[1] = true
                        }
                    }
                })
                log("Hooked kbdRestriction ctor (${ctor.declaringClass.name})")
            }.onFailure { log("Failed kbdRestriction ctor: ${it.message}") }
        }

        targets.keyboardRestrictionUpdate?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.args.size >= 2 && param.args[1] != true) {
                            debug("kbdRestriction update forced isKeyboardAllowed=true")
                            param.args[1] = true
                        }
                    }
                })
                log("Hooked kbdRestriction update (${method.declaringClass.name}.${method.name})")
            }.onFailure { log("Failed kbdRestriction update: ${it.message}") }
        } ?: log("WARN no discovered keyboardRestrictionUpdate")

        targets.textFieldCtor?.let { ctor ->
            runCatching {
                HookChains.hookExecutable(xposed, ctor, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.args.size >= 9) {
                            // showKeyboardByDefault=true (idx 2), voiceOnlyEnabled=false (idx 8)
                            if (param.args[8] != false || param.args[2] != true) {
                                debug("textField forced showKeyboard=true voiceOnly=false")
                                param.args[8] = false
                                param.args[2] = true
                            }
                        }
                    }
                })
                log("Hooked textField ctor (${ctor.declaringClass.name})")
            }.onFailure { log("Failed textField ctor: ${it.message}") }
        }
    }

    private fun hookParkedOnlyGate(@Suppress("UNUSED_PARAMETER") ctx: HookContext) {
        val method = targets.parkedOnlyRestricted
        if (method != null) {
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        val orig = param.result
                        val active = ModulePrefs.isAnyParkedCompositeEnabled()
                        if (active && orig == true) {
                            debug("parkedOnly.b() forced false (was true)")
                            param.result = false
                        }
                        GearheadSensorDiagnostic.recordConsumer(
                            "ParkedOnlyGate.${method.name}",
                            "enabled=$active orig=$orig out=${param.result}",
                        )
                    }
                })
                log("Hooked parked-only gate (${method.declaringClass.name}.${method.name})")
            }.onFailure { log("Failed parked-only gate: ${it.message}") }
            return
        }
        log("WARN no discovered parkedOnlyRestricted")
    }

    /**
     * AppDecor can OR type-11 bit 2 back on when phenotype
     * ContentBrowse__keyboard_force_disabled is true (acma.e on 17.4).
     */
    private fun hookKeyboardForceDisabled(@Suppress("UNUSED_PARAMETER") ctx: HookContext) {
        val method = targets.keyboardForceDisabled
        if (method != null) {
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.result == true) {
                            debug("kbdForceDisabled forced false (was true)")
                            param.result = false
                        }
                    }
                })
                log("Hooked keyboard force-disabled (${method.declaringClass.name}.${method.name})")
            }.onFailure { log("Failed keyboard force-disabled: ${it.message}") }
            return
        }
        log("WARN no discovered keyboardForceDisabled (AppDecor phenotype gap may remain)")
    }

    private fun hookStaticBooleanGate(
        method: Method?,
        debugLabel: String,
        forcedLogPattern: String,
    ): Method? {
        method ?: return null
        runCatching {
            HookChains.hookMethod(xposed, method, object : MethodHook() {
                override fun beforeHookedMethod(param: HookParam) {
                    debugEntry(debugLabel)
                }

                override fun afterHookedMethod(param: HookParam) {
                    if (!ModulePrefs.isEnabled()) return
                    if (param.result != false) {
                        debug(forcedLogPattern.format(param.result))
                        param.result = false
                    }
                }
            })
            log("Hooked $debugLabel (${method.declaringClass.name}.${method.name})")
        }.onFailure { log("Failed $debugLabel: ${it.message}") }
        return method
    }

    private fun hookInputMethodFragment(ctx: HookContext) {
        val unlockHook = object : MethodHook() {
            override fun beforeHookedMethod(param: HookParam) {
                if (!ModulePrefs.isEnabled()) return
                val name = param.thisObject?.javaClass?.simpleName ?: return
                debugEntry("$name.d()")
                val locked = Reflect.getBooleanField(param.thisObject, "c")
                Reflect.setBooleanField(param.thisObject, "c", false)
                if (locked) {
                    debug("$name.d() forced c=false (keyboard unlock)")
                }
            }
        }

        targets.imeOnStart?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        activeInputFragment = WeakReference(param.thisObject)
                        debugEntry("ime.onStart()")
                        val locked = Reflect.getBooleanField(param.thisObject, "c")
                        Reflect.setBooleanField(param.thisObject, "c", false)
                        if (locked) {
                            debug("ime.onStart() forced c=false before d()")
                        }
                        runCatching { Reflect.callMethod(param.thisObject, "d") }
                    }
                })
                log("Hooked ime onStart (${method.declaringClass.name})")
            }.onFailure { log("Failed ime onStart: ${it.message}") }
        } ?: log("WARN no discovered imeOnStart")

        if (targets.imeUnlockMethods.isNotEmpty()) {
            for (method in targets.imeUnlockMethods) {
                runCatching {
                    HookChains.hookMethod(xposed, method, unlockHook)
                    log("Hooked ime unlock ${method.declaringClass.name}.${method.name}")
                }.onFailure { log("Failed ime unlock: ${it.message}") }
            }
        } else {
            log("WARN no discovered imeUnlockMethods")
        }

        targets.imeRotaryLockout?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.result == true) {
                            debug("ime.k() forced false (rotary lockout bypass)")
                            param.result = false
                        }
                    }
                })
                log("Hooked ime rotary k (${method.declaringClass.name})")
            }.onFailure { log("Failed ime rotary: ${it.message}") }
        }

        targets.imeStartExternal?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        debugEntry("ime.h() maybeStartExternalKeyboard")
                    }
                })
                log("Hooked ime startExternal (${method.declaringClass.name}.${method.name})")
            }.onFailure { log("Failed ime startExternal: ${it.message}") }
        }

        targets.imeFactory?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.result == null) {
                            log("ime.e() was null — trying concrete fragment")
                            val fallbackClass = targets.imeUnlockMethods.firstOrNull()?.declaringClass
                            if (fallbackClass != null) {
                                param.result = Reflect.newInstance(fallbackClass)
                            }
                        }
                    }
                })
                log("Hooked ime factory (${method.declaringClass.name}.${method.name})")
            }.onFailure { log("Failed ime factory: ${it.message}") }
        }
    }

    /**
     * Maps AA search tap → DemandClientService → demand.k(trigger=10) → voice.
     * Block voice sessions and open stock projected IME — no overlay or broadcasts.
     */
    private fun hookMapsNativeSearchKeyboard(ctx: HookContext) {
        hookProjectedImeCache(ctx)
        hookMapsVoiceSessionBlock(ctx)
        hookMapsSearchDemandOpen(ctx)
        hookDemandMicBypass(ctx)
        hookDemandTranscriptionPassthrough(ctx)
    }

    private fun hookProjectedImeCache(ctx: HookContext) {
        targets.imeCacheMethod?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        activeImeService = WeakReference(param.thisObject)
                        ModuleLog.gearhead(
                            "GH-MAPS-000",
                            "cached active IME service (${param.thisObject?.javaClass?.simpleName})",
                            always = true
                        )
                    }
                })
                log("Hooked ime cache (${method.declaringClass.name}.${method.name})")
            }.onFailure { log("Failed ime cache: ${it.message}") }
            return
        }
        log("WARN no discovered imeCacheMethod")
    }

    private fun hookMapsVoiceSessionBlock(ctx: HookContext) {
        val mapsVoiceTypes = setOf(
            VOICE_SESSION_TYPE_VOICE,
            VOICE_SESSION_TYPE_DIRECT_REPLY,
            VOICE_SESSION_TYPE_TRANSCRIPTION,
            VOICE_SESSION_TYPE_START_TRANSCRIPTION
        )

        targets.voiceTriggerF?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        val trigger = param.args[0] as Int
                        if (trigger != VOICE_SEARCH_TRIGGER_MAPS) return
                        if (micDictationActive || inMapsMicFromHeader()) {
                            ModuleLog.gearhead("GH-MIC-001", "voice.F($trigger) mic passthrough", always = true)
                            return
                        }
                        if (!inMapsSearchVoiceBlock()) return
                        ModuleLog.gearhead(
                            "GH-MAPS-001",
                            "voice.F($trigger) blocked — native keyboard path",
                            always = true
                        )
                        param.result = null
                    }
                })
                log("Hooked voice F (${method.declaringClass.name})")
            }.onFailure { log("Failed voice F: ${it.message}") }
        }

        targets.voiceTriggerG?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        val trigger = param.args[0] as Int
                        if (trigger != VOICE_SEARCH_TRIGGER_MAPS) return
                        if (micDictationActive || inMapsMicFromHeader()) return
                        if (!inMapsSearchVoiceBlock()) return
                        ModuleLog.gearhead("GH-MAPS-001", "voice.G($trigger) blocked Maps voice session", always = true)
                        param.result = null
                    }
                })
                log("Hooked voice G (${method.declaringClass.name})")
            }.onFailure { log("Failed voice G: ${it.message}") }
        }

        targets.voiceSessionStart?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        val config = param.args[0] ?: return
                        val sessionType = Reflect.getIntField(config, "a")
                        val trigger = Reflect.getIntField(config, "f")
                        if (micDictationActive || inMapsMicFromHeader()) return
                        val mapsTapBlock = inMapsSearchVoiceBlock()
                        if ((mapsTapBlock || trigger == VOICE_SEARCH_TRIGGER_MAPS) &&
                            sessionType in mapsVoiceTypes
                        ) {
                            ModuleLog.gearhead(
                                "GH-MAPS-001",
                                "voice.session blocked type=$sessionType trigger=$trigger",
                                always = true
                            )
                            param.result = null
                        }
                    }
                })
                log("Hooked voice session (${method.declaringClass.name}.${method.name})")
            }.onFailure { log("Failed voice session: ${it.message}") }
        }

        if (targets.voiceTriggerF == null) {
            log("WARN no discovered voiceTriggerF")
        }
    }

    private fun hookMapsSearchDemandOpen(ctx: HookContext) {
        val demandMethod = targets.demandOpen ?: GearheadSignatureDiscovery.resolveDemandOpen(ctx)?.also { resolved ->
            targets = targets.copy(demandOpen = resolved)
            log("Resolved demand open ${resolved.declaringClass.name}.${resolved.name} at hook install")
        } ?: run {
            log("WARN no discovered demandOpen")
            return
        }
        val demandHook = object : MethodHook() {
            override fun beforeHookedMethod(param: HookParam) {
                if (!ModulePrefs.isEnabled()) return
                val trigger = param.args[0] as Int
                if (trigger != VOICE_SEARCH_TRIGGER_MAPS) return
                if (inMapsMicFromHeader()) {
                    debugEntry("demand open trigger=$trigger — mic passthrough")
                    return
                }
                markMapsSearchVoiceBlock()
                closeMapsVoiceDemand(ctx.classLoader)
                ModuleLog.gearhead(
                    "GH-MAPS-001",
                    "demand.${param.method.name}($trigger) blocked — native keyboard path",
                    always = true,
                )
                param.result = null
            }

            override fun afterHookedMethod(param: HookParam) {
                if (!ModulePrefs.isEnabled()) return
                val trigger = param.args[0] as Int
                if (trigger != VOICE_SEARCH_TRIGGER_MAPS) return
                if (inMapsMicFromHeader()) return
                if (param.hasThrowable()) return
                val classLoader = ctx.classLoader
                runOnMainThread {
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (inMapsMicFromHeader() || micDictationActive) {
                            ModuleLog.gearhead(
                                "GH-MIC-001",
                                "skip keyboard — mic session active",
                                always = true,
                            )
                            return@postDelayed
                        }
                        ModuleLog.gearhead(
                            "GH-MAPS-001",
                            "demand.${param.method.name}($trigger) opening native projected keyboard",
                            always = true,
                        )
                        openNativeProjectedKeyboard(classLoader)
                    }, 300L)
                }
            }
        }
        runCatching {
            HookChains.hookMethod(xposed, demandMethod, demandHook)
            log("Hooked demand open ${demandMethod.declaringClass.name}.${demandMethod.name}")
            val openN = demandMethod.declaringClass.declaredMethods.firstOrNull { candidate ->
                candidate.name == "n" &&
                    candidate.parameterCount == 1 &&
                    candidate.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    candidate.returnType == Void.TYPE
            }
            if (openN != null && openN != demandMethod) {
                HookChains.hookMethod(xposed, openN, demandHook)
                log("Hooked demand open ${openN.declaringClass.name}.${openN.name}")
            }
        }.onFailure { log("Failed demand open hook: ${it.message}") }
    }

    private fun hookDemandTranscriptionPassthrough(ctx: HookContext) {
        targets.demandTranscription?.let { method ->
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!ModulePrefs.isEnabled()) return
                        if (param.args[0] as Int != VOICE_SEARCH_TRIGGER_MAPS) return
                        micDictationActive = true
                        mapsMicUntilMs = System.currentTimeMillis() + 4000L
                        ModuleLog.gearhead("GH-MIC-001", "demand.l(10) mic transcription allowed", always = true)
                    }

                    override fun afterHookedMethod(param: HookParam) {
                        micDictationActive = false
                    }
                })
                log("Hooked demand transcription l (${method.declaringClass.name})")
            }.onFailure { log("Failed demand.l: ${it.message}") }
        }
    }

    private fun hookDemandMicBypass(ctx: HookContext) {
        val method = targets.demandOpenCause ?: runCatching {
            val demandService = Reflect.findClass(
                "com.google.android.gearhead.demand.DemandClientService",
                ctx.classLoader
            )
            demandService.getDeclaredMethod("b", Bundle::class.java).also { it.isAccessible = true }
        }.getOrNull()

        if (method == null) {
            log("Failed to hook DemandClientService.b: not found")
            return
        }
        runCatching {
            HookChains.hookMethod(xposed, method, object : MethodHook() {
                override fun beforeHookedMethod(param: HookParam) {
                    if (!ModulePrefs.isEnabled()) return
                    val bundle = param.args[0] as? Bundle ?: return
                    signalMapsMicFromDemandBundle(bundle)
                }
            })
            log("Hooked DemandClientService.b mic detection")
        }.onFailure { log("Failed to hook DemandClientService.b: ${it.message}") }
    }

    private fun signalMapsMicFromDemandBundle(bundle: Bundle) {
        val transcription = bundle.getBoolean("gmm_transcription_request")
        val hardwareMic = bundle.getInt("open_cause") == 3 && bundle.getInt("open_cause_key_code") == 84
        if (!transcription && !hardwareMic) return
        micDictationActive = true
        mapsMicUntilMs = System.currentTimeMillis() + 4000L
        ModuleLog.gearhead(
            "GH-MIC-001",
            "demand mic bundle (transcription=$transcription hardware=$hardwareMic)",
            always = true
        )
    }

    private fun markMapsSearchVoiceBlock() {
        mapsSearchBlockUntilMs = System.currentTimeMillis() + 5000L
    }

    private fun inMapsSearchVoiceBlock(): Boolean {
        return System.currentTimeMillis() < mapsSearchBlockUntilMs
    }

    private fun inMapsMicFromHeader(): Boolean {
        return System.currentTimeMillis() < mapsMicUntilMs
    }

    private fun runOnMainThread(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
            return
        }
        Handler(Looper.getMainLooper()).post(block)
    }

    private fun closeMapsVoiceDemand(@Suppress("UNUSED_PARAMETER") classLoader: ClassLoader) {
        runCatching {
            val demandClass = targets.demandOpen?.declaringClass ?: run {
                ModuleLog.gearhead(
                    "GH-MAPS-004",
                    "close demand voice skipped — no discovered demandOpen",
                    always = true
                )
                return
            }
            val interruptMethod = demandClass.declaredMethods.firstOrNull { method ->
                !Modifier.isStatic(method.modifiers) &&
                    method.parameterCount == 1 &&
                    method.parameterTypes[0].isEnum &&
                    runCatching {
                        Reflect.getStaticObjectField(method.parameterTypes[0], "INTERRUPTED")
                    }.getOrNull() != null
            } ?: run {
                ModuleLog.gearhead(
                    "GH-MAPS-004",
                    "close demand voice skipped — no interrupt method on ${demandClass.simpleName}",
                    always = true
                )
                return
            }
            val interrupted = Reflect.getStaticObjectField(
                interruptMethod.parameterTypes[0],
                "INTERRUPTED"
            )
            val instance = findDemandControllerInstance(demandClass) ?: run {
                ModuleLog.gearhead(
                    "GH-MAPS-004",
                    "close demand voice skipped — no live ${demandClass.simpleName} instance",
                    always = true
                )
                return
            }
            interruptMethod.isAccessible = true
            interruptMethod.invoke(instance, interrupted)
            ModuleLog.gearhead("GH-MAPS-003", "closed demand-space voice for keyboard", always = true)
        }.onFailure {
            ModuleLog.gearhead("GH-MAPS-004", "close demand voice failed: ${it.message}", always = true)
        }
    }

    private fun findDemandControllerInstance(demandClass: Class<*>): Any? {
        for (method in demandClass.declaredMethods) {
            if (!Modifier.isStatic(method.modifiers)) continue
            if (method.parameterCount != 0) continue
            if (!demandClass.isAssignableFrom(method.returnType)) continue
            val value = runCatching {
                method.isAccessible = true
                method.invoke(null)
            }.getOrNull()
            if (value != null) return value
        }
        for (field in demandClass.declaredFields) {
            if (!Modifier.isStatic(field.modifiers)) continue
            if (!demandClass.isAssignableFrom(field.type)) continue
            val value = runCatching {
                field.isAccessible = true
                field.get(null)
            }.getOrNull()
            if (value != null) return value
        }
        return null
    }

    private fun openNativeProjectedKeyboard(classLoader: ClassLoader) {
        val ctx = resolveGearheadContext(classLoader)
        if (ctx != null) {
            MapsNativeIme.sendStartGearheadIme(ctx.applicationContext)
            MapsNativeIme.sendPrepare(ctx.applicationContext)
            ModuleLog.gearhead("GH-MAPS-002", "broadcast PREPARE_MAPS_NATIVE_IME (before shell)", always = true)
        }
        Handler(Looper.getMainLooper()).postDelayed({
            if (openProjectedImeViaService(classLoader)) {
                ModuleLog.gearhead("GH-KBD-002", "stock projected keyboard opened via ime service", always = true)
            } else if (openProjectedImeViaFragment()) {
                ModuleLog.gearhead("GH-KBD-002", "stock projected keyboard opened via fragment", always = true)
            } else if (openProjectedImeViaFactory(classLoader)) {
                ModuleLog.gearhead("GH-KBD-002", "projection keyboard opened via factory", always = true)
            } else if (ctx != null) {
                ModuleLog.gearhead(
                    "GH-MAPS-004",
                    "no local projected IME — relying on Maps rek bind + :car START broadcast",
                    always = true,
                )
            }
            if (ctx != null) {
                Handler(Looper.getMainLooper()).postDelayed({
                    MapsNativeIme.sendOpen(ctx.applicationContext)
                    ModuleLog.gearhead("GH-MAPS-002", "broadcast OPEN_MAPS_NATIVE_IME to Maps", always = true)
                }, 120L)
            }
        }, 200L)
    }

    private fun hookGearheadImeRequestReceiver(ctx: HookContext) {
        if (gearheadImeReceiverRegistered) return
        val app = resolveGearheadContext(ctx.classLoader)?.applicationContext ?: runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            Reflect.callStaticMethod(atClass, "currentApplication") as? Context
        }.getOrNull() ?: return

        runCatching {
            val filter = IntentFilter(MapsNativeIme.ACTION_START_GEARHEAD_IME)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (!ModulePrefs.isEnabled()) return
                    ModuleLog.gearhead(
                        "GH-MAPS-002",
                        "START_GEARHEAD_IME in ${ctx.processName}",
                        always = true,
                    )
                    Handler(Looper.getMainLooper()).post {
                        if (openProjectedImeViaService(ctx.classLoader)) {
                            ModuleLog.gearhead(
                                "GH-KBD-002",
                                "projected keyboard opened via :car IME service",
                                always = true,
                            )
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                app.registerReceiver(receiver, filter)
            }
            gearheadImeReceiverRegistered = true
            log("Registered START_GEARHEAD_IME receiver in ${ctx.processName}")
        }.onFailure { log("Failed START_GEARHEAD_IME receiver: ${it.message}") }
    }

    private fun requestMapsNativeKeyboard(classLoader: ClassLoader) {
        openNativeProjectedKeyboard(classLoader)
    }

    private fun resolveGearheadContext(@Suppress("UNUSED_PARAMETER") classLoader: ClassLoader): Context? {
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            Reflect.callStaticMethod(atClass, "currentApplication") as Context
        }.getOrNull()
    }

    private fun openProjectedImeViaService(classLoader: ClassLoader): Boolean {
        val imeClass = targets.imeServiceClass
        val ime = activeImeService?.get()
            ?: findRunningImeService(classLoader, imeClass)
        if (ime == null) {
            ModuleLog.gearhead("GH-MAPS-004", "no IME service in this process", always = true)
            return false
        }
        return runCatching {
            ModuleLog.gearhead("GH-MAPS-002", "attempt projected IME startExternal()", always = true)
            prepareImeForExternalKeyboard(ime)
            val start = targets.imeStartExternal
            if (start != null) {
                start.invoke(ime)
            } else {
                Reflect.callMethod(ime, "h")
            }
            isProjectedKeyboardStarted(ime)
        }.getOrElse {
            ModuleLog.gearhead(
                "GH-MAPS-004",
                "ime start failed: ${it.javaClass.simpleName}: ${it.message}",
                always = true
            )
            false
        }
    }

    private fun openProjectedImeViaFragment(): Boolean {
        val fragment = activeInputFragment?.get() ?: return false
        return runCatching {
            Reflect.setBooleanField(fragment, "c", false)
            Reflect.callMethod(fragment, "d")
            ModuleLog.gearhead("GH-MAPS-003", "fragment.d() projection keyboard", always = true)
            true
        }.getOrElse {
            ModuleLog.gearhead("GH-MAPS-004", "fragment.d failed: ${it.message}", always = true)
            false
        }
    }

    private fun openProjectedImeViaFactory(classLoader: ClassLoader): Boolean {
        val ime = activeImeService?.get()
            ?: findRunningImeService(classLoader, targets.imeServiceClass)
            ?: return false
        return runCatching {
            prepareImeForExternalKeyboard(ime)
            val factory = targets.imeFactory
            val fragment = when {
                factory != null && !Modifier.isStatic(factory.modifiers) &&
                    factory.declaringClass.isInstance(ime) -> factory.invoke(ime)
                factory != null && Modifier.isStatic(factory.modifiers) -> factory.invoke(null)
                else -> Reflect.callMethod(ime, "f")
            } ?: run {
                ModuleLog.gearhead("GH-MAPS-004", "factory fragment null on IME service", always = true)
                return false
            }
            Reflect.setBooleanField(fragment, "c", false)
            Reflect.callMethod(fragment, "d")
            activeInputFragment = WeakReference(fragment)
            ModuleLog.gearhead("GH-MAPS-003", "service fragment.d() projection keyboard", always = true)
            true
        }.getOrElse {
            ModuleLog.gearhead(
                "GH-MAPS-004",
                "factory.d failed: ${it.javaClass.simpleName}: ${it.message}",
                always = true
            )
            false
        }
    }

    private fun findRunningImeService(classLoader: ClassLoader, imeClass: Class<*>?): Any? {
        val targetClass = imeClass ?: return null
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val at = Reflect.callStaticMethod(atClass, "currentActivityThread")
            val services = Reflect.getObjectField(at, "mServices") as? Map<*, *> ?: return null
            for (record in services.values) {
                val service = Reflect.getObjectField(record, "service") ?: continue
                if (targetClass.isInstance(service)) {
                    ModuleLog.gearhead(
                        "GH-MAPS-000",
                        "discovered running IME service via ActivityThread scan",
                        always = true
                    )
                    return service
                }
            }
            null
        }.getOrNull()
    }

    private fun isProjectedKeyboardStarted(ime: Any): Boolean {
        return runCatching { Reflect.getObjectField(ime, "q") != null }.getOrDefault(false)
    }

    private fun prepareImeForExternalKeyboard(ime: Any) {
        runCatching {
            val alreadyRunning = Reflect.getObjectField(ime, "q")
            if (Reflect.getBooleanField(ime, "k") && alreadyRunning == null) {
                Reflect.setBooleanField(ime, "k", false)
            }
            Reflect.setBooleanField(ime, "l", true)
            val editorInfo = Reflect.getObjectField(ime, "h") as? EditorInfo
                ?: EditorInfo().apply {
                    packageName = "com.google.android.apps.maps"
                    inputType = android.text.InputType.TYPE_CLASS_TEXT
                    hintText = "Search"
                }
            if (Reflect.getObjectField(ime, "h") == null) {
                Reflect.setObjectField(ime, "h", editorInfo)
            }
            runCatching {
                val fragment = Reflect.callMethod(ime, "f")
                if (fragment != null) {
                    Reflect.setBooleanField(fragment, "c", false)
                }
            }
        }
    }

    private fun debugEntry(message: String) {
        if (ModulePrefs.isDebug()) {
            log(">> $message")
        }
    }

    private fun debug(message: String) {
        if (ModulePrefs.isDebug()) {
            log(message)
        }
    }

    private fun log(message: String) {
        ModuleLog.gearhead("HOOK", message, always = true)
    }
}
