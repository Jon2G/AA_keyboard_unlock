package com.jon2g.aa_keyboard_unlock.hooks

import android.content.Context
import android.view.View
import com.jon2g.aa_keyboard_unlock.ModuleLog
import com.jon2g.aa_keyboard_unlock.xposed.DexHooks
import com.jon2g.aa_keyboard_unlock.xposed.HookContext
import com.jon2g.aa_keyboard_unlock.xposed.Reflect
import dalvik.system.DexFile
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.zip.ZipFile

/**
 * Find Maps Car keyboard / driving-detection types by API shape, not obfuscated short names.
 */
object MapsSignatureDiscovery {
    data class SearchHeaderTap(
        val headerClass: Class<*>,
        val tapMethod: Method,
        val rekFieldName: String,
    )

    data class ScanStats(
        var pathsScanned: Int = 0,
        var dexOpenFailures: Int = 0,
        var dexEntries: Int = 0,
        var obfuscatedEntries: Int = 0,
        var classesLoaded: Int = 0,
        var loadFailures: Int = 0,
        var coroutineSkipped: Int = 0,
        var nearHint: Int = 0,
        var nearRekLoose: Int = 0,
        var nearRekStrict: Int = 0,
        var nearIme: Int = 0,
        var nearHeaderTap: Int = 0,
        var nearCarParams: Int = 0,
        var firstLoadError: String? = null,
        var firstDexError: String? = null,
    )

    data class DiscoveredTargets(
        val hintMethods: List<Method> = emptyList(),
        val rekOverlayTypes: List<Class<*>> = emptyList(),
        val carImeTypes: List<Class<*>> = emptyList(),
        val searchHeaderTaps: List<SearchHeaderTap> = emptyList(),
        val carParameterMethods: List<Method> = emptyList(),
        val keyboardRestrictedMethods: List<Method> = emptyList(),
        val voiceBypassMethods: List<Method> = emptyList(),
        val headerRestrictionConstructors: List<Constructor<*>> = emptyList(),
        /** Car search HeaderViewModel UiState types (isMicRestricted/isKeyboardRestricted ctor). */
        val uiStateTypes: List<Class<*>> = emptyList(),
        val rekBindings: List<MapsBindingDiscovery.RekOverlayBinding> = emptyList(),
        val carImeBindings: List<MapsBindingDiscovery.CarImeBinding> = emptyList(),
        val carParamsPatches: List<MapsBindingDiscovery.CarParamsPatch> = emptyList(),
        val rehShowBindings: List<MapsBindingDiscovery.RehShowBinding> = emptyList(),
        val stats: ScanStats = ScanStats(),
        val fromCache: Boolean = false,
    ) {
        fun hasKeyboardPath(): Boolean =
            rekBindings.isNotEmpty() || carImeBindings.isNotEmpty()

        fun isEffectivelyEmpty(): Boolean =
            hintMethods.isEmpty() &&
                rekOverlayTypes.isEmpty() &&
                searchHeaderTaps.isEmpty() &&
                carImeTypes.isEmpty()

        /** True when driving-hint hooks may install but QWERTY open path is still missing. */
        fun isKeyboardDiscoveryIncomplete(): Boolean =
            searchHeaderTaps.isNotEmpty() && !hasKeyboardPath()

        fun toCachePayload(): DiscoveryCache.CachePayload {
            val members = mutableListOf<DiscoveryCache.MemberRef>()
            hintMethods.forEach { members += DiscoveryCache.methodRef(it, "hint") }
            rekOverlayTypes.forEach { members += DiscoveryCache.classRef(it, "rek") }
            carImeTypes.forEach { members += DiscoveryCache.classRef(it, "car_ime") }
            searchHeaderTaps.forEach {
                members += DiscoveryCache.methodRef(it.tapMethod, "header_tap|${it.rekFieldName}")
            }
            carParameterMethods.forEach { members += DiscoveryCache.methodRef(it, "car_params") }
            keyboardRestrictedMethods.forEach { members += DiscoveryCache.methodRef(it, "kbd_restricted") }
            voiceBypassMethods.forEach { members += DiscoveryCache.methodRef(it, "voice_bypass") }
            headerRestrictionConstructors.forEach {
                members += DiscoveryCache.ctorRef(it, "header_restrict_ctor")
            }
            uiStateTypes.forEach { members += DiscoveryCache.classRef(it, "ui_state") }
            rekBindings.forEach { binding ->
                members += DiscoveryCache.methodRef(binding.bindMethod, "rek_bind|${binding.overlayClass.name}")
                binding.anchorMethod?.let {
                    members += DiscoveryCache.methodRef(it, "rek_anchor|${binding.overlayClass.name}")
                }
                binding.multiArgMethod?.let {
                    members += DiscoveryCache.methodRef(it, "rek_multi|${binding.overlayClass.name}")
                }
            }
            carImeBindings.forEach { binding ->
                members += DiscoveryCache.methodRef(binding.bindMethod, "car_ime_bind|${binding.controllerClass.name}")
                members += DiscoveryCache.methodRef(binding.showMethod, "car_ime_show|${binding.controllerClass.name}")
            }
            carParamsPatches.forEach { patch ->
                members += DiscoveryCache.MemberRef(
                    kind = DiscoveryCache.MemberRef.Kind.METHOD,
                    className = patch.paramsClass.name,
                    memberName = patch.forceTrueField,
                    tag = "car_params_true|${patch.paramsClass.name}",
                )
                members += DiscoveryCache.MemberRef(
                    kind = DiscoveryCache.MemberRef.Kind.METHOD,
                    className = patch.paramsClass.name,
                    memberName = patch.forceFalseField,
                    tag = "car_params_false|${patch.paramsClass.name}",
                )
            }
            rehShowBindings.forEach { binding ->
                members += DiscoveryCache.methodRef(
                    binding.showMethod,
                    "reh_show|${binding.overlayClass.name}|${binding.controllerFieldName}",
                )
            }
            return DiscoveryCache.CachePayload(members)
        }
    }

    @Volatile
    private var cached: DiscoveredTargets? = null

    @Volatile
    private var lastStats: ScanStats = ScanStats()

    @Volatile
    private var pendingPersist = false

    fun lastScanStats(): ScanStats = lastStats

    fun needsPersistRetry(): Boolean = pendingPersist

    fun persistPending(ctx: HookContext, targets: DiscoveredTargets): Boolean {
        val hostCtx = GearheadSignatureDiscovery.resolveHostContext() ?: return false
        if (targets.isEffectivelyEmpty()) {
            pendingPersist = false
            return false
        }
        val fingerprint = DiscoveryCache.packageFingerprint(hostCtx, ctx.packageName) ?: return false
        saveDiscoveryCache(hostCtx, fingerprint, targets)
        return true
    }

    fun discover(ctx: HookContext, force: Boolean = false, allowScan: Boolean = true): DiscoveredTargets {
        val profiler = StartupProfiler.current()
        if (!force) {
            cached?.let {
                profiler?.cacheResult = "MEMO"
                return it
            }
        } else {
            cached = null
        }

        val hostCtx = GearheadSignatureDiscovery.resolveCacheContext(ctx.packageName)
        val fingerprint = hostCtx?.let {
            DiscoveryCache.packageFingerprint(it, ctx.packageName)
        }

        if (!force && hostCtx != null && fingerprint != null) {
            val payload = profiler?.phase("discover_cache") {
                DiscoveryCache.load(hostCtx, DiscoveryCache.Namespace.MAPS, fingerprint)
            } ?: DiscoveryCache.load(hostCtx, DiscoveryCache.Namespace.MAPS, fingerprint)
            if (payload != null) {
                when {
                    !isCachePayloadComplete(payload) -> {
                        DiscoveryCache.logMiss(
                            ModuleLog.Process.MAPS,
                            DiscoveryCache.Namespace.MAPS,
                            fingerprint,
                            "incomplete_cache",
                        )
                    }
                    else -> {
                        val resolved = resolveFromCache(ctx.classLoader, payload)
                        when {
                            resolved == null || resolved.isEffectivelyEmpty() -> {
                                DiscoveryCache.logMiss(
                                    ModuleLog.Process.MAPS,
                                    DiscoveryCache.Namespace.MAPS,
                                    fingerprint,
                                    "resolve_failed",
                                )
                            }
                            resolved.carParamsPatches.isEmpty() &&
                                resolved.carParameterMethods.isNotEmpty() -> {
                                DiscoveryCache.logMiss(
                                    ModuleLog.Process.MAPS,
                                    DiscoveryCache.Namespace.MAPS,
                                    fingerprint,
                                    "car_params_unresolved",
                                )
                            }
                            else -> {
                                DiscoveryCache.logHit(
                                    ModuleLog.Process.MAPS,
                                    DiscoveryCache.Namespace.MAPS,
                                    fingerprint,
                                    payload.members.size,
                                )
                                profiler?.cacheResult = "HIT"
                                val enriched = profiler?.phase("discover_enrich") {
                                    enrichGaps(ctx, resolved)
                                } ?: enrichGaps(ctx, resolved)
                                saveDiscoveryCache(hostCtx, fingerprint, enriched)
                                cached = enriched
                                lastStats = enriched.stats
                                return enriched
                            }
                        }
                    }
                }
            } else {
                DiscoveryCache.logMiss(
                    ModuleLog.Process.MAPS,
                    DiscoveryCache.Namespace.MAPS,
                    fingerprint,
                    "no_entry",
                )
            }
        } else if (fingerprint != null) {
            profiler?.cacheResult = if (force) "MISS" else "DEFERRED"
            DiscoveryCache.logMiss(
                ModuleLog.Process.MAPS,
                DiscoveryCache.Namespace.MAPS,
                fingerprint,
                if (force) "forced" else "no_context",
            )
        }

        if (profiler?.cacheResult == "unknown") {
            profiler.cacheResult = "MISS"
        }
        if (!allowScan) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "dex scan deferred (cache miss) — will run on background thread",
                always = true,
            )
            return DiscoveredTargets(fromCache = false)
        }
        val scanned = runCatching {
            profiler?.phase("discover_scan") { scan(ctx) } ?: scan(ctx)
        }.getOrElse { error ->
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "discover scan failed: ${error.javaClass.simpleName}: ${error.message}",
                always = true,
            )
            DiscoveredTargets(stats = ScanStats())
        }
        val targets = profiler?.phase("discover_enrich") { enrichGaps(ctx, scanned) } ?: enrichGaps(ctx, scanned)
        cached = targets
        lastStats = targets.stats
        if (targets.isKeyboardDiscoveryIncomplete()) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "WARN discovery missing rek/IME bindings — cache not persisted; will retry",
                always = true,
            )
        } else if (hostCtx != null && fingerprint != null && !targets.isEffectivelyEmpty()) {
            saveDiscoveryCache(hostCtx, fingerprint, targets)
        } else if (!targets.isEffectivelyEmpty()) {
            pendingPersist = true
        }
        logDiscovery(targets)
        return targets
    }

    private fun saveDiscoveryCache(
        hostCtx: Context,
        fingerprint: String,
        targets: DiscoveredTargets,
    ) {
        if (targets.uiStateTypes.isEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "WARN cache write without UiState — header/hint/rek targets still persisted",
                always = true,
            )
        }
        val payload = targets.toCachePayload()
        // Preserve Maps driving-signal ingress tags written by MapsDrivingSignalHooks.
        val prior = DiscoveryCache.load(hostCtx, DiscoveryCache.Namespace.MAPS, fingerprint)
        val sensorMembers = prior?.members?.filter {
            it.tag == "maps-sensor-consumer" || it.tag == "maps-sensor-setter"
        }.orEmpty()
        val merged = if (sensorMembers.isEmpty()) {
            payload
        } else {
            DiscoveryCache.CachePayload(payload.members + sensorMembers)
        }
        DiscoveryCache.save(hostCtx, DiscoveryCache.Namespace.MAPS, fingerprint, merged)
        DiscoveryCache.logWrite(
            ModuleLog.Process.MAPS,
            DiscoveryCache.Namespace.MAPS,
            fingerprint,
            merged.members.size,
        )
        pendingPersist = false
    }

    fun invalidate() {
        cached = null
        pendingPersist = false
        GearheadSignatureDiscovery.resolveHostContext()?.let {
            DiscoveryCache.clear(it, DiscoveryCache.Namespace.MAPS)
        }
    }

    /** Full dex scan for offline regression fixtures (no cache read/write). */
    fun discoverForOfflineTest(ctx: HookContext): DiscoveredTargets {
        cached = null
        val scanned = runCatching { scan(ctx) }.getOrElse { error ->
            DiscoveredTargets(stats = ScanStats(firstDexError = error.message))
        }
        return enrichGaps(ctx, scanned)
    }

    private fun attachBindings(targets: DiscoveredTargets): DiscoveredTargets {
        val rekTypes = linkedSetOf<Class<*>>()
        rekTypes += targets.rekOverlayTypes
        for (tap in targets.searchHeaderTaps) {
            runCatching {
                rekTypes += tap.headerClass.getDeclaredField(tap.rekFieldName).type
            }
        }
        val rekBindings = rekTypes
            .mapNotNull { MapsBindingDiscovery.discoverRekOverlayBindingForType(it) }
            .distinctBy { it.overlayClass.name }
        val carImeBindings = targets.carImeTypes
            .mapNotNull { MapsBindingDiscovery.discoverCarImeBinding(it) }
            .distinctBy { it.controllerClass.name }
        val carParamsPatches = targets.carParameterMethods
            .map { method -> method.returnType to method }
            .distinctBy { (type, _) -> type.name }
            .mapNotNull { (type, method) ->
                MapsBindingDiscovery.discoverCarParamsPatch(type, method)
            }
        val rehShowBindings = rekTypes
            .mapNotNull { MapsBindingDiscovery.discoverRehShowBinding(it) }
            .distinctBy { "${it.overlayClass.name}|${it.controllerFieldName}" }
        val mergedRekTypes = linkedSetOf<Class<*>>()
        mergedRekTypes += targets.rekOverlayTypes
        mergedRekTypes += rekBindings.map { it.overlayClass }
        val mergedImeTypes = linkedSetOf<Class<*>>()
        mergedImeTypes += targets.carImeTypes
        mergedImeTypes += carImeBindings.map { it.controllerClass }
        return targets.copy(
            rekOverlayTypes = mergedRekTypes.toList(),
            carImeTypes = mergedImeTypes.toList(),
            rekBindings = rekBindings,
            carImeBindings = carImeBindings,
            carParamsPatches = carParamsPatches,
            rehShowBindings = rehShowBindings,
        )
    }

    private fun resolveFromCache(
        classLoader: ClassLoader,
        payload: DiscoveryCache.CachePayload,
    ): DiscoveredTargets? {
        fun methods(tag: String) = payload.members
            .filter { it.tag == tag }
            .mapNotNull { DiscoveryCache.resolveMethod(classLoader, it) }

        fun classes(tag: String) = payload.members
            .filter { it.tag == tag }
            .mapNotNull { DiscoveryCache.resolveClass(classLoader, it) }

        val headerTaps = payload.members
            .filter { it.tag.startsWith("header_tap") }
            .mapNotNull { ref ->
                val method = DiscoveryCache.resolveMethod(classLoader, ref) ?: return@mapNotNull null
                val field = ref.tag.substringAfter('|', missingDelimiterValue = "")
                if (field.isEmpty()) return@mapNotNull null
                SearchHeaderTap(
                    headerClass = method.declaringClass,
                    tapMethod = method,
                    rekFieldName = field,
                )
            }

        return attachBindings(
            DiscoveredTargets(
            hintMethods = methods("hint"),
            rekOverlayTypes = classes("rek"),
            carImeTypes = classes("car_ime"),
            searchHeaderTaps = headerTaps,
            carParameterMethods = methods("car_params"),
            keyboardRestrictedMethods = methods("kbd_restricted"),
            voiceBypassMethods = methods("voice_bypass"),
            headerRestrictionConstructors = payload.members
                .filter { it.tag == "header_restrict_ctor" }
                .mapNotNull { DiscoveryCache.resolveConstructor(classLoader, it) },
            uiStateTypes = classes("ui_state"),
            stats = ScanStats(),
            fromCache = true,
            ),
        )
    }

    private fun scan(ctx: HookContext): DiscoveredTargets {
        val stats = ScanStats()
        val hints = mutableListOf<Method>()
        val rekTypes = linkedSetOf<Class<*>>()
        val rekLooseTypes = linkedSetOf<Class<*>>()
        val carImeTypes = linkedSetOf<Class<*>>()
        val headerTaps = linkedSetOf<SearchHeaderTap>()
        val carParamMethods = linkedSetOf<Method>()
        val restrictedMethods = linkedSetOf<Method>()
        val voiceMethods = linkedSetOf<Method>()
        val headerCtors = linkedSetOf<Constructor<*>>()
        val uiStateTypes = linkedSetOf<Class<*>>()
        val seen = mutableSetOf<String>()

        val paths = ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }
        stats.pathsScanned = paths.size
        ModuleLog.maps(
            "MAPS-DRIVE-010",
            "dex scan starting paths=${paths.size} ${paths.joinToString { it.substringAfterLast('/') }}",
            always = true
        )

        val entrySamples = mutableListOf<String>()

        // Prefer ClassLoader dexElements (all multidex already mapped). DexFile(apkPath) often
        // only enumerates classes.dex and misses UiState/controllers in classes5+.
        val dexFiles = collectDexFiles(ctx.classLoader, paths, ctx.packageName)
        ModuleLog.maps(
            "MAPS-DRIVE-010",
            "dex sources=${dexFiles.size} (classLoader+apk multidex)",
            always = true
        )

        for ((label, dex) in dexFiles) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val rawName = entries.nextElement()
                    stats.dexEntries++
                    val name = normalizeDexClassName(rawName)
                    if (entrySamples.size < 8 && isObfuscatedMapsClass(name)) {
                        entrySamples += name
                    } else if (entrySamples.size < 5) {
                        entrySamples += rawName
                    }
                    if (!isObfuscatedMapsClass(name)) continue
                    stats.obfuscatedEntries++
                    if (!seen.add(name)) continue

                    val clazz = loadObfuscatedClass(ctx.classLoader, name)
                    if (clazz == null) {
                        stats.loadFailures++
                        if (stats.firstLoadError == null) {
                            stats.firstLoadError = "$name: ClassNotFoundException"
                        }
                    } else {
                        stats.classesLoaded++
                        if (clazz.isInterface || isCoroutineLike(clazz)) {
                            stats.coroutineSkipped++
                        } else {
                            runCatching {
                                inspectClass(
                                    clazz,
                                    hints,
                                    rekTypes,
                                    rekLooseTypes,
                                    carImeTypes,
                                    headerTaps,
                                    carParamMethods,
                                    restrictedMethods,
                                    voiceMethods,
                                    headerCtors,
                                    uiStateTypes,
                                    stats,
                                )
                            }.onFailure { error ->
                                if (stats.firstLoadError == null) {
                                    stats.firstLoadError =
                                        "inspect ${clazz.simpleName}: ${error.javaClass.simpleName}: ${error.message}"
                                }
                            }
                        }
                    }
                }
            }.onFailure { error ->
                stats.dexOpenFailures++
                if (stats.firstDexError == null) {
                    stats.firstDexError = "$label: ${error.message}"
                }
            }
        }

        if (uiStateTypes.isEmpty()) {
            resolveUiStateViaStringAnchor(ctx, paths, uiStateTypes, headerTaps)
        }
        if (uiStateTypes.isEmpty()) {
            discoverUiStateFromDex(ctx, uiStateTypes, headerCtors)
        }

        val allRek = linkedSetOf<Class<*>>()
        allRek += rekTypes
        allRek += rekLooseTypes

        val rankedHeaderTaps = rankSearchHeaderTaps(headerTaps, uiStateTypes, capLogLabel = "scan")

        val carGraph = runCatching {
            buildCarGraphClasses(rankedHeaderTaps.take(8), allRek, carImeTypes)
        }.getOrElse { error ->
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "buildCarGraph skipped: ${error.javaClass.simpleName}: ${error.message}",
                always = true,
            )
            emptySet()
        }

        logScanStats(stats, entrySamples)

        val hookTaps = runCatching {
            expandSearchHeaderTapsForHook(headerTaps, rankedHeaderTaps, carGraph, uiStateTypes)
        }.getOrElse { error ->
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "expandSearchHeaderTaps skipped: ${error.javaClass.simpleName}: ${error.message}",
                always = true,
            )
            rankedHeaderTaps.take(16)
        }

        return runCatching {
            attachBindings(
                DiscoveredTargets(
                hintMethods = hints
                    .distinctBy { "${it.declaringClass.name}#${it.name}#${it.parameterCount}" }
                    .sortedByDescending { scoreHintMethod(it) }
                    .take(16),
                rekOverlayTypes = allRek.sortedByDescending { scoreRekType(it) }.take(20),
                carImeTypes = carImeTypes.sortedBy { it.name }.take(10),
                searchHeaderTaps = hookTaps,
                carParameterMethods = carParamMethods
                    .filter { isSafeKeyboardCarParamsGetter(it) }
                    .distinctBy { "${it.declaringClass.name}#${it.name}" }
                    .sortedByDescending { scoreCarParamsMethod(it) }
                    .take(8),
                keyboardRestrictedMethods = filterCarGraphRestrictedMethods(
                    restrictedMethods.sortedByDescending { scoreRestrictedMethod(it) },
                    carGraph,
                ).take(32),
                voiceBypassMethods = voiceMethods
                    .filter { MapsBindingDiscovery.isVoiceBypassShape(it, it.declaringClass) }
                    .filter { method ->
                        carGraph.contains(method.declaringClass) ||
                            rankedHeaderTaps.any { it.headerClass == method.declaringClass }
                    }
                    .sortedByDescending { scoreVoiceBypassMethod(it) }
                    .take(4),
                headerRestrictionConstructors = headerCtors
                    .filter { MapsCarUiStatePatches.isCarSearchUiStateConstructor(it.parameterTypes) }
                    .ifEmpty { headerCtors.take(24) }
                    .take(24),
                uiStateTypes = uiStateTypes.sortedBy { it.name }.take(8),
                stats = stats,
                fromCache = false,
                ),
            )
        }.getOrElse { error ->
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "attachBindings failed: ${error.javaClass.simpleName}: ${error.message}",
                always = true,
            )
            attachBindings(
                DiscoveredTargets(
                    hintMethods = hints.take(16),
                    rekOverlayTypes = allRek.take(20),
                    carImeTypes = carImeTypes.take(10),
                    searchHeaderTaps = rankedHeaderTaps.take(16),
                    carParameterMethods = carParamMethods.take(8),
                    keyboardRestrictedMethods = restrictedMethods.take(32),
                    voiceBypassMethods = voiceMethods.take(4),
                    headerRestrictionConstructors = headerCtors.take(24),
                    uiStateTypes = uiStateTypes.take(8).toList(),
                    stats = stats,
                    fromCache = false,
                ),
            )
        }
    }

    private fun promoteHeaderOpenerTypes(
        headerTaps: Collection<SearchHeaderTap>,
        rekOverlayTypes: MutableSet<Class<*>>,
    ) {
        for (tap in headerTaps) {
            runCatching {
                val type = tap.headerClass.getDeclaredField(tap.rekFieldName).type
                if (MapsBindingDiscovery.isKeyboardOpenerFieldType(type)) {
                    rekOverlayTypes += type
                }
            }
        }
    }

    private fun discoverCarImeFromDex(ctx: HookContext, carImeTypes: MutableSet<Class<*>>) {
        val paths = ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }
        val seen = mutableSetOf<String>()
        for ((_, dex) in collectDexFiles(ctx.classLoader, paths, ctx.packageName)) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedMapsClass(name) || !seen.add(name)) continue
                    val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: continue
                    if (clazz.isInterface || isCoroutineLike(clazz)) continue
                    if (!MapsBindingDiscovery.isCarImeControllerShape(clazz)) continue
                    if (carImeTypes.add(clazz)) {
                        ModuleLog.maps(
                            "MAPS-DRIVE-010",
                            "shape-validated car IME ${clazz.simpleName}",
                            always = true,
                        )
                    }
                    if (carImeTypes.size >= 10) return
                }
            }
        }
    }

    private fun discoverCarParamsFromDex(ctx: HookContext, carParamMethods: MutableList<Method>) {
        val paths = ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }
        val seen = mutableSetOf<String>()
        for ((_, dex) in collectDexFiles(ctx.classLoader, paths, ctx.packageName)) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedMapsClass(name) || !seen.add(name)) continue
                    val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: continue
                    if (clazz.isInterface || isCoroutineLike(clazz)) continue
                    for (method in clazz.declaredMethods) {
                        if (method.parameterCount != 0) continue
                        if (!MapsBindingDiscovery.isCarParamsShape(method.returnType)) continue
                        if (!isSafeKeyboardCarParamsGetter(method)) continue
                        carParamMethods += method
                        ModuleLog.maps(
                            "MAPS-DRIVE-010",
                            "shape-validated car params ${clazz.simpleName}.${method.name}()",
                            always = true,
                        )
                        if (carParamMethods.size >= 8) return
                    }
                }
            }
        }
    }

    private fun discoverRestrictedFromDex(ctx: HookContext, restrictedMethods: MutableList<Method>) {
        val paths = ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }
        val seen = mutableSetOf<String>()
        for ((_, dex) in collectDexFiles(ctx.classLoader, paths, ctx.packageName)) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedMapsClass(name) || !seen.add(name)) continue
                    val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: continue
                    if (clazz.isInterface || isCoroutineLike(clazz)) continue
                    for (method in clazz.declaredMethods) {
                        if (!isKeyboardRestrictedMethod(method, clazz)) continue
                        restrictedMethods += method
                        if (restrictedMethods.size >= 32) return
                    }
                }
            }
        }
    }

    private fun discoverVoiceBypassFromDex(ctx: HookContext, voiceMethods: MutableList<Method>) {
        val paths = ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }
        val seen = mutableSetOf<String>()
        for ((_, dex) in collectDexFiles(ctx.classLoader, paths, ctx.packageName)) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedMapsClass(name) || !seen.add(name)) continue
                    val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: continue
                    if (clazz.isInterface || isCoroutineLike(clazz)) continue
                    for (method in clazz.declaredMethods) {
                        if (!isVoiceBypassMethod(method, clazz)) continue
                        voiceMethods += method
                        if (voiceMethods.size >= 4) return
                    }
                }
            }
        }
    }

    private fun isCachePayloadComplete(payload: DiscoveryCache.CachePayload): Boolean {
        val tags = payload.members.map { it.tag }.toSet()
        val hasHeaderTap = tags.any { it.startsWith("header_tap") }
        val hasCarParams = tags.any { it.startsWith("car_params") }
        val hasHint = tags.any { it == "hint" }
        val hasKeyboardPath = tags.any { it.startsWith("rek_bind") || it.startsWith("car_ime_bind") }
        return hasHeaderTap && hasCarParams && hasHint && hasKeyboardPath
    }

    private fun isDiscoveryComplete(base: DiscoveredTargets): Boolean =
        base.fromCache &&
            base.searchHeaderTaps.isNotEmpty() &&
            base.uiStateTypes.isNotEmpty() &&
            base.hintMethods.isNotEmpty() &&
            base.hasKeyboardPath() &&
            base.carParamsPatches.isNotEmpty()

    /**
     * Fill gaps after dex/string scan. Optional short-name candidates are accepted only when
     * API shape matches (same contract as Gearhead seeds) — never hooked by name alone.
     */
    private fun enrichGaps(ctx: HookContext, base: DiscoveredTargets): DiscoveredTargets {
        val fastPath = isDiscoveryComplete(base)
        StartupProfiler.current()?.enrichFastPath = fastPath

        val hints = base.hintMethods.toMutableList()
        val headerTaps = linkedSetOf<SearchHeaderTap>().also { it += base.searchHeaderTaps }
        val uiStateTypes = linkedSetOf<Class<*>>().also { it += base.uiStateTypes }
        val headerCtors = base.headerRestrictionConstructors.toMutableList()
        val paths = ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }

        if (!fastPath && uiStateTypes.isEmpty()) {
            resolveUiStateViaStringAnchor(ctx, paths, uiStateTypes, headerTaps)
        }
        if (!fastPath && uiStateTypes.isEmpty()) {
            discoverUiStateFromDex(ctx, uiStateTypes, headerCtors)
        }

        applyShapeValidatedFallbacks(ctx, hints, headerTaps, uiStateTypes, headerCtors, skipDexWalks = fastPath)

        val rekOverlayTypes = linkedSetOf<Class<*>>().also { it += base.rekOverlayTypes }
        val carImeTypes = linkedSetOf<Class<*>>().also { it += base.carImeTypes }
        val carParamMethods = base.carParameterMethods.toMutableList()
        val restrictedMethods = base.keyboardRestrictedMethods.toMutableList()
        val voiceMethods = base.voiceBypassMethods.toMutableList()
        if (!fastPath) {
            promoteHeaderOpenerTypes(headerTaps, rekOverlayTypes)
            if (carImeTypes.isEmpty()) {
                discoverCarImeFromDex(ctx, carImeTypes)
            }
            if (carParamMethods.isEmpty()) {
                discoverCarParamsFromDex(ctx, carParamMethods)
            }
            if (restrictedMethods.isEmpty()) {
                discoverRestrictedFromDex(ctx, restrictedMethods)
            }
            if (voiceMethods.isEmpty()) {
                discoverVoiceBypassFromDex(ctx, voiceMethods)
            }
        }

        val ranked = rankSearchHeaderTaps(headerTaps, uiStateTypes, capLogLabel = "enrich")
        val carGraph = runCatching {
            buildCarGraphClasses(
                (headerTaps + ranked.take(8)).distinctBy { it.headerClass },
                rekOverlayTypes,
                carImeTypes,
            )
        }.getOrDefault(emptySet())
        val hookTaps = expandSearchHeaderTapsForHook(headerTaps, ranked, carGraph, uiStateTypes)

        return attachBindings(
            base.copy(
            hintMethods = hints
                .distinctBy { "${it.declaringClass.name}#${it.name}#${it.parameterCount}" }
                .sortedByDescending { scoreHintMethod(it) }
                .take(16),
            rekOverlayTypes = rekOverlayTypes.sortedByDescending { scoreRekType(it) }.take(20),
            carImeTypes = carImeTypes.sortedBy { it.name }.take(10),
            carParameterMethods = carParamMethods
                .filter { isSafeKeyboardCarParamsGetter(it) }
                .distinctBy { "${it.declaringClass.name}#${it.name}" }
                .sortedByDescending { scoreCarParamsMethod(it) }
                .take(8),
            keyboardRestrictedMethods = restrictedMethods
                .sortedByDescending { scoreRestrictedMethod(it) }
                .take(32),
            voiceBypassMethods = voiceMethods
                .filter { MapsBindingDiscovery.isVoiceBypassShape(it, it.declaringClass) }
                .sortedByDescending { scoreVoiceBypassMethod(it) }
                .take(4),
            searchHeaderTaps = hookTaps,
            headerRestrictionConstructors = headerCtors
                .filter { MapsCarUiStatePatches.isCarSearchUiStateConstructor(it.parameterTypes) }
                .ifEmpty { headerCtors }
                .distinct()
                .take(24),
            uiStateTypes = uiStateTypes.sortedBy { it.name }.take(8),
            ),
        )
    }

    /**
     * Fill critical gaps after cache/string scan by walking dex for matching API shapes only.
     * No obfuscated short-name probes — names in logs are discovered at runtime, not baked in.
     */
    private fun applyShapeValidatedFallbacks(
        ctx: HookContext,
        hints: MutableList<Method>,
        headerTaps: MutableSet<SearchHeaderTap>,
        uiStateTypes: MutableSet<Class<*>>,
        headerCtors: MutableList<Constructor<*>>,
        skipDexWalks: Boolean = false,
    ) {
        inferUiStateFromHeaderFields(headerTaps, uiStateTypes, headerCtors)

        if (!skipDexWalks && uiStateTypes.isEmpty()) {
            discoverUiStateFromDex(ctx, uiStateTypes, headerCtors)
        }

        if (uiStateTypes.isNotEmpty()) {
            for (tap in headerTaps.toList()) {
                if (!headerHoldsUiState(tap.headerClass, uiStateTypes)) continue
                ModuleLog.maps(
                    "MAPS-DRIVE-010",
                    "shape-validated header ${tap.headerClass.simpleName}.${tap.tapMethod.name}()",
                    always = true,
                )
            }
            if (!skipDexWalks &&
                !headerTaps.any { headerHoldsUiState(it.headerClass, uiStateTypes) }
            ) {
                discoverUiStateLinkedHeaders(ctx, uiStateTypes, headerTaps)
            }
        }

        if (!skipDexWalks && !hasDrivingHint(hints)) {
            discoverDrivingHintFromDex(ctx, hints)
        }
    }

    private fun inferUiStateFromHeaderFields(
        headerTaps: Collection<SearchHeaderTap>,
        uiStateTypes: MutableSet<Class<*>>,
        headerCtors: MutableList<Constructor<*>>,
    ) {
        for (tap in headerTaps) {
            runCatching {
                for (field in tap.headerClass.declaredFields) {
                    if (Modifier.isStatic(field.modifiers)) continue
                    val fieldType = runCatching { field.type }.getOrNull() ?: continue
                    val uiCtor = fieldType.declaredConstructors.firstOrNull {
                        MapsCarUiStatePatches.matchesCarSearchUiStateConstructor(it)
                    } ?: continue
                    if (uiStateTypes.add(fieldType)) {
                        headerCtors += uiCtor
                        ModuleLog.maps(
                            "MAPS-DRIVE-010",
                            "shape-validated UiState via header field ${fieldType.simpleName}",
                            always = true,
                        )
                    }
                }
            }
        }
    }

    private fun discoverUiStateFromDex(
        ctx: HookContext,
        uiStateTypes: MutableSet<Class<*>>,
        headerCtors: MutableCollection<Constructor<*>>,
    ) {
        val paths = ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }
        val dexFiles = collectDexFiles(ctx.classLoader, paths, ctx.packageName)
        val seen = mutableSetOf<String>()
        for ((_, dex) in dexFiles) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedMapsClass(name)) continue
                    if (!seen.add(name)) continue
                    val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: continue
                    if (clazz.isInterface || isCoroutineLike(clazz)) continue
                    val uiCtor = clazz.declaredConstructors.firstOrNull {
                        MapsCarUiStatePatches.isCarSearchUiStateConstructor(it.parameterTypes)
                    } ?: continue
                    if (uiStateTypes.add(clazz)) {
                        headerCtors += uiCtor
                        ModuleLog.maps(
                            "MAPS-DRIVE-010",
                            "shape-validated UiState ${clazz.simpleName}",
                            always = true,
                        )
                    }
                }
            }
        }
    }

    private fun discoverUiStateLinkedHeaders(
        ctx: HookContext,
        uiStateTypes: Set<Class<*>>,
        headerTaps: MutableSet<SearchHeaderTap>,
    ) {
        val paths = ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }
        val dexFiles = collectDexFiles(ctx.classLoader, paths, ctx.packageName)
        val seen = mutableSetOf<String>()
        for ((_, dex) in dexFiles) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedMapsClass(name)) continue
                    if (!seen.add(name)) continue
                    val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: continue
                    if (clazz.isInterface || isCoroutineLike(clazz)) continue
                    if (!headerHoldsUiState(clazz, uiStateTypes)) continue
                    val tap = findSearchHeaderTap(clazz) ?: continue
                    if (headerTaps.any { it.headerClass == clazz && it.tapMethod.name == tap.tapMethod.name }) {
                        continue
                    }
                    headerTaps.add(tap)
                    ModuleLog.maps(
                        "MAPS-DRIVE-010",
                        "shape-validated header ${clazz.simpleName}.${tap.tapMethod.name}()",
                        always = true,
                    )
                }
            }
        }
    }

    private fun discoverDrivingHintFromDex(
        ctx: HookContext,
        hints: MutableList<Method>,
    ) {
        val paths = ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }
        val dexFiles = collectDexFiles(ctx.classLoader, paths, ctx.packageName)
        val booleanPrimitive = Boolean::class.javaPrimitiveType!!
        val seen = mutableSetOf<String>()
        for ((_, dex) in dexFiles) {
            if (hasDrivingHint(hints)) return
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedMapsClass(name)) continue
                    if (!seen.add(name)) continue
                    val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: continue
                    if (clazz.isInterface || isCoroutineLike(clazz)) continue
                    for (method in clazz.declaredMethods) {
                        if (!Modifier.isStatic(method.modifiers)) continue
                        if (method.returnType != String::class.java) continue
                        if (method.parameterTypes.firstOrNull()?.name != Context::class.java.name) continue
                        val bools = method.parameterTypes.count {
                            it == booleanPrimitive || it == Boolean::class.java
                        }
                        if (bools < 2) continue
                        hints += method
                        ModuleLog.maps(
                            "MAPS-DRIVE-010",
                            "shape-validated hint ${clazz.simpleName}.${method.name}()",
                            always = true,
                        )
                        return
                    }
                }
            }
        }
    }

    private fun hasDrivingHint(hints: List<Method>): Boolean =
        hints.any { method ->
            method.parameterTypes.firstOrNull()?.name == Context::class.java.name &&
                method.parameterTypes.count {
                    it == Boolean::class.javaPrimitiveType || it == Boolean::class.java
                } >= 2
        }

    private fun isValidatedCarSearchHeader(
        clazz: Class<*>,
        uiStateTypes: Set<Class<*>>,
    ): Boolean {
        findSearchHeaderTap(clazz) ?: return false
        if (uiStateTypes.isNotEmpty() && headerHoldsUiState(clazz, uiStateTypes)) return true
        // UiState may not be registered yet — accept zero-arg getter whose return type
        // itself matches the car-search UiState constructor shape.
        return clazz.declaredMethods.any { method ->
            method.parameterCount == 0 &&
                !Modifier.isStatic(method.modifiers) &&
                method.returnType.declaredConstructors.any {
                    MapsCarUiStatePatches.isCarSearchUiStateConstructor(it.parameterTypes)
                }
        } || clazz.declaredConstructors.any { ctor ->
            ctor.parameterTypes.any { type ->
                type.declaredConstructors.any {
                    MapsCarUiStatePatches.isCarSearchUiStateConstructor(it.parameterTypes)
                }
            }
        }
    }

    private fun inspectClass(
        clazz: Class<*>,
        hints: MutableList<Method>,
        rekTypes: MutableSet<Class<*>>,
        rekLooseTypes: MutableSet<Class<*>>,
        carImeTypes: MutableSet<Class<*>>,
        headerTaps: MutableSet<SearchHeaderTap>,
        carParamMethods: MutableSet<Method>,
        restrictedMethods: MutableSet<Method>,
        voiceMethods: MutableSet<Method>,
        headerCtors: MutableSet<Constructor<*>>,
        uiStateTypes: MutableSet<Class<*>>,
        stats: ScanStats,
    ) {
        for (method in clazz.declaredMethods) {
            if (MapsInstallProbe.isHintCandidateStrict(method)) {
                hints += method
                stats.nearHint++
            } else if (MapsInstallProbe.isHintCandidateLoose(method)) {
                stats.nearHint++
                hints += method
            }
        }

        when {
            MapsBindingDiscovery.isRekOverlayShapeStrict(clazz) -> {
                rekTypes += clazz
                stats.nearRekStrict++
            }
            MapsBindingDiscovery.isRekOverlayShapeLoose(clazz) -> {
                rekLooseTypes += clazz
                stats.nearRekLoose++
            }
        }

        if (MapsBindingDiscovery.isCarImeControllerShape(clazz)) {
            carImeTypes += clazz
            stats.nearIme++
        }

        MapsBindingDiscovery.findSearchHeaderTap(clazz)?.let {
            headerTaps += it
            stats.nearHeaderTap++
        } ?: run {
            if (hasTapMethodWithoutRek(clazz)) stats.nearHeaderTap++
        }

        for (ctor in clazz.declaredConstructors) {
            if (MapsCarUiStatePatches.isCarSearchUiStateConstructor(ctor.parameterTypes)) {
                uiStateTypes += clazz
                headerCtors += ctor
            } else if (isHeaderRestrictionConstructor(ctor)) {
                headerCtors += ctor
            }
        }

        for (method in clazz.declaredMethods) {
            if (Modifier.isStatic(method.modifiers)) continue
            if (method.parameterCount == 0 && isCarParamsType(method.returnType)) {
                carParamMethods += method
                stats.nearCarParams++
            }
            if (MapsBindingDiscovery.isZeroArgBooleanRestricted(method, clazz)) {
                restrictedMethods += method
            }
            if (MapsBindingDiscovery.isVoiceBypassShape(method, clazz)) {
                voiceMethods += method
            }
        }
    }

    /** DexFile.entries() may return `defpackage/kur` or `Ldefpackage/kur;` — normalize to JVM binary name. */
    fun normalizeDexClassName(raw: String): String {
        var name = raw.trim()
        if (name.startsWith("L") && name.endsWith(";")) {
            name = name.substring(1, name.length - 1)
        }
        return name.replace('/', '.')
    }

    private fun apkContainsDex(path: String): Boolean {
        if (!path.endsWith(".apk")) return true
        return runCatching {
            ZipFile(path).use { zip -> zip.getEntry("classes.dex") != null }
        }.getOrDefault(true)
    }

    /**
     * All DexFile instances we can enumerate: ClassLoader pathList first (multidex), then
     * each classes*.dex extracted from APK zips as fallback.
     */
    private fun collectDexFiles(
        classLoader: ClassLoader,
        apkPaths: List<String>,
        packageName: String? = null,
    ): List<Pair<String, DexFile>> {
        val profiler = StartupProfiler.current()
        if (profiler != null) {
            return profiler.phase("discover_collect_dex") {
                collectDexFilesImpl(classLoader, apkPaths, packageName)
            }
        }
        return collectDexFilesImpl(classLoader, apkPaths, packageName)
    }

    private fun collectDexFilesImpl(
        classLoader: ClassLoader,
        apkPaths: List<String>,
        packageName: String? = null,
    ): List<Pair<String, DexFile>> {
        val out = mutableListOf<Pair<String, DexFile>>()
        val seen = mutableSetOf<Int>()

        fun add(label: String, dex: DexFile?) {
            if (dex == null) return
            val id = System.identityHashCode(dex)
            if (!seen.add(id)) return
            out += label to dex
        }

        runCatching {
            val pathListField = Class.forName("dalvik.system.BaseDexClassLoader")
                .getDeclaredField("pathList")
                .also { it.isAccessible = true }
            val dexElementsField = Class.forName("dalvik.system.DexPathList")
                .getDeclaredField("dexElements")
                .also { it.isAccessible = true }
            val dexFileField = Class.forName("dalvik.system.DexPathList\$Element")
                .getDeclaredField("dexFile")
                .also { it.isAccessible = true }

            var loader: ClassLoader? = classLoader
            while (loader != null) {
                if (Class.forName("dalvik.system.BaseDexClassLoader").isInstance(loader)) {
                    val pathList = pathListField.get(loader)
                    val elements = dexElementsField.get(pathList) as? Array<*>
                    if (elements != null) {
                        for ((index, element) in elements.withIndex()) {
                            if (element == null) continue
                            add(
                                "cl#${loader.javaClass.simpleName}[$index]",
                                dexFileField.get(element) as? DexFile,
                            )
                        }
                    }
                }
                loader = loader.parent
            }
        }

        // ClassLoader may expose only primary dex during early LSPosed install; always merge
        // base.apk multidex so UiState/controllers in classes5+ are discoverable.
        val classLoaderDexCount = out.size
        val beforeApk = out.size
        val dexCache = GearheadSignatureDiscovery.resolveDexCacheDir("aa_ku_maps_dex", packageName)
        if (dexCache == null) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "WARN apk dex merge skipped — no cache dir (classLoader x$classLoaderDexCount)",
                always = true,
            )
        } else {
            for (path in apkPaths) {
                val apkName = File(path).name
                if (!path.endsWith(".apk") || !apkContainsDex(path)) continue
                if (!apkName.contains("base.apk")) continue
                runCatching {
                    ZipFile(path).use { zip ->
                        val dexNames = zip.entries().asSequence()
                            .map { it.name }
                            .filter { it == "classes.dex" || it.matches(Regex("""classes\d+\.dex""")) }
                            .toList()
                        for (dexName in dexNames) {
                            val entry = zip.getEntry(dexName) ?: continue
                            val outFile = File(dexCache, "${File(path).name}_$dexName")
                            if (!outFile.exists() || outFile.length() != entry.size) {
                                zip.getInputStream(entry).use { input ->
                                    outFile.outputStream().use { input.copyTo(it) }
                                }
                            }
                            if (outFile.canWrite()) {
                                outFile.setReadOnly()
                            }
                            add("${File(path).name}/$dexName", DexFile(outFile.absolutePath))
                        }
                    }
                }.onFailure { error ->
                    ModuleLog.maps(
                        "MAPS-DRIVE-010",
                        "apk dex extract failed ${File(path).name}: ${error.message}",
                        always = true,
                    )
                }
            }
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "dex sources classLoader=$classLoaderDexCount apkMerged=${out.size - beforeApk} total=${out.size}",
                always = true,
            )
        }
        return out
    }

    /**
     * Fallback when multidex scan still missed UiState: find classes near the
     * `isMicRestricted=` toString constant, validate ctor shape, then attach header taps.
     */
    private fun resolveUiStateViaStringAnchor(
        ctx: HookContext,
        paths: List<String>,
        uiStateTypes: MutableSet<Class<*>>,
        headerTaps: MutableSet<SearchHeaderTap>,
    ) {
        val needles = listOf(
            "UiState(searchQuery=",
            "searchQuery=",
            "searchBoxCursorPosition=",
            "DistractionState(isKeyboardRestricted=",
            "isMicRestricted=",
            "isKeyboardRestricted=",
        )
        val candidates = linkedSetOf<String>()
        for (path in paths) {
            DexHooks.findClassesReferencingStrings(path, needles, limit = 120).forEach { (name, _) ->
                candidates += name
                candidates += name.substringAfterLast('.')
            }
        }
        for (name in candidates) {
            val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: continue
            if (clazz.isInterface || isCoroutineLike(clazz)) continue
            runCatching {
                val isUi = clazz.declaredConstructors.any {
                    MapsCarUiStatePatches.isCarSearchUiStateConstructor(it.parameterTypes)
                }
                if (isUi) uiStateTypes += clazz
                findSearchHeaderTap(clazz)?.let { headerTaps += it }
            }
        }
        if (uiStateTypes.isEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "WARN UiState string-anchor miss candidates=${candidates.size}",
                always = true
            )
            return
        }
        ModuleLog.maps(
            "MAPS-DRIVE-010",
            "UiState via string-anchor x${uiStateTypes.size}: " +
                uiStateTypes.joinToString { it.simpleName },
            always = true
        )
    }

    private fun logScanStats(stats: ScanStats, entrySamples: List<String>) {
        ModuleLog.maps(
            "MAPS-DRIVE-010",
            "dex stats paths=${stats.pathsScanned} entries=${stats.dexEntries} " +
                "obfuscated=${stats.obfuscatedEntries} loaded=${stats.classesLoaded} " +
                "loadFail=${stats.loadFailures} coroutine=${stats.coroutineSkipped} " +
                "dexOpenFail=${stats.dexOpenFailures}",
            always = true
        )
        if (stats.obfuscatedEntries == 0 && entrySamples.isNotEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "dex entry samples raw=[${entrySamples.joinToString { it.take(64) }}] " +
                    "normalized=[${entrySamples.joinToString { normalizeDexClassName(it).take(64) }}]",
                always = true
            )
        }
        if (stats.firstDexError != null || stats.firstLoadError != null) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "dex errors dexOpen=${stats.firstDexError} load=${stats.firstLoadError}",
                always = true
            )
        }
        ModuleLog.maps(
            "MAPS-DRIVE-010",
            "near-miss hint=${stats.nearHint} rekStrict=${stats.nearRekStrict} rekLoose=${stats.nearRekLoose} " +
                "ime=${stats.nearIme} headerTap=${stats.nearHeaderTap} carParams=${stats.nearCarParams}",
            always = true
        )
    }

    /** Load dex entry name — tries bare short name and defpackage fallback. */
    fun loadObfuscatedClass(classLoader: ClassLoader, binaryName: String): Class<*>? {
        val normalized = normalizeDexClassName(binaryName)
        val candidates = linkedSetOf<String>()
        candidates += normalized
        if (!normalized.contains('.')) {
            candidates += "defpackage.$normalized"
        }
        if (normalized.startsWith("defpackage.")) {
            candidates += normalized.removePrefix("defpackage.")
        }
        for (candidate in candidates) {
            // Avoid running static init during dex scan — UiState/header types can fail early
            // in LSPosed hook install and hide valid hook targets.
            runCatching { return Class.forName(candidate, false, classLoader) }
            runCatching { return classLoader.loadClass(candidate) }
        }
        return null
    }

    private fun isObfuscatedShortName(simple: String): Boolean {
        if (simple.length !in 2..5) return false
        return simple.all { it in 'a'..'z' }
    }

    private fun isObfuscatedMapsClass(binaryName: String): Boolean {
        val simple = binaryName.substringAfterLast('.').substringBefore('$')
        if (!isObfuscatedShortName(simple)) return false
        if (binaryName.startsWith("defpackage.")) return true
        if (binaryName.contains(".apps.maps.") || binaryName.contains(".apps.auto.")) return true
        // DexFile.entries() often returns unqualified names: kur, oiz, qjg
        if (!binaryName.contains('.')) return true
        return false
    }

    private fun logDiscovery(targets: DiscoveredTargets) {
        ModuleLog.maps(
            "MAPS-DRIVE-010",
            "signature scan hint=${targets.hintMethods.size} rek=${targets.rekOverlayTypes.size} " +
                "ime=${targets.carImeTypes.size} headerTap=${targets.searchHeaderTaps.size} " +
                "carParams=${targets.carParameterMethods.size} restricted=${targets.keyboardRestrictedMethods.size} " +
                "voiceBypass=${targets.voiceBypassMethods.size} headerCtor=${targets.headerRestrictionConstructors.size} " +
                "uiState=${targets.uiStateTypes.size}",
            always = true
        )
        if (targets.hintMethods.isNotEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-011",
                "hint methods: " + targets.hintMethods.take(4).joinToString { formatMethod(it) },
                always = true
            )
        }
        if (targets.uiStateTypes.isNotEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-011",
                "uiState types: " + targets.uiStateTypes.joinToString { it.simpleName },
                always = true
            )
        }
        if (targets.searchHeaderTaps.isNotEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-011",
                "search header taps: " + targets.searchHeaderTaps.take(8).joinToString {
                    "${it.headerClass.simpleName}.${it.tapMethod.name}() rekField=${it.rekFieldName}"
                },
                always = true
            )
        }
        if (targets.rekOverlayTypes.isNotEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-011",
                "rek overlay types: " + targets.rekOverlayTypes.take(8).joinToString { it.simpleName },
                always = true
            )
        }
        if (targets.carImeTypes.isNotEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-011",
                "car IME types: " + targets.carImeTypes.take(4).joinToString { it.simpleName },
                always = true
            )
        }
        if (targets.carParameterMethods.isNotEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-011",
                "car param getters: " + targets.carParameterMethods.take(4).joinToString {
                    "${it.declaringClass.simpleName}.${it.name}():${it.returnType.simpleName}"
                },
                always = true
            )
        }
        if (targets.isEffectivelyEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "WARN signature scan found no primary targets — will retry after Application.onCreate",
                always = true
            )
        }
        if (targets.rekBindings.isNotEmpty() || targets.carImeBindings.isNotEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-012",
                "bindings rek=${targets.rekBindings.take(4).joinToString { "${it.overlayClass.simpleName}.${it.bindMethod.name}()" }} " +
                    "ime=${targets.carImeBindings.take(2).joinToString { "${it.controllerClass.simpleName}.${it.bindMethod.name}+${it.showMethod.name}" }} " +
                    "carParams=${targets.carParamsPatches.take(2).joinToString { "${it.paramsClass.simpleName}:${it.forceTrueField}/${it.forceFalseField}" }}",
                always = true
            )
        }
    }

    fun isCoroutineLike(clazz: Class<*>): Boolean {
        if (clazz.name.contains("Continuation")) return true
        if (clazz.superclass?.name?.contains("Continuation") == true) return true
        return clazz.declaredMethods.any { it.name == "invokeSuspend" }
    }

    fun isRekOverlayTypeLoose(clazz: Class<*>): Boolean =
        MapsBindingDiscovery.isRekOverlayShapeLoose(clazz)

    fun isRekOverlayTypeStrict(clazz: Class<*>): Boolean =
        MapsBindingDiscovery.isRekOverlayShapeStrict(clazz)

    fun isRekOverlayType(clazz: Class<*>): Boolean = isRekOverlayTypeStrict(clazz)

    fun isCarImeControllerTypeLoose(clazz: Class<*>): Boolean =
        MapsBindingDiscovery.isCarImeControllerShape(clazz)

    fun isCarImeControllerTypeStrict(clazz: Class<*>): Boolean =
        MapsBindingDiscovery.isCarImeControllerShape(clazz)

    fun isCarImeControllerType(clazz: Class<*>): Boolean = isCarImeControllerTypeLoose(clazz)

    fun isCarParamsType(type: Class<*>): Boolean = MapsBindingDiscovery.isCarParamsShape(type)

    fun findSearchHeaderTap(clazz: Class<*>): SearchHeaderTap? =
        MapsBindingDiscovery.findSearchHeaderTap(clazz)

    /**
     * Parent-class tap hooks do not intercept overriding methods on subclasses (e.g. aqcy.k vs
     * aqcv.k). Walk dex once and return declared overrides for each seed tap.
     */
    fun discoverDeclaredTapOverrides(
        ctx: HookContext,
        seeds: Collection<SearchHeaderTap>,
    ): List<Pair<SearchHeaderTap, Method>> {
        if (seeds.isEmpty()) return emptyList()
        val shortSeeds = seeds.filter { isSearchHeaderTapShape(it) }
        if (shortSeeds.isEmpty()) return emptyList()

        val out = mutableListOf<Pair<SearchHeaderTap, Method>>()
        val seen = mutableSetOf<String>()
        val paths = ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }
        for ((_, dex) in collectDexFiles(ctx.classLoader, paths, ctx.packageName)) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val clazz = loadObfuscatedClass(
                        ctx.classLoader,
                        normalizeDexClassName(entries.nextElement()),
                    ) ?: continue
                    if (clazz.isInterface || isCoroutineLike(clazz)) continue
                    for (seed in shortSeeds) {
                        val base = seed.headerClass
                        if (clazz == base || !base.isAssignableFrom(clazz)) continue
                        for (method in clazz.declaredMethods) {
                            if (method.name != seed.tapMethod.name) continue
                            if (Modifier.isAbstract(method.modifiers)) continue
                            if (Modifier.isStatic(method.modifiers)) continue
                            val key = "${clazz.name}#${method.name}#${method.returnType.name}"
                            if (seen.add(key)) {
                                out += seed to method
                            }
                        }
                    }
                }
            }
        }
        if (out.isNotEmpty()) {
            ModuleLog.maps(
                "MAPS-DRIVE-011",
                "search tap subclass overrides: " + out.take(8).joinToString {
                    "${it.second.declaringClass.simpleName}.${it.second.name}()<=${it.first.headerClass.simpleName}"
                },
                always = true,
            )
        }
        return out
    }

    fun isRekFieldType(type: Class<*>): Boolean =
        MapsBindingDiscovery.isKeyboardOpenerFieldType(type)

    /** Maps 26.31+ destination-search header holds a keyboard opener interface, not always rek. */
    private fun isRlrKeyboardOpener(type: Class<*>): Boolean =
        MapsBindingDiscovery.isKeyboardOpenerInterface(type)

    fun findRekFieldOnHeader(header: Any): Pair<String, Any>? {
        val pair = MapsBindingDiscovery.findKeyboardOpenerField(header.javaClass)?.let { field ->
            runCatching {
                field.isAccessible = true
                val value = field.get(header) ?: return@runCatching null
                if (isRekFieldType(value.javaClass)) field.name to value else null
            }.getOrNull()
        }
        return pair
    }

    private fun hasTapMethodWithoutRek(clazz: Class<*>): Boolean {
        val hasTap = MapsBindingDiscovery.findSearchHeaderTapMethod(clazz) != null
        return hasTap && MapsBindingDiscovery.findKeyboardOpenerField(clazz) == null
    }

    private fun hasViewAnchor(clazz: Class<*>): Boolean =
        MapsBindingDiscovery.hasViewAnchorField(clazz) ||
            MapsBindingDiscovery.findViewAnchorMethod(clazz) != null

    fun isDiscoveredHeaderClass(clazz: Class<*>, targets: DiscoveredTargets): Boolean {
        return targets.searchHeaderTaps.any { it.headerClass == clazz }
    }

    private fun isKeyboardRestrictedMethod(method: Method, clazz: Class<*>): Boolean =
        MapsBindingDiscovery.isZeroArgBooleanRestricted(method, clazz)

    private fun isVoiceBypassMethod(method: Method, clazz: Class<*>): Boolean =
        MapsBindingDiscovery.isVoiceBypassShape(method, clazz)

    private fun buildCarGraphClasses(
        headerTaps: Collection<SearchHeaderTap>,
        rekTypes: Collection<Class<*>>,
        carImeTypes: Collection<Class<*>>,
    ): Set<Class<*>> {
        val graph = linkedSetOf<Class<*>>()
        headerTaps.mapTo(graph) { it.headerClass }
        graph += rekTypes
        graph += carImeTypes
        var grown = true
        while (grown) {
            grown = false
            for (clazz in graph.toList()) {
                runCatching {
                    for (field in clazz.declaredFields) {
                        if (Modifier.isStatic(field.modifiers)) continue
                        val fieldType = runCatching { field.type }.getOrNull() ?: continue
                        if (!isObfuscatedShortName(fieldType.simpleName)) continue
                        if (graph.add(fieldType)) grown = true
                    }
                }
            }
        }
        return graph
    }

    private fun filterCarGraphRestrictedMethods(
        methods: Collection<Method>,
        carGraph: Set<Class<*>>,
    ): List<Method> {
        return methods.filter { method ->
            val clazz = method.declaringClass
            carGraph.contains(clazz) || clazz.simpleName.startsWith("tr")
        }
    }

    private fun scoreSearchHeaderTap(
        tap: SearchHeaderTap,
        uiStateTypes: Set<Class<*>>,
    ): Int {
        var score = 0
        val header = tap.headerClass
        val rekType = runCatching {
            header.declaredFields.firstOrNull { it.name == tap.rekFieldName }
                ?.let { field -> runCatching { field.type }.getOrNull() }
        }.getOrNull()

        // Real destination-search controller holds HeaderViewModel UiState (qnp-shaped).
        if (uiStateTypes.isNotEmpty() && headerHoldsUiState(header, uiStateTypes)) {
            score += 100
        }

        // rkw-shaped keyboard opener is often an interface (d + e(...)) without View anchors.
        if (rekType != null) {
            when {
                isRlrKeyboardOpener(rekType) -> score += 200
                isRekOverlayTypeStrict(rekType) -> score += 10
                isRekOverlayTypeLoose(rekType) -> score += 8
                MapsInstallProbe.isRekLikeType(rekType) -> score += 12
            }
            if (rekType.isInterface) score += 15
        }

        // Prefer controllers with a rich header interface (many zero-arg methods).
        if (header.interfaces.any { iface ->
                runCatching {
                    walkMethods(iface).count {
                        it.parameterCount == 0 && !Modifier.isStatic(it.modifiers)
                    } >= 8
                }.getOrDefault(false)
            }
        ) {
            score += 25
        }
        if (header.declaredConstructors.any { ctor ->
                ctor.parameterTypes.any { it.name == Context::class.java.name }
            }
        ) {
            score += 10
        }

        // Prefer fewer fields than sprawling UI glue classes when scores otherwise tie.
        val instanceFields = header.declaredFields.count { !Modifier.isStatic(it.modifiers) }
        if (instanceFields in 8..30) score += 5

        when (tap.tapMethod.name.length) {
            1 -> score += 40
            in 2..3 -> score += 20
            else -> score -= tap.tapMethod.name.length * 2
        }

        return score
    }

    private fun rankSearchHeaderTaps(
        headerTaps: Collection<SearchHeaderTap>,
        uiStateTypes: Set<Class<*>>,
        capLogLabel: String,
    ): List<SearchHeaderTap> {
        val ranked = headerTaps.sortedWith(
            compareByDescending<SearchHeaderTap> { tap ->
                runCatching { scoreSearchHeaderTap(tap, uiStateTypes) }.getOrDefault(0)
            }.thenBy { it.tapMethod.name.length },
        )
        if (ranked.size > 48) {
            ModuleLog.maps(
                "MAPS-DRIVE-010",
                "capping header tap candidates ($capLogLabel) ${ranked.size} -> 48",
                always = true,
            )
        }
        return ranked.take(48)
    }

    /** Shape-only check: keyboard-opener field + short zero-arg tap (no obfuscated class prefix). */
    private fun isSearchHeaderTapShape(tap: SearchHeaderTap): Boolean {
        if (tap.tapMethod.name.length > 3) return false
        return findSearchHeaderTap(tap.headerClass) != null
    }

    /** Minimum [scoreSearchHeaderTap] for hook-pool membership. */
    private const val MIN_CAR_SEARCH_TAP_SCORE = 25

    fun isCarSearchHeaderTapCandidate(
        tap: SearchHeaderTap,
        uiStateTypes: Set<Class<*>> = emptySet(),
    ): Boolean {
        if (!isSearchHeaderTapShape(tap)) return false
        return scoreSearchHeaderTap(tap, uiStateTypes) >= MIN_CAR_SEARCH_TAP_SCORE
    }

    fun shouldHandleSearchTap(
        runtimeClass: Class<*>,
        methodName: String,
        tap: SearchHeaderTap,
    ): Boolean {
        if (methodName != tap.tapMethod.name) return false
        if (!tap.headerClass.isAssignableFrom(runtimeClass)) return false
        if (runtimeClass == tap.headerClass) return true
        return findSearchHeaderTap(runtimeClass)?.tapMethod?.name == methodName
    }

    /**
     * Runtime search tap often lives on a short-named subclass (e.g. aqcv.k) that ranks below
     * the top discovery picks. Expand hook pool by score + car graph, not class-name prefix.
     */
    private fun expandSearchHeaderTapsForHook(
        allHeaderTaps: Collection<SearchHeaderTap>,
        rankedPool: List<SearchHeaderTap>,
        carGraph: Set<Class<*>>,
        uiStateTypes: Set<Class<*>>,
    ): List<SearchHeaderTap> {
        val out = linkedMapOf<String, SearchHeaderTap>()
        fun put(tap: SearchHeaderTap) {
            if (!isCarSearchHeaderTapCandidate(tap, uiStateTypes)) return
            out["${tap.headerClass.name}#${tap.tapMethod.name}"] = tap
        }
        rankedPool.filter { isCarSearchHeaderTapCandidate(it, uiStateTypes) }.forEach { put(it) }
        allHeaderTaps.filter { isCarSearchHeaderTapCandidate(it, uiStateTypes) }.forEach { put(it) }
        val seeds = out.values.toList()
        for (seed in seeds) {
            for (tap in allHeaderTaps) {
                if (!isCarSearchHeaderTapCandidate(tap, uiStateTypes)) continue
                if (seed.headerClass.isAssignableFrom(tap.headerClass) &&
                    tap.headerClass != seed.headerClass
                ) {
                    put(tap)
                }
            }
        }
        for (clazz in carGraph) {
            findSearchHeaderTap(clazz)?.let { put(it) }
        }
        return out.values
            .sortedWith(
                compareByDescending<SearchHeaderTap> { tap ->
                    runCatching { scoreSearchHeaderTap(tap, uiStateTypes) }.getOrDefault(0)
                }.thenBy { it.tapMethod.name.length },
            )
            .take(16)
    }

    private fun headerHoldsUiState(header: Class<*>, uiStateTypes: Set<Class<*>>): Boolean {
        if (uiStateTypes.isEmpty()) return false
        val uiNames = uiStateTypes.map { it.name }.toSet()
        return runCatching {
            for (field in header.declaredFields) {
                if (Modifier.isStatic(field.modifiers)) continue
                val fieldType = runCatching { field.type }.getOrNull() ?: continue
                if (typeMatchesUiState(fieldType, uiStateTypes, uiNames)) return true
            }
            for (ctor in header.declaredConstructors) {
                if (ctor.parameterTypes.any { typeMatchesUiState(it, uiStateTypes, uiNames) }) {
                    return true
                }
            }
            for (method in header.declaredMethods) {
                if (typeMatchesUiState(method.returnType, uiStateTypes, uiNames)) return true
                if (method.parameterTypes.any { typeMatchesUiState(it, uiStateTypes, uiNames) }) {
                    return true
                }
            }
            false
        }.getOrDefault(false)
    }

    /** Compare by name / assignability without loading optional stub types (XR, etc.). */
    private fun typeMatchesUiState(
        type: Class<*>,
        uiStateTypes: Set<Class<*>>,
        uiNames: Set<String>,
    ): Boolean {
        return runCatching {
            if (type.name in uiNames) return true
            uiStateTypes.any { ui -> ui.isAssignableFrom(type) }
        }.getOrDefault(false)
    }

    /**
     * Avoid mutating boolean A/c on broad Maps parameter hubs (navigation camera, ads, …).
     * Those types often share field letters with keyboard car-params but mean something else.
     */
    private fun isSafeKeyboardCarParamsGetter(method: Method): Boolean {
        val name = method.name
        if (name.startsWith("get") && name.length > 5) return false
        if (name.contains("Navigation", ignoreCase = true)) return false
        if (name.contains("Placesheet", ignoreCase = true)) return false
        if (name.contains("MapAds", ignoreCase = true)) return false
        if (name.contains("MapContent", ignoreCase = true)) return false
        if (name.contains("MapCore", ignoreCase = true)) return false
        if (name.contains("Suggest", ignoreCase = true)) return false
        return isCarParamsType(method.returnType)
    }

    private fun isHeaderRestrictionConstructor(ctor: Constructor<*>): Boolean {
        if (ctor.parameterCount < 3) return false
        val boolCount = ctor.parameterTypes.count {
            it == Boolean::class.javaPrimitiveType || it == Boolean::class.java
        }
        return boolCount >= 2
    }

    private fun walkMethods(clazz: Class<*>): Sequence<Method> = sequence {
        var type: Class<*>? = clazz
        while (type != null) {
            for (method in type.declaredMethods) {
                yield(method)
            }
            type = type.superclass
        }
    }

    private fun hasZeroArgMethod(clazz: Class<*>, name: String): Boolean {
        return walkMethods(clazz).any { it.name == name && it.parameterCount == 0 }
    }

    private fun hasMethodWithArity(clazz: Class<*>, name: String, minArity: Int, maxArity: Int = minArity): Boolean {
        return walkMethods(clazz).any { it.name == name && it.parameterCount in minArity..maxArity }
    }

    private fun scoreRekType(clazz: Class<*>): Int {
        var score = 0
        if (isRekOverlayTypeStrict(clazz)) score += 10
        if (hasViewAnchor(clazz)) score += 5
        if (clazz.simpleName.length in 3..4) score += 2
        return score
    }

    private fun scoreHintMethod(method: Method): Int {
        var score = 0
        val params = method.parameterTypes
        if (MapsInstallProbe.isHintCandidateStrict(method)) score += 10
        if (params.size == 7) score += 10
        if (params.size >= 5) score += 5
        if (params.firstOrNull()?.name == Context::class.java.name) score += 5
        val bools = params.count { it == Boolean::class.javaPrimitiveType || it == Boolean::class.java }
        score += bools * 2
        if (method.name == "aJ") score += 3
        return score
    }

    private fun scoreCarParamsMethod(method: Method): Int {
        var score = 0
        if (method.name == "getCarParameters") score += 20
        if (method.returnType.simpleName == "csrh") score += 10
        return score
    }

    private fun scoreRestrictedMethod(method: Method): Int {
        var score = 0
        if (method.name == "i") score += 5
        if (method.declaringClass.simpleName.length == 3) score += 3
        if (method.declaringClass.simpleName.startsWith("tr")) score += 5
        return score
    }

    private fun scoreVoiceBypassMethod(method: Method): Int {
        var score = 0
        if (method.declaringClass.declaredFields.any { field ->
                runCatching { isRekFieldType(field.type) }.getOrDefault(false)
            }
        ) {
            score += 10
        }
        return score
    }

    private fun formatMethod(method: Method): String {
        val params = method.parameterTypes.joinToString(",") { it.simpleName }
        return "${method.declaringClass.simpleName}.${method.name}($params)"
    }
}
