package com.jon2g.aa_keyboard_unlock.hooks

import com.jon2g.aa_keyboard_unlock.ModuleLog
import com.jon2g.aa_keyboard_unlock.prefs.ModulePrefs
import com.jon2g.aa_keyboard_unlock.xposed.HookChains
import com.jon2g.aa_keyboard_unlock.xposed.HookContext
import com.jon2g.aa_keyboard_unlock.xposed.HookParam
import com.jon2g.aa_keyboard_unlock.xposed.MethodHook
import com.jon2g.aa_keyboard_unlock.xposed.Reflect
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Maps-process **driving-signal ingress** — clear GMS [CarSensorEvent] type 11 (and
 * related restriction setters) before Maps UiState / hint gates run.
 *
 * Version-agnostic: stable FQCN + sensor type / method shapes, not R8 short names.
 * Active whenever the module is enabled — type 11 only arrives via car projection, so
 * this is not gated on GhostActivity (that's for the behavioral UiState layer).
 * Independent of [ModulePrefs.isMapsBehavioralHooksEnabled].
 */
object MapsDrivingSignalHooks {
    private const val SENSOR_TYPE_DRIVING_STATUS = 11
    private const val CAR_SENSOR_EVENT = "com.google.android.gms.car.CarSensorEvent"
    private const val TYPE_DESC = "Lcom/google/android/gms/car/CarSensorEvent;"
    private const val TAG_CONSUMER = "maps-sensor-consumer"
    private const val TAG_SETTER = "maps-sensor-setter"

    @Volatile
    private var installed = false

    @Volatile
    private var xposedRef: XposedInterface? = null

    @Volatile
    private var mapsClassLoader: ClassLoader? = null

    @Volatile
    private var callerSettersHooked = false

    fun install(ctx: HookContext, xposed: XposedInterface) {
        if (installed) return
        installed = true
        xposedRef = xposed
        mapsClassLoader = ctx.classLoader

        var hooked = 0
        hooked += hookCarSensorEventValidate(ctx, xposed)
        hooked += hookCarSensorEventConsumers(ctx, xposed)
        hooked += hookDrivingRestrictionSetters(ctx, xposed)
        hooked += hookCarUxRestrictions(ctx, xposed)

        ModuleLog.maps(
            "MAPS-SENSOR-011",
            "ingress hooks installed count=$hooked process=${ctx.processName}",
            always = true,
        )
    }

    /** Type 11 is car-projection-only; do not require GhostActivity (behavioral gate). */
    private fun signalActive(): Boolean = ModulePrefs.isEnabled()

    /** [CarSensorEvent.e(int)] validates type then callers read [e] bytes — clear first. */
    private fun hookCarSensorEventValidate(ctx: HookContext, xposed: XposedInterface): Int {
        val clazz = Reflect.findClassIfExists(CAR_SENSOR_EVENT, ctx.classLoader) ?: run {
            ModuleLog.maps("MAPS-SENSOR-011", "WARN $CAR_SENSOR_EVENT not found", always = true)
            return 0
        }
        val method = clazz.declaredMethods.firstOrNull {
            it.name == "e" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.returnType == Void.TYPE
        } ?: run {
            ModuleLog.maps("MAPS-SENSOR-011", "WARN CarSensorEvent.e(int) not found", always = true)
            return 0
        }
        method.isAccessible = true
        HookChains.hookMethod(xposed, method, object : MethodHook() {
            override fun beforeHookedMethod(param: HookParam) {
                if (!signalActive()) return
                val expected = param.args.getOrNull(0) as? Int ?: return
                if (expected != SENSOR_TYPE_DRIVING_STATUS) return
                clearDrivingStatusBytes(param.thisObject, "validate.e")
                // First type-11 validate: learn restriction setters from the caller
                // (e.g. qah.c → qip.h) without R8 name tables.
                discoverRestrictionSettersFromCaller(xposed)
            }
        })
        ModuleLog.maps("MAPS-SENSOR-011", "hooked CarSensorEvent.e(int)", always = true)
        return 1
    }

    /**
     * Walk the stack for the first non-GMS / non-module frame that owns four-bool void
     * setters (or fields pointing at such types) — the DrivingStatusHandler → publisher edge.
     */
    private fun discoverRestrictionSettersFromCaller(xposed: XposedInterface) {
        if (callerSettersHooked) return
        val xp = xposedRef ?: xposed
        val skipPrefixes = listOf(
            CAR_SENSOR_EVENT,
            "com.jon2g.aa_keyboard_unlock",
            "LSP",
            "de.robv.android.xposed",
            "java.",
            "dalvik.",
            "android.",
        )
        val frames = Throwable().stackTrace
        for (frame in frames) {
            val cn = frame.className ?: continue
            if (skipPrefixes.any { cn.startsWith(it) }) continue
            val loader = mapsClassLoader ?: continue
            val clazz = runCatching { Class.forName(cn, false, loader) }.getOrNull() ?: continue
            val found = linkedSetOf<Method>()
            collectFourBoolVoidMethods(clazz, found)
            for (field in clazz.declaredFields) {
                runCatching {
                    collectFourBoolVoidMethods(field.type, found)
                }
            }
            val concrete = found.filter { !Modifier.isAbstract(it.modifiers) }
            if (concrete.isEmpty()) continue
            var hooked = 0
            for (method in concrete) {
                runCatching {
                    HookChains.hookMethod(xp, method, object : MethodHook() {
                        override fun beforeHookedMethod(param: HookParam) {
                            if (!signalActive()) return
                            val args = param.args ?: return
                            if (args.size < 4) return
                            var changed = false
                            for (i in 0 until 4) {
                                if (args[i] == true) {
                                    param.setArg(i, false)
                                    changed = true
                                }
                            }
                            if (changed) {
                                ModuleLog.maps(
                                    "MAPS-SENSOR-011",
                                    "restriction setter ${method.declaringClass.simpleName}." +
                                        "${method.name}() forced all-false (via caller)",
                                    always = true,
                                )
                            }
                        }
                    })
                    hooked++
                }
            }
            if (hooked > 0) {
                callerSettersHooked = true
                persistMethods(
                    // best-effort; ctx not available — skip cache
                    methods = concrete,
                    tag = TAG_SETTER,
                )
                ModuleLog.maps(
                    "MAPS-SENSOR-011",
                    "hooked $hooked restriction setter(s) from caller $cn",
                    always = true,
                )
                return
            }
        }
    }

    /**
     * Handlers shaped like `*.c(CarSensorEvent)` that call `e(11)` then read bytes —
     * clear type-11 payload before read (belt-and-suspenders with validate hook).
     */
    private fun hookCarSensorEventConsumers(ctx: HookContext, xposed: XposedInterface): Int {
        val eventClass = Reflect.findClassIfExists(CAR_SENSOR_EVENT, ctx.classLoader) ?: return 0
        val methods = linkedSetOf<Method>()
        methods += loadCachedMethods(ctx, TAG_CONSUMER)
        if (methods.isEmpty()) {
            methods += findMethodsTakingCarSensorEvent(ctx, eventClass)
            persistMethods(ctx, methods, TAG_CONSUMER)
        }
        var count = 0
        for (method in methods) {
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!signalActive()) return
                        val event = param.args.getOrNull(0) ?: return
                        if (!eventClass.isInstance(event)) return
                        val type = runCatching { Reflect.getIntField(event, "b") }.getOrNull()
                            ?: return
                        if (type != SENSOR_TYPE_DRIVING_STATUS) return
                        clearDrivingStatusBytes(event, method.declaringClass.simpleName)
                    }
                })
                count++
            }.onFailure {
                ModuleLog.maps(
                    "MAPS-SENSOR-011",
                    "WARN consumer hook ${method.declaringClass.name}.${method.name}: ${it.message}",
                    always = true,
                )
            }
        }
        if (count > 0) {
            ModuleLog.maps(
                "MAPS-SENSOR-011",
                "hooked $count CarSensorEvent consumer(s)",
                always = true,
            )
        }
        return count
    }

    /**
     * Four-bool restriction publishers (e.g. `qip.h` / former `poj.j`) — force unrestricted
     * when DrivingStatusHandler or CarUxRestrictions path publishes lock flags.
     */
    private fun hookDrivingRestrictionSetters(ctx: HookContext, xposed: XposedInterface): Int {
        val methods = linkedSetOf<Method>()
        methods += loadCachedMethods(ctx, TAG_SETTER)
        if (methods.isEmpty()) {
            methods += findDrivingRestrictionSetters(ctx)
            persistMethods(ctx, methods, TAG_SETTER)
        }
        var count = 0
        for (method in methods) {
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!signalActive()) return
                        val args = param.args ?: return
                        if (args.size < 4) return
                        var changed = false
                        for (i in 0 until 4) {
                            if (args[i] == true) {
                                param.setArg(i, false)
                                changed = true
                            }
                        }
                        if (changed) {
                            ModuleLog.maps(
                                "MAPS-SENSOR-011",
                                "restriction setter ${method.declaringClass.simpleName}." +
                                    "${method.name}() forced all-false",
                                always = true,
                            )
                        }
                    }
                })
                count++
            }
        }
        if (count > 0) {
            ModuleLog.maps(
                "MAPS-SENSOR-011",
                "hooked $count driving restriction setter(s)",
                always = true,
            )
        }
        return count
    }

    /** Automotive UX path used by some DrivingStatusHandler.accept(CarUxRestrictions). */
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
                    ModuleLog.maps(
                        "MAPS-SENSOR-011",
                        "CarUxRestrictions.getActiveRestrictions() $value -> 0",
                        always = true,
                    )
                    param.result = 0
                }
            }
        })
        ModuleLog.maps("MAPS-SENSOR-011", "hooked CarUxRestrictions.getActiveRestrictions", always = true)
        return 1
    }

    private fun clearDrivingStatusBytes(event: Any?, via: String) {
        event ?: return
        val bytes = runCatching { Reflect.getObjectField(event, "e") as? ByteArray }.getOrNull()
            ?: return
        if (bytes.isEmpty()) return
        val original = bytes[0].toInt() and 0xff
        if (original == 0) {
            ModuleLog.maps(
                "MAPS-SENSOR-011",
                "orig=0x0 via=$via (already clear)",
            )
            return
        }
        val kbdLocked = (original and 0x02) != 0
        val cfgLocked = (original and 0x08) != 0
        bytes[0] = 0
        ModuleLog.maps(
            "MAPS-SENSOR-011",
            "orig=0x${original.toString(16)} cleared=0x0 kbdBit=$kbdLocked cfgBit=$cfgLocked via=$via",
            always = true,
        )
    }

    private fun findMethodsTakingCarSensorEvent(ctx: HookContext, eventClass: Class<*>): List<Method> {
        val out = linkedSetOf<Method>()
        // Prefer shape discovery via DEX type descriptor (stable), not R8 short-name tables.
        val seeds = linkedSetOf<String>()
        seeds += findDexClassNamesNearNeedle(ctx, TYPE_DESC, preferredSimpleName = null)
        seeds += findDexClassNamesNearNeedle(ctx, "CarSensorEvent", preferredSimpleName = null)
        seeds += findDexClassNamesNearNeedle(ctx, "DrivingStatus", preferredSimpleName = null)

        for (name in seeds) {
            val clazz = loadObfuscated(ctx.classLoader, name) ?: continue
            collectCarSensorConsumers(clazz, eventClass, out)
        }
        return out.toList()
    }

    private fun collectCarSensorConsumers(
        clazz: Class<*>,
        eventClass: Class<*>,
        out: MutableSet<Method>,
    ) {
        for (method in clazz.declaredMethods) {
            if (Modifier.isAbstract(method.modifiers)) continue
            if (method.parameterCount != 1) continue
            if (!eventClass.isAssignableFrom(method.parameterTypes[0])) continue
            method.isAccessible = true
            out += method
        }
        for (iface in clazz.interfaces) {
            for (method in iface.declaredMethods) {
                if (method.parameterCount != 1) continue
                if (!eventClass.isAssignableFrom(method.parameterTypes[0])) continue
                runCatching {
                    clazz.getDeclaredMethod(method.name, eventClass).also {
                        it.isAccessible = true
                        out += it
                    }
                }
            }
        }
    }

    private fun findDrivingRestrictionSetters(ctx: HookContext): List<Method> {
        val out = linkedSetOf<Method>()
        val eventClass = Reflect.findClassIfExists(CAR_SENSOR_EVENT, ctx.classLoader)
        val seeds = linkedSetOf<String>()
        seeds += findDexClassNamesNearNeedle(ctx, TYPE_DESC, preferredSimpleName = null)
        seeds += findDexClassNamesNearNeedle(ctx, "CarSensorEvent", preferredSimpleName = null)
        seeds += findDexClassNamesNearNeedle(ctx, "DrivingStatus", preferredSimpleName = null)

        for (name in seeds) {
            val clazz = loadObfuscated(ctx.classLoader, name) ?: continue
            collectFourBoolVoidMethods(clazz, out)
            // Restriction publisher is often a field on the type-11 handler (e.g. qah.c → qip.h).
            for (field in clazz.declaredFields) {
                runCatching {
                    field.isAccessible = true
                    val type = field.type
                    collectFourBoolVoidMethods(type, out)
                    for (method in type.declaredMethods) {
                        if (isFourBoolVoid(method)) {
                            method.isAccessible = true
                            out += method
                        }
                    }
                }
            }
            // Prefer handlers that also take CarSensorEvent (driving-status shape).
            if (eventClass != null) {
                val hasConsumer = clazz.declaredMethods.any {
                    it.parameterCount == 1 && eventClass.isAssignableFrom(it.parameterTypes[0])
                }
                if (hasConsumer) {
                    for (field in clazz.declaredFields) {
                        runCatching {
                            collectFourBoolVoidMethods(field.type, out)
                        }
                    }
                }
            }
        }

        return out.filter { !Modifier.isAbstract(it.modifiers) }.ifEmpty { out.toList() }
    }

    private fun collectFourBoolVoidMethods(clazz: Class<*>, out: MutableSet<Method>) {
        for (method in clazz.declaredMethods) {
            if (!isFourBoolVoid(method)) continue
            if (Modifier.isAbstract(method.modifiers) && !clazz.isInterface) continue
            method.isAccessible = true
            out += method
        }
    }

    private fun isFourBoolVoid(method: Method): Boolean {
        if (method.parameterCount != 4) return false
        if (method.returnType != Void.TYPE) return false
        val bool = Boolean::class.javaPrimitiveType
        return method.parameterTypes.all { it == bool }
    }

    private fun loadObfuscated(classLoader: ClassLoader, name: String): Class<*>? {
        val simple = name.substringAfterLast('.').substringAfterLast('/')
        return Reflect.findClassIfExists(simple, classLoader)
            ?: Reflect.findClassIfExists("defpackage.$simple", classLoader)
            ?: Reflect.findClassIfExists(name, classLoader)
    }

    private fun findDexClassNamesNearNeedle(
        ctx: HookContext,
        needle: String,
        preferredSimpleName: String?,
    ): List<String> {
        val names = linkedSetOf<String>()
        if (!preferredSimpleName.isNullOrEmpty()) names += preferredSimpleName
        // Prefer base.apk first — type descriptors for GMS CarSensorEvent live there, not in splits.
        val apkPaths = (ctx.sourcePaths.filter { it.endsWith(".apk") } + listOf(ctx.sourcePath))
            .distinct()
            .sortedByDescending { path ->
                when {
                    path.endsWith("/base.apk") || path.endsWith("base.apk") -> 2
                    path.contains("split_") -> 0
                    else -> 1
                }
            }
        // R8 short names are often 2–8 lowercase letters (qah, befk, …).
        val classRegex = Regex("""L(?:defpackage/)?([a-z]{2,8});""")
        for (apkPath in apkPaths) {
            if (!apkPath.endsWith(".apk")) continue
            runCatching {
                java.util.zip.ZipFile(java.io.File(apkPath)).use { zip ->
                    for (entry in zip.entries()) {
                        val n = entry.name
                        if (n != "classes.dex" && !n.matches(Regex("classes\\d+\\.dex"))) continue
                        val text = zip.getInputStream(entry).readBytes().toString(Charsets.ISO_8859_1)
                        var idx = text.indexOf(needle)
                        while (idx >= 0) {
                            val start = (idx - 4096).coerceAtLeast(0)
                            val end = (idx + needle.length + 4096).coerceAtMost(text.length)
                            for (match in classRegex.findAll(text.substring(start, end))) {
                                names += match.groupValues[1]
                            }
                            idx = text.indexOf(needle, idx + needle.length)
                        }
                    }
                }
            }
            if (names.size >= 48) break
        }
        return names.toList().take(48)
    }

    private fun loadCachedMethods(ctx: HookContext, tag: String): List<Method> {
        val host = GearheadSignatureDiscovery.resolveHostContext() ?: return emptyList()
        val fingerprint = DiscoveryCache.packageFingerprint(host, ctx.packageName) ?: return emptyList()
        val payload = DiscoveryCache.load(host, DiscoveryCache.Namespace.MAPS, fingerprint) ?: return emptyList()
        return payload.members
            .filter { it.tag == tag && it.kind == DiscoveryCache.MemberRef.Kind.METHOD }
            .mapNotNull { DiscoveryCache.resolveMethod(ctx.classLoader, it) }
    }

    private fun persistMethods(ctx: HookContext, methods: Collection<Method>, tag: String) {
        if (methods.isEmpty()) return
        val host = GearheadSignatureDiscovery.resolveHostContext() ?: return
        val fingerprint = DiscoveryCache.packageFingerprint(host, ctx.packageName) ?: return
        writeSensorCache(host, fingerprint, methods, tag)
    }

    /** Cache write without HookContext (caller-stack discovery path). */
    private fun persistMethods(methods: Collection<Method>, tag: String) {
        if (methods.isEmpty()) return
        val host = GearheadSignatureDiscovery.resolveHostContext() ?: return
        val fingerprint = DiscoveryCache.packageFingerprint(host, host.packageName)
            ?: DiscoveryCache.packageFingerprint(host, "com.google.android.apps.maps")
            ?: return
        writeSensorCache(host, fingerprint, methods, tag)
    }

    private fun writeSensorCache(
        host: android.content.Context,
        fingerprint: String,
        methods: Collection<Method>,
        tag: String,
    ) {
        val existing = DiscoveryCache.load(host, DiscoveryCache.Namespace.MAPS, fingerprint)
        val added = methods.map { DiscoveryCache.methodRef(it, tag) }
        val preserved = existing?.members?.filter { it.tag != tag }.orEmpty()
        val payload = DiscoveryCache.CachePayload(preserved + added)
        DiscoveryCache.save(host, DiscoveryCache.Namespace.MAPS, fingerprint, payload)
        ModuleLog.maps(
            "MAPS-SENSOR-011",
            "discovery cache WRITE tag=$tag count=${methods.size} fp=$fingerprint",
            always = true,
        )
    }
}
