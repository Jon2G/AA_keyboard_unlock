package com.jon2g.aa_keyboard_unlock.hooks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.app.Application
import com.jon2g.aa_keyboard_unlock.BuildConfig
import com.jon2g.aa_keyboard_unlock.MapsNativeIme
import com.jon2g.aa_keyboard_unlock.ModuleLog
import com.jon2g.aa_keyboard_unlock.prefs.ModulePrefs
import com.jon2g.aa_keyboard_unlock.xposed.DexHooks
import com.jon2g.aa_keyboard_unlock.xposed.HookChains
import com.jon2g.aa_keyboard_unlock.xposed.HookContext
import com.jon2g.aa_keyboard_unlock.xposed.HookParam
import com.jon2g.aa_keyboard_unlock.xposed.MethodHook
import com.jon2g.aa_keyboard_unlock.xposed.Reflect
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Maps-process hooks: spoof in-process driving/distraction detection so the stock
 * projected keyboard (rek.d / reh.b) opens instead of voice search.
 */
object MapsHooks {
    @Volatile
    private lateinit var xposed: XposedInterface

    @Volatile
    private var installedForProcess = false

    @Volatile
    private var kurHintHookLogged = false

    @Volatile
    private var imeReceiverRegistered = false

    /** Latest rek overlay (rel) for native keyboard bind/show. */
    @Volatile
    private var lastRek: WeakReference<Any>? = null

    @Volatile
    private var lastSnp: WeakReference<Any>? = null

    @Volatile
    private var mapsClassLoader: ClassLoader? = null

    private val installAudit = MapsInstallProbe.InstallAudit()

    private lateinit var targets: MapsSignatureDiscovery.DiscoveredTargets

    @Volatile
    private var storedCtx: HookContext? = null

    @Volatile
    private var discoveryRetried = false

    @Volatile
    private var deferredDiscoveryStarted = false

    @Volatile
    private var signatureHooksInstalled = false

    @Volatile
    private var baselineHooksInstalled = false

    private val mapsMicVoiceActive = ThreadLocal<Boolean>()

    /** One-time hooks for obfuscated voice-search launchers (e.g. qgu.b on 26.33.00). */
    private val voiceLauncherHookKeys = ConcurrentHashMap.newKeySet<String>()

    private val voiceSearchBlockHook = object : MethodHook() {
        override fun beforeHookedMethod(param: HookParam) {
            if (!hooksActive()) return
            if (!MapsDrivingTrace.shouldBlockVoiceSearchCall()) return
            ModuleLog.maps(
                "MAPS-DRIVE-013",
                "${param.method.declaringClass.simpleName}.${param.method.name}() voice search blocked " +
                    "caller=${MapsDrivingTrace.formatCallerStack()}",
                always = true,
            )
            blockVoiceSearchMethod(param)
            scheduleVoiceSearchKeyboardRedirect()
        }
    }

    private fun scheduleVoiceSearchKeyboardRedirect() {
        val handler = Handler(Looper.getMainLooper())
        val attempts = longArrayOf(0L, 100L, 300L, 700L, 1500L)
        for (delayMs in attempts) {
            handler.postDelayed({
                if (openNativeKeyboardIfReady()) {
                    ModuleLog.maps(
                        "MAPS-DRIVE-013",
                        "keyboard opened after voice search block",
                        always = true,
                    )
                    return@postDelayed
                }
                runCatching {
                    val atClass = Class.forName("android.app.ActivityThread")
                    val app = Reflect.callStaticMethod(atClass, "currentApplication") as? android.app.Application
                    if (app != null) {
                        MapsNativeIme.sendOpen(app.applicationContext)
                    }
                }
            }, delayMs)
        }
    }

    fun install(ctx: HookContext) {
        if (installedForProcess) return
        MapsCarContext.processName = ctx.processName
        if (MapsCarContext.isAuxiliaryProcess()) {
            installedForProcess = true
            ModuleLog.maps(
                "MAPS-INSTALL",
                "skipped auxiliary process ${ctx.processName}",
                always = true
            )
            return
        }
        installedForProcess = true
        xposed = ctx.xposed
        // Driving-signal ingress (CarSensorEvent type 11) — always with module, independent of
        // Maps behavioral preference. Behavioral layer remains kur/qha/rek (default ON).
        installBaselineHooks(ctx)
        MapsDrivingSignalHooks.install(ctx, xposed)
        if (!ModulePrefs.isMapsBehavioralHooksEnabled()) {
            ModuleLog.maps(
                "MAPS-PROOF-001",
                "Maps behavioral hooks DISABLED — gearhead-only proof mode (signal ingress still on)",
                always = true,
            )
            installProbeOnly(ctx)
            return
        }
        installHooks(ctx)
    }

    private fun installProbeOnly(ctx: HookContext) {
        MapsInstallProbe.resolveAtInstall(ctx)
        targets = MapsSignatureDiscovery.discover(ctx, allowScan = false)
        MapsDownstreamProbe.install(ctx, xposed)
        hookProjectedUiLifecycle(ctx)
        ModuleLog.maps(
            "MAPS-INSTALL",
            "probe-only hooks for ${ctx.processName} (no behavioral patches; signal ingress active)",
            always = true,
        )
    }

    private fun hooksActive(): Boolean =
        ModulePrefs.isMapsBehavioralHooksEnabled() && MapsCarContext.shouldApplyBehavioralHooks()

    private fun installHooks(ctx: HookContext) {
        val profiler = StartupProfiler.begin(ModuleLog.Process.MAPS, ctx.processName)
        try {
            storedCtx = ctx
            mapsClassLoader = ctx.classLoader
            ModuleLog.install(
                ModuleLog.Process.MAPS,
                "enabled=${ModulePrefs.isEnabled()} debug=${ModulePrefs.isDebug()} " +
                    "pref=${ModulePrefs.lastPrefSource} build=${BuildConfig.BUILD_TYPE} " +
                    "pkg=${ctx.packageName} process=${ctx.processName}"
            )
            MapsInstallProbe.resolveAtInstall(ctx)
            targets = profiler.phase("discover_total") {
                MapsSignatureDiscovery.discover(ctx, allowScan = false)
            }
            if (profiler.cacheResult == "unknown") {
                profiler.cacheResult = when {
                    MapsSignatureDiscovery.needsPersistRetry() -> "DEFERRED"
                    targets.fromCache -> "HIT"
                    targets.isEffectivelyEmpty() -> "DEFERRED"
                    else -> "MISS"
                }
            }
            if (targets.isEffectivelyEmpty()) {
                installBaselineHooks(ctx)
                scheduleBackgroundDiscovery(ctx)
                ModuleLog.maps(
                    "MAPS-DRIVE-010",
                    "Maps startup continuing — baseline hooks armed; signature hooks pending scan",
                    always = true,
                )
            } else {
                profiler.phase("hooks_install") {
                    installSignatureHooks(ctx)
                }
                profiler.phase("install_probe") {
                    MapsInstallProbe.run(ctx, installAudit, targets)
                }
                signatureHooksInstalled = true
                ModuleLog.maps("MAPS-INSTALL", "hooks installed for ${ctx.processName}", always = true)
            }
        } catch (error: Throwable) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "installHooks failed: ${error.javaClass.simpleName}: ${error.message}",
                always = true,
            )
            runCatching { hookLazyImeReceiverRegistration(ctx) }
        } finally {
            StartupProfiler.finish(profiler)
        }
    }

    private fun installBaselineHooks(ctx: HookContext) {
        if (baselineHooksInstalled) return
        baselineHooksInstalled = true
        bootstrapProjectedUiIfNeeded()
        hookProjectedUiLifecycle(ctx)
        hookLazyImeReceiverRegistration(ctx)
        ModuleLog.maps("MAPS-INSTALL", "baseline hooks installed for ${ctx.processName}", always = true)
    }

    private fun installSignatureHooks(ctx: HookContext) {
        if (signatureHooksInstalled) return
        if (!baselineHooksInstalled) {
            bootstrapProjectedUiIfNeeded()
            hookProjectedUiLifecycle(ctx)
        }
        hookDrivingHintResolver(ctx)
        hookHeaderUiState(ctx)
        hookDistractionState(ctx)
        hookCarParametersKeyboardFlag(ctx)
        hookRekCache(ctx)
        hookSearchHeaderRekCache(ctx)
        hookSnpNativePath(ctx)
        hookSearchBarTap(ctx)
        hookTrtDrivingFlags(ctx)
        hookMapsVoiceBypass(ctx)
        hookDrivingResourceTrace(ctx)
        hookVoiceOnlyPath(ctx)
        hookLazyImeReceiverRegistration(ctx)
    }

    private fun bootstrapProjectedUiIfNeeded() {
        if (MapsCarContext.bootstrapProjectedUiFromActivityThread()) {
            ModuleLog.maps(
                "MAPS-CAR-CTX",
                "bootstrapped GhostActivity from ActivityThread (count=${MapsCarContext.ghostActivityCount})",
                always = true,
            )
        }
    }

    /**
     * Voice launcher hooks are installed dynamically from voiceOnly resource stacks.
     * Pre-hooking qgu.b breaks CarNavigationProviderService.onCreate on 26.33.00.
     */
    private fun hookKnownVoiceSearchLaunchers(@Suppress("UNUSED_PARAMETER") ctx: HookContext) {
    }

    private fun hookVoiceLauncherMethod(ctx: HookContext, className: String, methodName: String) {
        val key = "$className#$methodName"
        if (!voiceLauncherHookKeys.add(key)) return
        runCatching {
            val clazz = MapsSignatureDiscovery.loadObfuscatedClass(ctx.classLoader, className) ?: return
            val handles = HookChains.hookAllMethods(xposed, clazz, methodName, voiceSearchBlockHook)
            if (handles.isNotEmpty()) {
                ModuleLog.maps(
                    "MAPS-DRIVE-013",
                    "hooked voice launcher $className.$methodName() x${handles.size}",
                    always = true,
                )
            }
        }.onFailure { debug("voice launcher $className.$methodName failed: ${it.message}") }
    }

    private fun interceptVoiceSearchLaunch(ctx: HookContext, stack: String) {
        if (!MapsDrivingTrace.isVoiceSearchLaunchStack(stack)) return
        hookVoiceLaunchersFromStack(ctx, stack)
        Handler(Looper.getMainLooper()).post {
            if (openNativeKeyboardIfReady()) {
                ModuleLog.maps(
                    "MAPS-DRIVE-013",
                    "keyboard opened on voice search launch stack",
                    always = true,
                )
            }
        }
    }

    private fun hookVoiceLaunchersFromStack(ctx: HookContext, stack: String) {
        for (frame in stack.split(" <- ")) {
            val methodPart = frame.substringAfterLast('.', missingDelimiterValue = frame)
            val methodName = methodPart.substringBefore(":")
            val className = frame.substringBeforeLast('.').substringAfterLast('.')
            if (className.isEmpty() || methodName.isEmpty()) continue
            if (className.length !in 2..5 || !className.all { it in 'a'..'z' }) continue
            hookVoiceLauncherMethod(ctx, className, methodName)
        }
    }

    private fun blockVoiceSearchMethod(param: HookParam) {
        val returnType = (param.method as? Method)?.returnType ?: return
        when (returnType) {
            Void.TYPE, Void::class.java -> param.result = null
            Boolean::class.javaPrimitiveType -> param.result = false
            Int::class.javaPrimitiveType -> param.result = 0
            else -> param.result = null
        }
    }

    private fun blockHookedMethod(param: HookParam) {
        val returnType = (param.method as? Method)?.returnType ?: return
        when {
            returnType == Void.TYPE || returnType == Void::class.java -> param.result = null
            returnType == Boolean::class.javaPrimitiveType -> param.result = false
            returnType == Int::class.javaPrimitiveType -> param.result = 0
            returnType == Long::class.javaPrimitiveType -> param.result = 0L
            returnType == Float::class.javaPrimitiveType -> param.result = 0f
            returnType == Double::class.javaPrimitiveType -> param.result = 0.0
            returnType == Char::class.javaPrimitiveType -> param.result = '\u0000'
            returnType == Byte::class.javaPrimitiveType -> param.result = 0.toByte()
            returnType == Short::class.javaPrimitiveType -> param.result = 0.toShort()
            !returnType.isPrimitive -> param.result = null
        }
    }

    private fun scheduleBackgroundDiscovery(ctx: HookContext) {
        if (deferredDiscoveryStarted) return
        deferredDiscoveryStarted = true
        Thread({
            try {
                ModuleLog.maps("MAPS-DRIVE-010", "background dex scan starting", always = true)
                val discovered = MapsSignatureDiscovery.discover(ctx, force = true)
                Handler(Looper.getMainLooper()).post {
                    completeDeferredDiscovery(ctx, discovered)
                }
            } catch (error: Throwable) {
                ModuleLog.maps(
                    "MAPS-DRIVE-010",
                    "background dex scan failed: ${error.javaClass.simpleName}: ${error.message}",
                    always = true,
                )
            }
        }, "aa-ku-maps-discover").start()
    }

    private fun completeDeferredDiscovery(ctx: HookContext, discovered: MapsSignatureDiscovery.DiscoveredTargets) {
        if (signatureHooksInstalled) return
        targets = discovered
        if (discovered.isEffectivelyEmpty()) {
            ModuleLog.maps("MAPS-DRIVE-010", "background scan found no primary targets", always = true)
            return
        }
        if (discovered.isKeyboardDiscoveryIncomplete()) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "background scan incomplete — rek/IME bindings missing; retry on next tap",
                always = true,
            )
            return
        }
        runCatching {
            installSignatureHooks(ctx)
            MapsInstallProbe.run(ctx, installAudit, targets)
            signatureHooksInstalled = true
            ModuleLog.maps("MAPS-INSTALL", "deferred hooks installed for ${ctx.processName}", always = true)
        }.onFailure { error ->
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "deferred hook install failed: ${error.javaClass.simpleName}: ${error.message}",
                always = true,
            )
        }
    }

    /** Install signature hooks ASAP when a tap/broadcast arrives before background scan finishes. */
    private fun ensureSignatureHooksReady(): Boolean {
        if (signatureHooksInstalled) return true
        val ctx = storedCtx ?: return false
        if (::targets.isInitialized && !targets.isEffectivelyEmpty()) {
            completeDeferredDiscovery(ctx, targets)
            return signatureHooksInstalled
        }
        if (!deferredDiscoveryStarted) {
            scheduleBackgroundDiscovery(ctx)
        }
        return false
    }

    private fun retryDiscoveryIfEmpty(app: Application) {
        if (discoveryRetried) return
        val ctx = storedCtx ?: return
        if (MapsSignatureDiscovery.needsPersistRetry() && ::targets.isInitialized && !targets.isEffectivelyEmpty()) {
            discoveryRetried = true
            StartupProfiler.current()?.markRetry("persist")
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "persisting discovery cache after Application.onCreate " +
                    "classLoader=${app.classLoader.javaClass.simpleName}",
                always = true,
            )
            MapsSignatureDiscovery.persistPending(ctx, targets)
            return
        }
        if (signatureHooksInstalled || (!targets.isEffectivelyEmpty() && !targets.isKeyboardDiscoveryIncomplete())) return
        discoveryRetried = true
        StartupProfiler.current()?.markRetry("rescan")
        ModuleLog.maps(
            "MAPS-DRIVE-010",
            "scheduling background scan after Application.onCreate",
            always = true,
        )
        scheduleBackgroundDiscovery(ctx)
    }

    private fun hookVoiceOnlyPath(ctx: HookContext) {
        val hooked = MapsVoiceOnlyPathHooks.install(xposed, ctx.classLoader, targets)
        installAudit.voiceOnlyPathHooks = hooked
    }

    /** Static String(Context, driving, …) hint resolvers — discovered by signature, not class name. */
    private fun hookDrivingHintResolver(ctx: HookContext) {
        var hooked = 0
        for (method in targets.hintMethods) {
            val sig = method.parameterTypes.joinToString(",") { it.simpleName }
            val installed = runCatching {
                HookChains.hookMethod(xposed, method, kurHintHook(method.name, method.parameterTypes))
                if (!kurHintHookLogged) {
                    kurHintHookLogged = true
                    ModuleLog.maps(
                        "MAPS-000",
                        "hook hint sig ${method.declaringClass.simpleName}.${method.name}($sig)",
                        always = true
                    )
                }
                log("Hooked hint ${method.declaringClass.simpleName}.${method.name}($sig)")
                true
            }.getOrElse { error ->
                log("hint ${method.declaringClass.simpleName}.${method.name} failed: ${error.message}")
                false
            }
            if (installed) hooked++
        }
        installAudit.kurHintHooks = hooked
        installAudit.kurHasAj = targets.hintMethods.any { method ->
            method.parameterCount >= 5 &&
                method.parameterTypes.getOrNull(1) == Boolean::class.javaPrimitiveType
        }
        if (hooked == 0) {
            log("WARN no hint resolver hooked — signature scan found ${targets.hintMethods.size} candidates")
            ModuleLog.maps(
                "MAPS-DRIVE-003",
                "WARN kur hint resolver not hooked — voice label may leak",
                always = true
            )
        } else {
            log("Hooked hint resolver x$hooked (signature)")
        }
    }

    private fun kurHintHook(methodName: String, params: Array<Class<*>>) = object : MethodHook() {
        override fun beforeHookedMethod(param: HookParam) {
            if (!hooksActive()) return
            if (param.args.size < 5) return
            ModuleLog.maps(
                "MAPS-DRIVE-006",
                "kur.$methodName() driving=${param.args[1]} routeSearch=${param.args.getOrNull(2)} " +
                    "micRestricted=${param.args.getOrNull(4)}",
                always = ModulePrefs.isDebug()
            )
            debugEntry(
                "kur.$methodName() driving=${param.args[1]} micRestricted=${param.args.getOrNull(4)}"
            )
            if (param.args[1] == true) {
                debug("kur.$methodName() forced driving=false")
                param.args[1] = false
            }
            if (param.args.getOrNull(2) == true) {
                debug("kur.$methodName() forced routeSearch=false")
                param.args[2] = false
            }
            if (param.args.getOrNull(4) == true) {
                debug("kur.$methodName() forced micRestricted=false")
                param.args[4] = false
            }
        }

        override fun afterHookedMethod(param: HookParam) {
            if (!hooksActive()) return
            val hint = param.result as? String ?: return
            if (hint.contains("voice only", ignoreCase = true)) {
                ModuleLog.maps(
                    "MAPS-DRIVE-001",
                    "kur.$methodName() returned voice-only hint \"${hint.take(60)}\" — args may still be driving",
                    always = true
                )
            } else if (ModulePrefs.isDebug()) {
                ModuleLog.maps("MAPS-DRIVE-009", "kur.$methodName() hint \"${hint.take(60)}\"")
            }
        }
    }

    /** Header UiState ctors with isMicRestricted / isKeyboardRestricted bools (signature). */
    private fun hookHeaderUiState(ctx: HookContext) {
        var hooked = 0
        val booleanPrimitive = Boolean::class.javaPrimitiveType!!
        for (ctor in targets.headerRestrictionConstructors) {
            val params = ctor.parameterTypes
            val isQhaLike = params.size >= 5 &&
                params[3] == booleanPrimitive &&
                params[4] == booleanPrimitive
            if (!isQhaLike) continue
            runCatching {
                HookChains.hookExecutable(xposed, ctor, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!hooksActive()) return
                        if (param.args.size >= 5) {
                            if (param.args[3] == true) {
                                debug("header ctor forced isMicRestricted=false")
                                param.args[3] = false
                            }
                            if (param.args[4] == true) {
                                debug("header ctor forced isKeyboardRestricted=false")
                                param.args[4] = false
                            }
                        }
                    }

                    override fun afterHookedMethod(param: HookParam) {
                        if (!hooksActive()) return
                        val summary = param.args.mapIndexed { index, value ->
                            "$index:${value?.javaClass?.simpleName}=$value"
                        }.joinToString(" ")
                        ModuleLog.maps(
                            "MAPS-DRIVE-005",
                            "${ctor.declaringClass.simpleName} constructed [$summary]",
                            always = true
                        )
                    }
                })
                hooked++
            }.onFailure { debug("header ctor hook failed: ${it.message}") }
        }
        if (hooked > 0) {
            log("Hooked header restriction ctors x$hooked (signature)")
        } else {
            log("WARN no header restriction ctors hooked")
        }
    }

    private fun hookDistractionState(ctx: HookContext) {
        var hooked = 0
        val booleanPrimitive = Boolean::class.javaPrimitiveType!!
        for (ctor in targets.headerRestrictionConstructors) {
            val params = ctor.parameterTypes
            val isQwtLike = params.size >= 2 &&
                params[0] == booleanPrimitive &&
                params[1] == booleanPrimitive &&
                params.size < 5
            if (!isQwtLike) continue
            runCatching {
                HookChains.hookExecutable(xposed, ctor, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!hooksActive()) return
                        if (param.args[0] == true) {
                            debug("distraction ctor forced isKeyboardRestricted=false")
                            param.args[0] = false
                        }
                        if (param.args[1] == true) {
                            debug("distraction ctor forced isConfigRestricted=false")
                            param.args[1] = false
                        }
                    }
                })
                hooked++
            }
        }
        if (hooked > 0) {
            log("Hooked distraction ctors x$hooked (signature)")
        }
    }

    private fun hookRekCache(ctx: HookContext) {
        var hooked = 0
        val rekTypes = linkedSetOf<Class<*>>()
        rekTypes += targets.rekOverlayTypes
        targets.rekBindings.forEach { rekTypes += it.overlayClass }
        for (rekType in rekTypes) {
            val binding = targets.rekBindings.firstOrNull { it.overlayClass == rekType }
                ?: MapsBindingDiscovery.discoverRekOverlayBindingForType(rekType)
            val bindName = binding?.bindMethod?.name
            if (bindName == null) {
                debug("rek cache ${rekType.name} skipped — no bind method")
                continue
            }
            runCatching {
                HookChains.hookAllConstructors(xposed, rekType, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!hooksActive()) return
                        lastRek = WeakReference(param.thisObject)
                        debugEntry("${rekType.simpleName} constructed — cached rek")
                    }
                })
                val bindHandles = HookChains.hookAllMethods(xposed, rekType, bindName, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!hooksActive()) return
                        lastRek = WeakReference(param.thisObject)
                        debugEntry("${rekType.simpleName}.$bindName() cached rek overlay")
                    }
                })
                if (bindHandles.isNotEmpty()) hooked++
            }.onFailure { debug("rek cache ${rekType.name} failed: ${it.message}") }
        }
        if (hooked > 0) {
            log("Hooked rek overlay types x$hooked (signature)")
        } else {
            log("WARN no rek overlay types hooked")
        }
    }

    private fun hookSearchHeaderRekCache(ctx: HookContext) {
        var hooked = 0
        val headerClasses = targets.searchHeaderTaps.map { it.headerClass }.distinct()
        for (headerClass in headerClasses) {
            runCatching {
                HookChains.hookAllConstructors(xposed, headerClass, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!hooksActive()) return
                        val header = param.thisObject ?: return
                        cacheRekFromHeader(header)?.let {
                            ModuleLog.maps(
                                "MAPS-000",
                                "cached rek from ${headerClass.simpleName} constructor",
                                always = true
                            )
                        }
                    }
                })
                hooked++
            }
        }
        if (hooked > 0) {
            log("Hooked search header ctors x$hooked (signature)")
        }
    }

    private fun hookSnpNativePath(ctx: HookContext) {
        var hooked = 0
        val bindings = if (::targets.isInitialized && targets.carImeBindings.isNotEmpty()) {
            targets.carImeBindings
        } else {
            targets.carImeTypes.mapNotNull { MapsBindingDiscovery.discoverCarImeBinding(it) }
        }
        for (binding in bindings) {
            for (method in listOf(binding.bindMethod, binding.showMethod)) {
                val handles = HookChains.hookAllMethods(xposed, binding.controllerClass, method.name, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!hooksActive()) return
                        lastSnp = WeakReference(param.thisObject)
                        ModuleLog.maps(
                            "MAPS-003",
                            "${binding.controllerClass.simpleName}.${method.name}() native car IME path",
                            always = true
                        )
                    }
                })
                hooked += handles.size
            }
        }
        installAudit.snpHooks = hooked
        if (hooked > 0) {
            log("Hooked car IME bind/show x$hooked (signature)")
        } else {
            log("WARN no car IME bind/show hooked")
        }
    }

    /** Search bar tap: discovered header.l() → rek.d(). */
    private fun hookSearchBarTap(ctx: HookContext) {
        val classLoader = ctx.classLoader
        val micPassthrough = object : MethodHook() {
            override fun beforeHookedMethod(param: HookParam) {
                if (!hooksActive()) return
                ModuleLog.maps(
                    "MAPS-MIC-001",
                    "${param.method.declaringClass.simpleName}.${param.method.name}() mic blocked",
                    always = true,
                )
                openNativeKeyboardIfReady()
                param.result = null
            }
        }
        var hookedL = 0
        val taps = if (targets.uiStateTypes.isNotEmpty()) {
            val preferred = targets.searchHeaderTaps.filter { tap ->
                targets.uiStateTypes.any { ui ->
                    tap.headerClass.declaredMethods.any { m ->
                        m.parameterCount == 0 && m.returnType == ui
                    } || tap.headerClass.declaredConstructors.any { c ->
                        c.parameterTypes.any { it == ui }
                    } || tap.headerClass.declaredFields.any { f ->
                        !Modifier.isStatic(f.modifiers) && f.type == ui
                    }
                }
            }
            preferred.ifEmpty { targets.searchHeaderTaps }
        } else {
            targets.searchHeaderTaps
                .filter { MapsSignatureDiscovery.isCarSearchHeaderTapCandidate(it, targets.uiStateTypes.toSet()) }
                .ifEmpty { targets.searchHeaderTaps.take(8) }
        }
        val globalTapMethodNames = taps.map { it.tapMethod.name }.toSet()
        val subclassOverrides = storedCtx?.let { ctx ->
            MapsSignatureDiscovery.discoverDeclaredTapOverrides(ctx, taps)
        }.orEmpty().groupBy { "${it.first.headerClass.name}#${it.first.tapMethod.name}" }
        for (tap in taps) {
            val excludedMicNames = taps
                .filter { it.headerClass == tap.headerClass }
                .map { it.tapMethod.name }
                .toSet() + globalTapMethodNames
            val keyboardTap = object : MethodHook() {
                override fun beforeHookedMethod(param: HookParam) {
                    if (!hooksActive()) return
                    ensureSignatureHooksReady()
                    val header = param.thisObject ?: return
                    val runtimeClass = header.javaClass
                    if (!MapsSignatureDiscovery.shouldHandleSearchTap(runtimeClass, param.method.name, tap)) {
                        return
                    }
                    ModuleLog.maps(
                        "MAPS-DRIVE-006",
                        "${runtimeClass.name}.${param.method.name}() search tap",
                        always = true,
                    )
                    val effectiveTap = effectiveSearchHeaderTap(header, tap)
                    val rek = resolveOpenerForHeader(header, effectiveTap)
                    if (rek != null) {
                        ModuleLog.maps(
                            "MAPS-001",
                            "${runtimeClass.simpleName}.${param.method.name}() — native rek.d keyboard",
                            always = true,
                        )
                        openNativeKeyboard(rek, showCarImeOverlay = true)
                    } else {
                        ModuleLog.maps(
                            "MAPS-004",
                            "search tap opener unresolved on ${runtimeClass.simpleName}",
                            always = true,
                        )
                        tryStockSearchTapPath(bindOnly = false)
                    }
                    val invokedReturnType = (param.method as? Method)?.returnType
                        ?: effectiveTap.tapMethod.returnType
                    finishSearchTapHook(param, classLoader, invokedReturnType)
                }
            }
            runCatching {
                val handles = HookChains.hookAllMethods(
                    xposed,
                    tap.headerClass,
                    tap.tapMethod.name,
                    keyboardTap,
                ).toMutableList()
                for ((_, overrideMethod) in subclassOverrides[
                    "${tap.headerClass.name}#${tap.tapMethod.name}"
                ].orEmpty()) {
                    runCatching {
                        handles += HookChains.hookMethod(xposed, overrideMethod, keyboardTap)
                    }
                }
                if (handles.isNotEmpty()) {
                    log(
                        "Hooked ${tap.headerClass.simpleName}.${tap.tapMethod.name}() " +
                            "x${handles.size} rekField=${tap.rekFieldName}",
                    )
                    hookedL += handles.size
                }
            }.onFailure { log("tap hook ${tap.headerClass.simpleName}.${tap.tapMethod.name} failed: ${it.message}") }
            for (micMethod in MapsBindingDiscovery.findMicPassthroughMethods(
                    tap.headerClass,
                    tap.tapMethod,
                    excludedMicNames,
                )) {
                runCatching {
                    HookChains.hookMethod(xposed, micMethod, micPassthrough)
                }
            }
        }
        installAudit.qhfTapHooks = hookedL
        installAudit.qhfHasL = hookedL > 0
        installAudit.qhfIsInterface = false
        if (hookedL == 0) {
            log("Failed to hook search header tap — ${targets.searchHeaderTaps.size} signature candidates")
        } else {
            log("Hooked search header tap x$hookedL (signature)")
        }
    }

    private fun hookTrtDrivingFlags(ctx: HookContext) {
        val hook = object : MethodHook() {
            override fun afterHookedMethod(param: HookParam) {
                if (!hooksActive()) return
                if (param.result == true) {
                    ModuleLog.maps(
                        "MAPS-DRIVE-004",
                        "${param.thisObject?.javaClass?.simpleName}.${param.method.name}() forced false",
                        always = true
                    )
                    param.result = false
                }
            }
        }
        var totalHooked = 0
        for (method in targets.keyboardRestrictedMethods) {
            runCatching {
                HookChains.hookMethod(xposed, method, hook)
                totalHooked++
            }
        }
        installAudit.trtHooks = totalHooked
        if (totalHooked > 0) {
            log("Hooked keyboard-restricted methods x$totalHooked (signature)")
        } else {
            log("WARN no keyboard-restricted methods hooked")
        }
    }

    private fun hookCarParametersKeyboardFlag(ctx: HookContext) {
        val hook = object : MethodHook() {
            override fun afterHookedMethod(param: HookParam) {
                if (!hooksActive()) return
                val carParams = param.result ?: return
                if (!MapsSignatureDiscovery.isCarParamsType(carParams.javaClass)) return
                patchCarParamsFlags(carParams)
            }
        }
        var hooked = 0
        for (method in targets.carParameterMethods) {
            runCatching {
                HookChains.hookMethod(xposed, method, hook)
                log("Hooked car params ${method.declaringClass.simpleName}.${method.name}()")
                hooked++
            }
        }
        installAudit.carParamsHooks = hooked
        if (hooked > 0) {
            log("Hooked getCarParameters-like x$hooked (signature)")
        } else {
            log("WARN no car parameter getters hooked")
        }
    }

    private fun patchCarParamsFlags(carParams: Any) {
        val patch = targets.carParamsPatches.firstOrNull { it.paramsClass.isInstance(carParams) }
            ?: return
        runCatching {
            val trueField = carParams.javaClass.getDeclaredField(patch.forceTrueField)
            trueField.isAccessible = true
            if (!trueField.getBoolean(carParams)) {
                trueField.setBoolean(carParams, true)
                ModuleLog.maps(
                    "MAPS-DRIVE-010",
                    "carParams.${patch.forceTrueField} forced true on ${carParams.javaClass.simpleName}",
                    always = true,
                )
            }
            val falseField = carParams.javaClass.getDeclaredField(patch.forceFalseField)
            falseField.isAccessible = true
            if (falseField.getBoolean(carParams)) {
                falseField.setBoolean(carParams, false)
                ModuleLog.maps(
                    "MAPS-DRIVE-010",
                    "carParams.${patch.forceFalseField} forced false on ${carParams.javaClass.simpleName}",
                    always = true,
                )
            }
        }.onFailure {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "carParams flag patch failed on ${carParams.javaClass.simpleName}: ${it.message}",
                always = true,
            )
        }
    }

    /**
     * AA search can bypass qhf via NavAssistantCallbacks gRPC (aoeb.l).
     * Redirect to native keyboard instead of voice dictation.
     */
    private fun hookMapsVoiceBypass(ctx: HookContext) {
        val redirect = object : MethodHook() {
            override fun beforeHookedMethod(param: HookParam) {
                if (!hooksActive()) return
                if (mapsMicVoiceActive.get() == true) return
                val trigger = param.args.getOrNull(0) as? Int
                ModuleLog.maps(
                    "MAPS-001",
                    "${param.method.declaringClass.simpleName}.${param.method.name}($trigger) voice bypass blocked",
                    always = true
                )
                openNativeKeyboardIfReady()
                blockHookedMethod(param)
            }
        }
        var voiceHooked = 0
        for (method in targets.voiceBypassMethods) {
            runCatching {
                HookChains.hookMethod(xposed, method, redirect)
                log("Hooked voice bypass ${method.declaringClass.simpleName}.${method.name}(int)")
                voiceHooked++
                val siblingHandles = HookChains.hookAllMethods(
                    xposed,
                    method.declaringClass,
                    method.name,
                    redirect,
                )
                voiceHooked += siblingHandles.size - 1
            }
        }
        installAudit.voiceBypassHooks = voiceHooked
        if (voiceHooked == 0) {
            log("WARN no voice bypass methods hooked")
        }
    }

    /**
     * Head-unit search may call into gmm_mic IPC. Mic passthrough is handled on
     * discovered header methods — no short-name tracing.
     */

    /** Rewrite driving-related resource loads so Maps search shows keyboard hint, not voice-only. */
    private fun hookDrivingResourceTrace(ctx: HookContext) {
        val rewriteHook = object : MethodHook() {
            override fun beforeHookedMethod(param: HookParam) {
                if (!hooksActive()) return
                val resId = param.args[0] as? Int ?: return
                val kind = tracedDrivingResKind(resId) ?: return
                val stack = MapsDrivingTrace.formatCallerStack()
                if (kind == "voiceOnly") {
                    storedCtx?.let { interceptVoiceSearchLaunch(it, stack) }
                }
                ModuleLog.maps(
                    "MAPS-DRIVE-008",
                    "$kind res load caller=$stack",
                    always = ModulePrefs.isDebug() || kind == "voiceOnly",
                )
            }

            override fun afterHookedMethod(param: HookParam) {
                if (!hooksActive()) return
                val resId = param.args[0] as? Int ?: return
                val kind = tracedDrivingResKind(resId) ?: return
                val text = when (val result = param.result) {
                    is String -> result
                    is CharSequence -> result.toString()
                    else -> return
                }
                if (kind == "voiceOnly" || kind == "keyboardDenied") {
                    val replacement = resolveSearchHintReplacement(param.thisObject)
                    if (replacement != null && replacement != text) {
                        param.result = replacement
                        ModuleLog.maps(
                            "MAPS-DRIVE-008",
                            "$kind rewritten \"$text\" -> \"$replacement\"",
                            always = true
                        )
                    }
                    if (kind == "voiceOnly") {
                        val stack = MapsDrivingTrace.formatCallerStack()
                        storedCtx?.let { interceptVoiceSearchLaunch(it, stack) }
                    }
                    if (replacement != null && replacement != text) return
                }
                if (ModulePrefs.isDebug()) {
                    ModuleLog.maps(
                        "MAPS-DRIVE-008",
                        "$kind resId=$resId text=\"${text.take(50)}\" " +
                            "stack=${MapsDrivingTrace.formatCallerStack()}",
                        always = true
                    )
                }
            }
        }
        runCatching {
            HookChains.findAndHookMethod(
                xposed,
                android.content.res.Resources::class.java,
                "getString",
                rewriteHook,
                Int::class.javaPrimitiveType!!,
            )
            HookChains.findAndHookMethod(
                xposed,
                android.content.res.Resources::class.java,
                "getText",
                rewriteHook,
                Int::class.javaPrimitiveType!!,
            )
            log("Hooked Resources.getString/getText driving rewrite")
        }.onFailure { log("Failed to hook Resources driving rewrite: ${it.message}") }
    }

    private fun resolveSearchHintReplacement(resourcesObj: Any?): String? {
        val searchId = MapsInstallProbe.searchHintResId
        if (searchId == 0) return "Search"
        return runCatching {
            val res = resourcesObj as? android.content.res.Resources
                ?: return "Search"
            res.getString(searchId)
        }.getOrDefault("Search")
    }

    private fun tracedDrivingResKind(resId: Int): String? {
        if (resId == 0) return null
        return when (resId) {
            MapsInstallProbe.voiceOnlyResId -> "voiceOnly".takeIf { MapsInstallProbe.voiceOnlyResId != 0 }
            MapsInstallProbe.searchHintResId -> "searchHint".takeIf { MapsInstallProbe.searchHintResId != 0 }
            MapsInstallProbe.keyboardDeniedResId -> "keyboardDenied".takeIf {
                MapsInstallProbe.keyboardDeniedResId != 0
            }
            else -> null
        }
    }

    private fun hookProjectedUiLifecycle(ctx: HookContext) {
        runCatching {
            HookChains.findAndHookMethod(xposed, Activity::class.java, "onResume", object : MethodHook() {
                override fun afterHookedMethod(param: HookParam) {
                    val className = (param.thisObject as Activity).javaClass.name
                    when {
                        MapsCarContext.isGhostActivityClass(className) -> {
                            MapsCarContext.onGhostActivityResumed()
                            ensureSignatureHooksReady()
                            if (MapsCarContext.shouldApplyBehavioralHooks()) {
                                MapsCarUiStatePatches.sweepLiveUiStates()
                                resolveRek()
                            }
                            if (ModulePrefs.isDebug()) {
                                ModuleLog.maps(
                                    "MAPS-CAR-CTX",
                                    "GhostActivity resumed count=${MapsCarContext.ghostActivityCount}",
                                    always = true
                                )
                            }
                        }
                        MapsCarContext.isPhoneMapsActivityClass(className) -> {
                            MapsCarContext.onPhoneMapsActivityResumed()
                        }
                    }
                }
            })
            HookChains.findAndHookMethod(xposed, Activity::class.java, "onPause", object : MethodHook() {
                override fun afterHookedMethod(param: HookParam) {
                    val className = (param.thisObject as Activity).javaClass.name
                    when {
                        MapsCarContext.isGhostActivityClass(className) ->
                            MapsCarContext.onGhostActivityPaused()
                        MapsCarContext.isPhoneMapsActivityClass(className) ->
                            MapsCarContext.onPhoneMapsActivityPaused()
                    }
                }
            })
            log("Hooked Activity lifecycle for projected UI gating")
        }.onFailure { log("Failed to hook Activity lifecycle: ${it.message}") }
    }

    private fun hookLazyImeReceiverRegistration(ctx: HookContext) {
        if (ctx.processName != "com.google.android.apps.maps") return
        runCatching {
            HookChains.findAndHookMethod(xposed, Application::class.java, "onCreate", object : MethodHook() {
                override fun afterHookedMethod(param: HookParam) {
                    val app = param.thisObject as Application
                    MapsInstallProbe.resolveFromApplication(app, app.packageName)
                    retryDiscoveryIfEmpty(app)
                    ensureNativeImeReceiver(app)
                }
            })
            log("Hooked Application.onCreate for IME receiver")
        }.onFailure { log("Failed to hook Application.onCreate: ${it.message}") }

        runCatching {
            HookChains.findAndHookMethod(xposed, Activity::class.java, "onResume", object : MethodHook() {
                override fun afterHookedMethod(param: HookParam) {
                    val activity = param.thisObject as Activity
                    if (!activity.javaClass.name.contains("GhostActivity")) return
                    ensureNativeImeReceiver(activity.application)
                    MapsCarUiStatePatches.sweepLiveUiStates()
                    resolveRek()
                }
            })
            log("Hooked Activity.onResume for GhostActivity IME receiver")
        }.onFailure { log("Failed to hook Activity.onResume: ${it.message}") }

        ensureNativeImeReceiver()
    }

    private fun ensureNativeImeReceiver(app: Application? = null) {
        if (imeReceiverRegistered) return
        val application = app ?: runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            Reflect.callStaticMethod(atClass, "currentApplication") as? Application
        }.getOrNull() ?: return

        runCatching {
            val filter = IntentFilter().apply {
                addAction(MapsNativeIme.ACTION_PREPARE)
                addAction(MapsNativeIme.ACTION_OPEN)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    // Gearhead → Maps IME broadcasts must not be gated on lifecycle counters;
                    // GhostActivity resume hooks can lag behind the broadcast.
                    if (!ModulePrefs.isEnabled()) return
                    MapsCarContext.markProjectedKeyboardRequested()
                    when (intent.action) {
                        MapsNativeIme.ACTION_PREPARE -> {
                            ModuleLog.maps("MAPS-002", "broadcast PREPARE_MAPS_NATIVE_IME", always = true)
                            Handler(Looper.getMainLooper()).post {
                                prepareNativeKeyboardBind()
                            }
                        }
                        MapsNativeIme.ACTION_OPEN -> {
                            ModuleLog.maps("MAPS-001", "broadcast OPEN_MAPS_NATIVE_IME", always = true)
                            MapsCarUiStatePatches.sweepLiveUiStates()
                            scheduleOpenNativeKeyboard()
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                application.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                application.registerReceiver(receiver, filter)
            }
            imeReceiverRegistered = true
            log("Registered native IME broadcast receiver")
        }.onFailure { log("Failed to register IME receiver: ${it.message}") }
    }

    private fun scheduleOpenNativeKeyboard() {
        ensureSignatureHooksReady()
        val attempts = longArrayOf(0L, 150L, 400L, 800L, 1500L, 2500L, 4000L, 6000L, 8500L)
        val handler = Handler(Looper.getMainLooper())
        for (delayMs in attempts) {
            handler.postDelayed({
                if (!signatureHooksInstalled) {
                    ensureSignatureHooksReady()
                }
                if (openNativeKeyboardIfReady()) return@postDelayed
                if (delayMs == attempts.last()) {
                    val editText = findGhostSearchEditText()
                    val ghostActivities = countGhostActivities()
                    val msg = buildString {
                        if (editText != null) {
                            append("search EditText visible but no rek — bind failed")
                        } else {
                            append("no cached rek for native keyboard")
                        }
                        append("; ghostActivities=$ghostActivities qhfTapHooks=${installAudit.qhfTapHooks}")
                        append(" kurHooks=${installAudit.kurHintHooks}")
                        append(" sigHooks=$signatureHooksInstalled")
                    }
                    ModuleLog.maps("MAPS-004", msg, always = true)
                }
            }, delayMs)
        }
    }

    private fun countGhostActivities(): Int {
        if (MapsCarContext.ghostActivityCount > 0) return MapsCarContext.ghostActivityCount
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val thread = Reflect.callStaticMethod(atClass, "currentActivityThread")
            val activities = Reflect.getObjectField(thread, "mActivities") as? Map<*, *> ?: return 0
            activities.values.count { record ->
                val activity = Reflect.getObjectField(record, "activity") as? Activity
                activity?.javaClass?.name?.contains("GhostActivity") == true
            }
        }.getOrDefault(0)
    }

    private fun prepareNativeKeyboardBind() {
        ensureSignatureHooksReady()
        MapsCarUiStatePatches.sweepLiveUiStates()
        resolveRek()?.let { rek ->
            val binding = rekBindingFor(rek)
            runCatching {
                MapsBindingDiscovery.invokeBind(rek, binding)
                val bindName = binding?.bindMethod?.name ?: "bind"
                ModuleLog.maps("MAPS-002", "PREPARE rek.$bindName() native keyboard bind", always = true)
            }.onFailure {
                ModuleLog.maps("MAPS-004", "PREPARE rek bind failed: ${it.message}", always = true)
            }
            invokeSnpBindIfPresent()
            return
        }
        ModuleLog.maps("MAPS-004", "PREPARE no rek — trying stock tap path", always = true)
        tryStockSearchTapPath(bindOnly = true)
    }

    private fun invokeSnpBindIfPresent() {
        lastSnp?.get()?.let { snp ->
            val binding = carImeBindingFor(snp) ?: return@let
            runCatching {
                binding.bindMethod.isAccessible = true
                when (binding.bindMethod.parameterCount) {
                    0 -> binding.bindMethod.invoke(snp)
                    else -> binding.bindMethod.invoke(snp, null)
                }
                ModuleLog.maps(
                    "MAPS-003",
                    "${binding.controllerClass.simpleName}.${binding.bindMethod.name}() bind car input",
                    always = true
                )
            }.onFailure {
                ModuleLog.maps("MAPS-004", "car IME bind failed: ${it.message}", always = true)
            }
        }
    }

    private fun invokeSnpShowIfPresent(): Boolean {
        lastSnp?.get()?.let { snp ->
            val binding = carImeBindingFor(snp) ?: return false
            return runCatching {
                binding.showMethod.isAccessible = true
                binding.showMethod.invoke(snp)
                ModuleLog.maps(
                    "MAPS-003",
                    "${binding.controllerClass.simpleName}.${binding.showMethod.name}() show car IME",
                    always = true
                )
                true
            }.getOrElse {
                ModuleLog.maps("MAPS-004", "car IME show failed: ${it.message}", always = true)
                false
            }
        }
        return false
    }

    private fun openNativeKeyboardIfReady(): Boolean {
        resolveRek()?.let { rek ->
            openNativeKeyboard(rek)
            return true
        }
        return tryStockSearchTapPath(bindOnly = false)
    }

    private fun resolveRek(): Any? {
        lastRek?.get()?.let { return it }
        return discoverRekInProcess()?.also { lastRek = WeakReference(it) }
    }

    private fun discoverRekInProcess(): Any? {
        runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val thread = Reflect.callStaticMethod(atClass, "currentActivityThread")
            val activities = Reflect.getObjectField(thread, "mActivities") as? Map<*, *> ?: emptyMap<Any, Any>()
            for (record in activities.values) {
                val activity = Reflect.getObjectField(record, "activity") as? Activity ?: continue
                if (activity.javaClass.name.contains("GhostActivity")) {
                    discoverRekFromRoot(activity, via = "GhostActivity")?.let { return it }
                }
            }
            val services = Reflect.getObjectField(thread, "mServices") as? Map<*, *> ?: emptyMap<Any, Any>()
            val serviceRoots = mutableListOf<Any>()
            for (record in services.values) {
                val service = Reflect.getObjectField(record, "service") ?: continue
                serviceRoots += service
            }
            serviceRoots.sortBy { service ->
                when {
                    service.javaClass.name.contains("GmmCarProjectionService") -> 0
                    service.javaClass.name.contains("CarNavigationProviderService") -> 1
                    else -> 2
                }
            }
            for (service in serviceRoots) {
                discoverRekFromRoot(service, via = service.javaClass.simpleName)?.let { return it }
            }
            for (record in activities.values) {
                val activity = Reflect.getObjectField(record, "activity") as? Activity ?: continue
                discoverRekFromRoot(activity, via = activity.javaClass.simpleName)?.let { return it }
            }
            discoverRekViaKnownHeaderTypes()?.let { return it }
            discoverSearchHeaderFromActivities()?.let { header ->
                cacheRekFromHeader(header)?.let { return it }
                resolveOpenerForHeader(header, selectSearchHeaderTap(header) ?: return@let)?.let { return it }
            }
        }.onFailure {
            debug("discoverRek failed: ${it.message}")
        }
        return null
    }

    private fun discoverRekFromRoot(root: Any, via: String): Any? {
        if (root is Activity) {
            findSearchEditText(root)?.let { editText ->
                scanForRekMatchingEditText(root, editText, depth = 0, maxDepth = 7)?.let { rek ->
                    ModuleLog.maps(
                        "MAPS-000",
                        "discovered rek via search EditText on $via (${rek.javaClass.simpleName})",
                        always = true
                    )
                    return rek
                }
                ModuleLog.maps("MAPS-000", "search EditText on $via — scanning for rek", always = true)
            }
        }
        discoverQhfHeader(root)?.let { qhf ->
            cacheRekFromQhf(qhf)?.let { rek ->
                ModuleLog.maps("MAPS-000", "discovered rek via header on $via", always = true)
                return rek
            }
        }
        scanForRek(root, depth = 0, maxDepth = 8)?.let { rek ->
            ModuleLog.maps(
                "MAPS-000",
                "discovered rek via $via scan (${rek.javaClass.simpleName})",
                always = true
            )
            return rek
        }
        return null
    }

    /** Walk live objects for a discovered qoq-style header and return field-b opener. */
    private fun discoverRekViaKnownHeaderTypes(): Any? {
        if (!::targets.isInitialized) return null
        val headerTypes = targets.searchHeaderTaps.map { it.headerClass }.distinct()
        if (headerTypes.isEmpty()) return null
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val thread = Reflect.callStaticMethod(atClass, "currentActivityThread")
            val roots = mutableListOf<Any>()
            (Reflect.getObjectField(thread, "mActivities") as? Map<*, *>)?.values?.forEach { record ->
                Reflect.getObjectField(record, "activity")?.let { roots.add(it) }
            }
            (Reflect.getObjectField(thread, "mServices") as? Map<*, *>)?.values?.forEach { record ->
                Reflect.getObjectField(record, "service")?.let { roots.add(it) }
            }
            Reflect.callStaticMethod(atClass, "currentApplication")?.let { roots.add(it) }
            for (root in roots) {
                for (headerType in headerTypes) {
                    scanForHeaderInstance(root, headerType, depth = 0, maxDepth = 9)?.let { header ->
                        cacheRekFromQhf(header)?.let { rek ->
                            ModuleLog.maps(
                                "MAPS-000",
                                "discovered rek via ${headerType.simpleName} instance",
                                always = true
                            )
                            return rek
                        }
                    }
                }
            }
            null
        }.getOrNull()
    }

    private fun scanForHeaderInstance(obj: Any, headerType: Class<*>, depth: Int, maxDepth: Int): Any? {
        if (depth > maxDepth) return null
        if (headerType.isInstance(obj)) return obj
        if (obj is View) return null
        for (field in obj.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
            if (View::class.java.isAssignableFrom(field.type)) continue
            runCatching {
                field.isAccessible = true
                val value = field.get(obj) ?: return@runCatching
                scanForHeaderInstance(value, headerType, depth + 1, maxDepth)?.let { return it }
            }
        }
        return null
    }

    private fun findGhostSearchEditText(): View? {
        runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val thread = Reflect.callStaticMethod(atClass, "currentActivityThread")
            val activities = Reflect.getObjectField(thread, "mActivities") as? Map<*, *> ?: return null
            for (record in activities.values) {
                val activity = Reflect.getObjectField(record, "activity") as? Activity ?: continue
                if (!activity.javaClass.name.contains("GhostActivity")) continue
                findSearchEditText(activity)?.let { return it }
            }
        }
        return null
    }

    private fun findSearchEditText(activity: Activity): View? {
        val resId = runCatching {
            activity.resources.getIdentifier(
                "destination_input_keyboard_search_edit_text",
                "id",
                activity.packageName
            )
        }.getOrNull()?.takeIf { it != 0 } ?: 0x7f0b02d0
        val root = activity.window?.decorView ?: return null
        return findViewByIdRecursive(root, resId)
    }

    private fun findViewByIdRecursive(root: View, id: Int): View? {
        if (root.id == id) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findViewByIdRecursive(root.getChildAt(i), id)?.let { return it }
            }
        }
        return null
    }

    private fun scanForRekMatchingEditText(obj: Any, editText: View, depth: Int, maxDepth: Int): Any? {
        if (depth > maxDepth) return null
        if (isRekLike(obj) && rekOwnsEditText(obj, editText)) return obj
        cacheRekFromQhf(obj)?.let { rek ->
            if (rekOwnsEditText(rek, editText)) return rek
        }
        MapsSignatureDiscovery.findRekFieldOnHeader(obj)?.let { (_, opener) ->
            if (isRekLike(opener) && rekOwnsEditText(opener, editText)) return opener
        }
        if (obj is View) return null
        for (field in obj.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
            if (View::class.java.isAssignableFrom(field.type)) continue
            runCatching {
                field.isAccessible = true
                val value = field.get(obj) ?: return@runCatching
                scanForRekMatchingEditText(value, editText, depth + 1, maxDepth)?.let { return it }
            }
        }
        return null
    }

    private fun rekOwnsEditText(rek: Any, editText: View): Boolean {
        val binding = rekBindingFor(rek)
        val anchor = MapsBindingDiscovery.viewAnchor(rek, binding)
        return anchor == editText
    }

    private fun discoverQhfHeader(root: Any): Any? = scanForQhf(root, depth = 0, maxDepth = 7)

    private fun scanForQhf(obj: Any, depth: Int, maxDepth: Int): Any? {
        if (depth > maxDepth) return null
        if (isQhfHeader(obj)) return obj
        if (obj is View) return null
        for (field in obj.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
            if (View::class.java.isAssignableFrom(field.type)) continue
            runCatching {
                field.isAccessible = true
                val value = field.get(obj) ?: return@runCatching
                scanForQhf(value, depth + 1, maxDepth)?.let { return it }
            }
        }
        return null
    }

    private fun isQhfHeader(obj: Any): Boolean {
        if (MapsSignatureDiscovery.isDiscoveredHeaderClass(obj.javaClass, targets)) return true
        return MapsSignatureDiscovery.findRekFieldOnHeader(obj) != null
    }

    /**
     * When qhf.l hook fails to install, invoke stock search tap reflectively.
     * With driving flags spoofed, qhf.l() should call rek.d() internally.
     */
    private fun tryStockSearchTapPath(bindOnly: Boolean): Boolean {
        val header = discoverSearchHeaderFromActivities() ?: return false
        val tap = selectSearchHeaderTap(header) ?: return false
        val tapName = tap.tapMethod.name
        return runCatching {
            ModuleLog.maps("MAPS-001", "reflective ${header.javaClass.simpleName}.$tapName() search tap", always = true)
            tap.rekFieldName.let { fieldName ->
                runCatching { Reflect.getObjectField(header, fieldName) }.getOrNull()?.let { opener ->
                    openNativeKeyboard(opener, showCarImeOverlay = !bindOnly)
                    return true
                }
            }
            Reflect.callMethod(header, tapName)
            val rek = cacheRekFromHeader(header) ?: resolveRek()
            if (rek == null) return false
            openNativeKeyboard(rek, showCarImeOverlay = !bindOnly)
            true
        }.getOrElse {
            ModuleLog.maps("MAPS-004", "reflective search tap failed: ${it.message}", always = true)
            false
        }
    }

    private fun effectiveSearchHeaderTap(
        header: Any,
        tap: MapsSignatureDiscovery.SearchHeaderTap,
    ): MapsSignatureDiscovery.SearchHeaderTap {
        MapsSignatureDiscovery.findSearchHeaderTap(header.javaClass)?.let { return it }
        val runtimeClass = header.javaClass
        if (tap.headerClass.isAssignableFrom(runtimeClass) && runtimeClass != tap.headerClass) {
            MapsSignatureDiscovery.findSearchHeaderTap(runtimeClass)?.let { return it }
        }
        return tap
    }

    private fun resolveOpenerForHeader(
        header: Any,
        tap: MapsSignatureDiscovery.SearchHeaderTap,
    ): Any? {
        runCatching {
            Reflect.getObjectField(header, tap.rekFieldName)
        }.getOrNull()?.takeIf { isRekLike(it) }?.let { return it }

        MapsSignatureDiscovery.findRekFieldOnHeader(header)?.second?.takeIf { isRekLike(it) }?.let { return it }

        for (field in header.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers)) continue
            runCatching {
                field.isAccessible = true
                val value = field.get(header) ?: return@runCatching
                if (isRekLike(value)) return value
            }
        }
        return null
    }

    private fun finishSearchTapHook(param: HookParam, classLoader: ClassLoader, returnType: Class<*>?) {
        val done = blhxDone(classLoader, returnType)
        if (done != null) {
            param.result = done
            return
        }
        if (returnType == Void.TYPE || returnType == Void::class.java) {
            param.result = null
            return
        }
        ModuleLog.maps(
            "MAPS-004",
            "no unit result for ${returnType?.simpleName ?: "?"} — blocking original anyway",
            always = true,
        )
        param.result = null
    }

    private fun selectSearchHeaderTap(header: Any): MapsSignatureDiscovery.SearchHeaderTap? {
        val uiStateTypes = targets.uiStateTypes.toSet()
        if (uiStateTypes.isNotEmpty()) {
            targets.searchHeaderTaps.firstOrNull { tap ->
                tap.headerClass.isInstance(header) &&
                    (tap.headerClass.declaredConstructors.any { ctor ->
                        ctor.parameterTypes.any { it in uiStateTypes }
                    } || header.javaClass.declaredMethods.any { method ->
                        method.parameterCount == 0 && method.returnType in uiStateTypes
                    })
            }?.let { return it }
        }
        return targets.searchHeaderTaps.firstOrNull { it.headerClass.isInstance(header) }
            ?: targets.searchHeaderTaps.firstOrNull()
    }

    private fun discoverSearchHeaderFromActivities(): Any? {
        runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val thread = Reflect.callStaticMethod(atClass, "currentActivityThread")
            val activities = Reflect.getObjectField(thread, "mActivities") as? Map<*, *> ?: emptyMap<Any, Any>()
            for (record in activities.values) {
                val activity = Reflect.getObjectField(record, "activity") ?: continue
                discoverQhfHeader(activity)?.let { return it }
            }
            val services = Reflect.getObjectField(thread, "mServices") as? Map<*, *> ?: emptyMap<Any, Any>()
            for (record in services.values) {
                val service = Reflect.getObjectField(record, "service") ?: continue
                discoverQhfHeader(service)?.let { return it }
            }
            if (::targets.isInitialized) {
                val app = Reflect.callStaticMethod(atClass, "currentApplication")
                if (app != null) {
                    for (tap in targets.searchHeaderTaps) {
                        scanForHeaderInstance(app, tap.headerClass, depth = 0, maxDepth = 9)?.let { return it }
                    }
                }
            }
        }
        return null
    }

    private fun scanForRek(obj: Any, depth: Int, maxDepth: Int): Any? {
        if (depth > maxDepth) return null
        if (isRekLike(obj)) return obj
        cacheRekFromHeader(obj)?.let { return it }
        if (obj is View) return null
        for (field in obj.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
            if (View::class.java.isAssignableFrom(field.type)) continue
            runCatching {
                field.isAccessible = true
                val value = field.get(obj) ?: return@runCatching
                if (isRekLike(value)) return value
                scanForRek(value, depth + 1, maxDepth)?.let { return it }
            }
        }
        return null
    }

    private fun cacheRekFromHeader(header: Any): Any? {
        val pair = MapsSignatureDiscovery.findRekFieldOnHeader(header) ?: return null
        val rek = pair.second
        if (!isRekLike(rek)) return null
        lastRek = WeakReference(rek)
        return rek
    }

    private fun cacheRekFromQhf(header: Any): Any? = cacheRekFromHeader(header)

    private fun isRekLikeType(type: Class<*>): Boolean =
        MapsSignatureDiscovery.isRekFieldType(type)

    private fun isRekLike(obj: Any): Boolean = isRekLikeType(obj.javaClass)

    /**
     * Stock Maps car IME bind via rek.d().
     * @param showCarImeOverlay when true, also attempt reh.b() show on View-anchored overlays.
     *   Car-search header taps must pass false — that path only needs d() + skip original.
     */
    private fun openNativeKeyboard(rek: Any, showCarImeOverlay: Boolean = true) {
        if (!isRekLike(rek)) {
            ModuleLog.maps("MAPS-004", "openNativeKeyboard rejected ${rek.javaClass.name}", always = true)
            return
        }
        lastRek = WeakReference(rek)
        val binding = rekBindingFor(rek)
        runCatching {
            MapsBindingDiscovery.invokeBind(rek, binding)
            val bindName = binding?.bindMethod?.name ?: MapsBindingDiscovery.findBindMethod(rek.javaClass)?.name ?: "bind"
            ModuleLog.maps("MAPS-002", "rek.$bindName() native keyboard bind", always = true)
        }.onFailure {
            ModuleLog.maps("MAPS-004", "rek bind failed: ${it.message}", always = true)
            return
        }
        if (!showCarImeOverlay) {
            ModuleLog.maps("MAPS-002", "rek bind-only (skip IME show)", always = true)
            return
        }
        invokeSnpBindIfPresent()
        if (rek.javaClass.isInterface || !hasViewAnchor(rek, binding)) {
            if (invokeSnpShowIfPresent()) {
                ModuleLog.maps("MAPS-003", "car IME show after interface rek bind", always = true)
                return
            }
            ModuleLog.maps("MAPS-002", "rek bind-only (no View anchor / interface)", always = true)
            return
        }
        scheduleShowCarIme(rek, binding)
    }

    private fun hasViewAnchor(rek: Any, binding: MapsBindingDiscovery.RekOverlayBinding? = rekBindingFor(rek)): Boolean {
        if (MapsBindingDiscovery.viewAnchor(rek, binding) != null) return true
        return rek.javaClass.declaredFields.any {
            !Modifier.isStatic(it.modifiers) && View::class.java.isAssignableFrom(it.type)
        }
    }

    private fun scheduleShowCarIme(rek: Any, binding: MapsBindingDiscovery.RekOverlayBinding? = rekBindingFor(rek)) {
        val showIme = Runnable {
            if (invokeSnpShowIfPresent()) return@Runnable
            val rehBinding = rehBindingFor(rek)
            if (MapsBindingDiscovery.invokeRehShow(rek, rehBinding)) {
                val showName = rehBinding?.showMethod?.name ?: "show"
                ModuleLog.maps("MAPS-003", "reh.$showName() native car IME show", always = true)
            } else {
                ModuleLog.maps("MAPS-004", "reh show failed on ${rek.javaClass.name}", always = true)
            }
        }
        val anchor = MapsBindingDiscovery.viewAnchor(rek, binding)
        if (anchor != null) {
            anchor.post(showIme)
        } else {
            showIme.run()
        }
    }

    private fun findRehController(overlay: Any): Any? {
        val binding = rehBindingFor(overlay) ?: return null
        return runCatching {
            val field = overlay.javaClass.getDeclaredField(binding.controllerFieldName)
            field.isAccessible = true
            field.get(overlay)
        }.getOrNull()
    }

    private fun blhxDone(classLoader: ClassLoader, returnType: Class<*>? = null): Any? {
        // Resolve per tap — never cache live singletons across types (GC heap corruption).
        if (returnType != null && returnType != Void.TYPE && returnType != Void::class.java) {
            return unitSingleton(returnType)
        }
        return null
    }

    private fun unitSingleton(returnType: Class<*>): Any? {
        return runCatching {
            for (field in returnType.declaredFields) {
                if (!Modifier.isStatic(field.modifiers)) continue
                if (!returnType.isAssignableFrom(field.type)) continue
                field.isAccessible = true
                val value = field.get(null) ?: continue
                if (returnType.isInstance(value)) return value
            }
            null
        }.getOrNull()
    }

    private fun debugEntry(message: String) {
        if (ModulePrefs.isDebug()) {
            ModuleLog.maps("DEBUG", message)
        }
    }

    private fun debug(message: String) {
        if (ModulePrefs.isDebug()) {
            ModuleLog.maps("HOOK", message)
        }
    }

    private fun log(message: String) {
        ModuleLog.maps("HOOK", message, always = true)
    }

    private fun rekBindingFor(rek: Any): MapsBindingDiscovery.RekOverlayBinding? {
        if (!::targets.isInitialized) return MapsBindingDiscovery.bindingForOverlay(rek)
        return targets.rekBindings.firstOrNull { it.overlayClass.isInstance(rek) }
            ?: MapsBindingDiscovery.bindingForOverlay(rek)
    }

    private fun rehBindingFor(rek: Any): MapsBindingDiscovery.RehShowBinding? {
        if (!::targets.isInitialized) return MapsBindingDiscovery.discoverRehShowBinding(rek.javaClass)
        return targets.rehShowBindings.firstOrNull { it.overlayClass.isInstance(rek) }
            ?: MapsBindingDiscovery.discoverRehShowBinding(rek.javaClass)
    }

    private fun carImeBindingFor(snp: Any): MapsBindingDiscovery.CarImeBinding? {
        if (!::targets.isInitialized) return MapsBindingDiscovery.discoverCarImeBinding(snp.javaClass)
        return targets.carImeBindings.firstOrNull { it.controllerClass.isInstance(snp) }
            ?: MapsBindingDiscovery.discoverCarImeBinding(snp.javaClass)
    }
}
