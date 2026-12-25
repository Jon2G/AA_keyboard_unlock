package com.jon2g.aa_keyboard_unlock.hooks

import android.content.Context
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import com.jon2g.aa_keyboard_unlock.ModuleLog
import com.jon2g.aa_keyboard_unlock.xposed.HookContext
import com.jon2g.aa_keyboard_unlock.xposed.Reflect
import com.jon2g.aa_keyboard_unlock.xposed.declaredConstructorsOrEmpty
import com.jon2g.aa_keyboard_unlock.xposed.declaredFieldsOrEmpty
import com.jon2g.aa_keyboard_unlock.xposed.declaredMethodsOrEmpty
import dalvik.system.DexFile
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Discover Gearhead hook targets by API shape / stable anchors, not R8 short names.
 * Results are persisted via [DiscoveryCache] keyed by gearhead [longVersionCode].
 */
object GearheadSignatureDiscovery {
    private const val TAG_SENSOR = "sensor_d"
    private const val TAG_LOC_Q = "loc_q"
    private const val TAG_LOC_S = "loc_s"
    private const val TAG_LOC_C = "loc_c"
    private const val TAG_LOC_F = "loc_f"
    private const val TAG_LOC_R = "loc_r"
    /** Remaining LocationManager 0-arg bools (e.g. video `v` on AA 18.3). */
    private const val TAG_LOC_EXTRA_BOOL = "loc_extra_bool"
    private const val TAG_FUSED_PARKING_LD = "fused_parking_ld"
    private const val TAG_PARKED_APP_STOP = "parked_app_stop"
    private const val TAG_BASE_SPEED_UPDATE = "base_speed_update"
    private const val TAG_VIDEO_APPS_SUPPORTED = "video_apps_supported"
    private const val TAG_PARKED_ONLY_RESTRICTED = "parked_only_restricted"
    /** Dex window for log tags that sit far from L…; descriptors (video / fused / ParkedAppMgr). */
    private const val WIDE_NEEDLE_WINDOW = 65536
    private const val TAG_KBD_FORCE_DISABLED = "kbd_force_disabled"
    private const val TAG_PARK_ENUM = "park_enum"
    private const val TAG_ASSIST_KBD = "assist_kbd_a"
    private const val TAG_CAR_UI_A = "car_ui_a"
    private const val TAG_CAR_UI_B = "car_ui_b"
    private const val TAG_CAR_APP_BLOCKED = "car_app_blocked"
    private const val TAG_CAR_APP_CONSTRAINTS = "car_app_constraints"
    private const val TAG_IME_SERVICE = "ime_service"
    private const val TAG_IME_CACHE = "ime_cache_c"
    private const val TAG_IME_START = "ime_start_h"
    private const val TAG_IME_FRAG_BASE = "ime_frag_base"
    private const val TAG_IME_ON_START = "ime_on_start"
    private const val TAG_IME_UNLOCK_D = "ime_unlock_d"
    private const val TAG_IME_ROTARY_K = "ime_rotary_k"
    private const val TAG_IME_FACTORY_E = "ime_factory_e"
    private const val TAG_VOICE_CTRL = "voice_ctrl"
    private const val TAG_VOICE_F = "voice_F"
    private const val TAG_VOICE_G = "voice_G"
    private const val TAG_VOICE_SESSION = "voice_session"
    private const val TAG_DEMAND_K = "demand_k"
    private const val TAG_DEMAND_L = "demand_l"
    private const val TAG_DEMAND_B = "demand_b"
    private const val TAG_TEXT_FIELD_CTOR = "text_field_ctor"
    private const val TAG_KBD_RESTRICT_CTOR = "kbd_restrict_ctor"
    private const val TAG_KBD_RESTRICT_UPDATE = "kbd_restrict_update"
    private const val TAG_CAR_APP_HOST_BLOCKED = "car_app_host_blocked"
    private const val TAG_SEARCH_HINT_D = "search_hint_d"
    private const val TAG_KBD_CALLBACK = "kbd_callback_iface"

    data class DiscoveredTargets(
        val sensorCallbacks: List<Method> = emptyList(),
        val locationKeyboardEnabled: Method? = null,
        val locationWheelSpeedNonZero: Method? = null,
        val locationParkingState: Method? = null,
        val locationSpeed: Method? = null,
        val locationConfigAllowed: Method? = null,
        /** Extra LM 0-arg bools not assigned to q/s/r (covers video-allowed on AA 18.3). */
        val locationExtraBools: List<Method> = emptyList(),
        val parkingEnumClass: Class<*>? = null,
        /** GH.FusedParkingLD LiveData host — force getValue()/e() → true. */
        val fusedParkingLiveDataClass: Class<*>? = null,
        /** ParkedAppMgr stop observer (void(Object)) — replaced with no-op when enabled. */
        val parkedAppStopMethod: Method? = null,
        /** GH.BaseSpeedProvider speed-to-parking update void(Float, long) — normalizes speed to 0f. */
        val baseSpeedUpdateMethod: Method? = null,
        /** CAR.VALIDATOR areVideoAppsSupported static boolean(CarInfo, CarUiInfo, boolean) (#2). */
        val videoAppsSupportedMethod: Method? = null,
        val assistantKeyboardEnabled: Method? = null,
        val carUiTouchscreen: Method? = null,
        val carUiTouchpad: Method? = null,
        val carAppKeyboardBlocked: Method? = null,
        val carAppConstraintsClass: Class<*>? = null,
        val imeServiceClass: Class<*>? = null,
        val imeCacheMethod: Method? = null,
        val imeStartExternal: Method? = null,
        val imeFragmentBase: Class<*>? = null,
        val imeOnStart: Method? = null,
        val imeUnlockMethods: List<Method> = emptyList(),
        val imeRotaryLockout: Method? = null,
        val imeFactory: Method? = null,
        val voiceController: Class<*>? = null,
        val voiceTriggerF: Method? = null,
        val voiceTriggerG: Method? = null,
        val voiceSessionStart: Method? = null,
        val demandOpen: Method? = null,
        val demandTranscription: Method? = null,
        val demandOpenCause: Method? = null,
        val textFieldCtor: Constructor<*>? = null,
        val keyboardRestrictionCtor: Constructor<*>? = null,
        val keyboardRestrictionUpdate: Method? = null,
        val carAppHostKeyboardBlocked: Method? = null,
        val parkedOnlyRestricted: Method? = null,
        /** Phenotype ContentBrowse__keyboard_force_disabled (acma.e on 17.4) — AppDecor re-locks type 11. */
        val keyboardForceDisabled: Method? = null,
        val searchHintMethod: Method? = null,
        val keyboardCallbackInterface: Class<*>? = null,
        val fromCache: Boolean = false,
    ) {
        fun carParkedValue(): Any? = parkingEnumClass?.let { resolveCarParkedConstant(it) }

        fun toCachePayload(): DiscoveryCache.CachePayload {
            val members = mutableListOf<DiscoveryCache.MemberRef>()
            sensorCallbacks.forEach { members += DiscoveryCache.methodRef(it, TAG_SENSOR) }
            locationKeyboardEnabled?.let { members += DiscoveryCache.methodRef(it, TAG_LOC_Q) }
            locationWheelSpeedNonZero?.let { members += DiscoveryCache.methodRef(it, TAG_LOC_S) }
            locationParkingState?.let { members += DiscoveryCache.methodRef(it, TAG_LOC_C) }
            locationSpeed?.let { members += DiscoveryCache.methodRef(it, TAG_LOC_F) }
            locationConfigAllowed?.let { members += DiscoveryCache.methodRef(it, TAG_LOC_R) }
            locationExtraBools.forEach { members += DiscoveryCache.methodRef(it, TAG_LOC_EXTRA_BOOL) }
            parkingEnumClass?.let { members += DiscoveryCache.classRef(it, TAG_PARK_ENUM) }
            fusedParkingLiveDataClass?.let { members += DiscoveryCache.classRef(it, TAG_FUSED_PARKING_LD) }
            parkedAppStopMethod?.let { members += DiscoveryCache.methodRef(it, TAG_PARKED_APP_STOP) }
            baseSpeedUpdateMethod?.let { members += DiscoveryCache.methodRef(it, TAG_BASE_SPEED_UPDATE) }
            videoAppsSupportedMethod?.let { members += DiscoveryCache.methodRef(it, TAG_VIDEO_APPS_SUPPORTED) }
            assistantKeyboardEnabled?.let { members += DiscoveryCache.methodRef(it, TAG_ASSIST_KBD) }
            carUiTouchscreen?.let { members += DiscoveryCache.methodRef(it, TAG_CAR_UI_A) }
            carUiTouchpad?.let { members += DiscoveryCache.methodRef(it, TAG_CAR_UI_B) }
            carAppKeyboardBlocked?.let { members += DiscoveryCache.methodRef(it, TAG_CAR_APP_BLOCKED) }
            carAppConstraintsClass?.let { members += DiscoveryCache.classRef(it, TAG_CAR_APP_CONSTRAINTS) }
            imeServiceClass?.let { members += DiscoveryCache.classRef(it, TAG_IME_SERVICE) }
            imeCacheMethod?.let { members += DiscoveryCache.methodRef(it, TAG_IME_CACHE) }
            imeStartExternal?.let { members += DiscoveryCache.methodRef(it, TAG_IME_START) }
            imeFragmentBase?.let { members += DiscoveryCache.classRef(it, TAG_IME_FRAG_BASE) }
            imeOnStart?.let { members += DiscoveryCache.methodRef(it, TAG_IME_ON_START) }
            imeUnlockMethods.forEach { members += DiscoveryCache.methodRef(it, TAG_IME_UNLOCK_D) }
            imeRotaryLockout?.let { members += DiscoveryCache.methodRef(it, TAG_IME_ROTARY_K) }
            imeFactory?.let { members += DiscoveryCache.methodRef(it, TAG_IME_FACTORY_E) }
            voiceController?.let { members += DiscoveryCache.classRef(it, TAG_VOICE_CTRL) }
            voiceTriggerF?.let { members += DiscoveryCache.methodRef(it, TAG_VOICE_F) }
            voiceTriggerG?.let { members += DiscoveryCache.methodRef(it, TAG_VOICE_G) }
            voiceSessionStart?.let { members += DiscoveryCache.methodRef(it, TAG_VOICE_SESSION) }
            demandOpen?.let { members += DiscoveryCache.methodRef(it, TAG_DEMAND_K) }
            demandTranscription?.let { members += DiscoveryCache.methodRef(it, TAG_DEMAND_L) }
            demandOpenCause?.let { members += DiscoveryCache.methodRef(it, TAG_DEMAND_B) }
            textFieldCtor?.let { members += DiscoveryCache.ctorRef(it, TAG_TEXT_FIELD_CTOR) }
            keyboardRestrictionCtor?.let { members += DiscoveryCache.ctorRef(it, TAG_KBD_RESTRICT_CTOR) }
            keyboardRestrictionUpdate?.let { members += DiscoveryCache.methodRef(it, TAG_KBD_RESTRICT_UPDATE) }
            carAppHostKeyboardBlocked?.let { members += DiscoveryCache.methodRef(it, TAG_CAR_APP_HOST_BLOCKED) }
            parkedOnlyRestricted?.let { members += DiscoveryCache.methodRef(it, TAG_PARKED_ONLY_RESTRICTED) }
            keyboardForceDisabled?.let { members += DiscoveryCache.methodRef(it, TAG_KBD_FORCE_DISABLED) }
            searchHintMethod?.let { members += DiscoveryCache.methodRef(it, TAG_SEARCH_HINT_D) }
            keyboardCallbackInterface?.let { members += DiscoveryCache.classRef(it, TAG_KBD_CALLBACK) }
            return DiscoveryCache.CachePayload(members)
        }

        fun isEffectivelyEmpty(): Boolean =
            sensorCallbacks.isEmpty() &&
                imeCacheMethod == null &&
                voiceTriggerF == null &&
                locationKeyboardEnabled == null

    }

    @Volatile
    private var cached: DiscoveredTargets? = null

    fun discover(ctx: HookContext, force: Boolean = false): DiscoveredTargets {
        val profiler = StartupProfiler.current()
        if (!force) {
            cached?.let {
                profiler?.cacheResult = "MEMO"
                return it
            }
        } else {
            cached = null
        }

        val hostCtx = resolveCacheContext(ctx.packageName)
        val fingerprint = hostCtx?.let {
            DiscoveryCache.packageFingerprint(it, ctx.packageName)
        }

        if (!force && hostCtx != null && fingerprint != null) {
            val payload = profiler?.phase("discover_cache") {
                DiscoveryCache.load(hostCtx, DiscoveryCache.Namespace.GEARHEAD, fingerprint)
            } ?: DiscoveryCache.load(hostCtx, DiscoveryCache.Namespace.GEARHEAD, fingerprint)
            if (payload != null) {
                val resolved = resolveFromCache(ctx.classLoader, payload)
                if (resolved != null && !resolved.isEffectivelyEmpty()) {
                    val enriched = enrichDrivingGateAnchors(
                        ctx,
                        enrichDemandAnchors(ctx, resolved),
                    )
                    if (enriched != resolved) {
                        hostCtx?.let { hc ->
                            fingerprint?.let { fp ->
                                val payload = enriched.toCachePayload()
                                DiscoveryCache.save(hc, DiscoveryCache.Namespace.GEARHEAD, fp, payload)
                                DiscoveryCache.logWrite(
                                    ModuleLog.Process.GH,
                                    DiscoveryCache.Namespace.GEARHEAD,
                                    fp,
                                    payload.members.size,
                                )
                            }
                        }
                    } else if (enriched.demandOpen != null && resolved.demandOpen == null) {
                        if (hostCtx != null && fingerprint != null) {
                            val payload = enriched.toCachePayload()
                            DiscoveryCache.save(hostCtx, DiscoveryCache.Namespace.GEARHEAD, fingerprint, payload)
                            DiscoveryCache.logWrite(
                                ModuleLog.Process.GH,
                                DiscoveryCache.Namespace.GEARHEAD,
                                fingerprint,
                                payload.members.size,
                            )
                        }
                    }
                    DiscoveryCache.logHit(
                        ModuleLog.Process.GH,
                        DiscoveryCache.Namespace.GEARHEAD,
                        fingerprint,
                        payload.members.size,
                    )
                    profiler?.cacheResult = "HIT"
                    cached = enriched
                    return enriched
                }
                DiscoveryCache.logMiss(
                    ModuleLog.Process.GH,
                    DiscoveryCache.Namespace.GEARHEAD,
                    fingerprint,
                    "resolve_failed",
                )
            } else {
                DiscoveryCache.logMiss(
                    ModuleLog.Process.GH,
                    DiscoveryCache.Namespace.GEARHEAD,
                    fingerprint,
                    "no_entry",
                )
            }
        } else if (fingerprint != null) {
            profiler?.cacheResult = if (force) "MISS" else "DEFERRED"
            DiscoveryCache.logMiss(
                ModuleLog.Process.GH,
                DiscoveryCache.Namespace.GEARHEAD,
                fingerprint,
                if (force) "forced" else "no_context",
            )
        }

        if (profiler?.cacheResult == "unknown") {
            profiler.cacheResult = "MISS"
        }
        val scanned = profiler?.phase("discover_scan") { scan(ctx) } ?: scan(ctx)
        val enriched = enrichDrivingGateAnchors(ctx, enrichDemandAnchors(ctx, scanned))
        cached = enriched
        if (hostCtx != null && fingerprint != null && !enriched.isEffectivelyEmpty()) {
            val payload = enriched.toCachePayload()
            DiscoveryCache.save(hostCtx, DiscoveryCache.Namespace.GEARHEAD, fingerprint, payload)
            DiscoveryCache.logWrite(
                ModuleLog.Process.GH,
                DiscoveryCache.Namespace.GEARHEAD,
                fingerprint,
                payload.members.size,
            )
        }
        logDiscovery(enriched)
        return enriched
    }

    /**
     * Fill location / car-app / keyboard-restriction anchors missed by stale caches or
     * enum-safe scan skips (AA 17.4 lib/lhi/juv/jtg/gyr shapes).
     */
    private fun enrichDrivingGateAnchors(
        ctx: HookContext,
        base: DiscoveredTargets,
    ): DiscoveredTargets {
        val apkPath = ctx.sourcePaths.firstOrNull { it.endsWith(".apk") && apkContainsDex(it) }
            ?: ctx.sourcePath.takeIf { it.endsWith(".apk") }
        var parkingEnum = base.parkingEnumClass
        var locationQ = base.locationKeyboardEnabled
        var locationS = base.locationWheelSpeedNonZero
        var locationC = base.locationParkingState
        var locationF = base.locationSpeed
        var locationR = base.locationConfigAllowed
        var locationExtraBools = base.locationExtraBools
        var fusedParkingLd = base.fusedParkingLiveDataClass
        var parkedAppStop = base.parkedAppStopMethod
        var baseSpeedUpdate = base.baseSpeedUpdateMethod
        var videoAppsSupported = base.videoAppsSupportedMethod
        var carAppBlocked = base.carAppKeyboardBlocked
        var carAppConstraints = base.carAppConstraintsClass
        var carAppHostBlocked = base.carAppHostKeyboardBlocked
        var parkedOnlyRestricted = base.parkedOnlyRestricted
        var keyboardForceDisabled = base.keyboardForceDisabled
        var kbdRestrictUpdate = base.keyboardRestrictionUpdate
        var searchHint = base.searchHintMethod
        var sensorCallbacks = base.sensorCallbacks

        resolveLocationManagerBundle(ctx.classLoader, apkPath, parkingEnum)?.let { bundle ->
            if (locationQ == null) locationQ = bundle.q
            if (locationS == null) locationS = bundle.s
            if (locationF == null) locationF = bundle.speed
            if (locationR == null) locationR = bundle.r
            if (locationExtraBools.isEmpty() && bundle.extraBools.isNotEmpty()) {
                locationExtraBools = bundle.extraBools
            }
            // Replace cached false-positive parking (small enums without CAR_PARKED).
            val cachedParkOk = locationC != null &&
                resolveCarParkedConstant(locationC!!.returnType) != null
            if (!cachedParkOk) {
                locationC = bundle.c
                parkingEnum = bundle.parkingEnum
            } else if (parkingEnum == null) {
                parkingEnum = bundle.parkingEnum
            }
        }

        // Customize / PhoneActivityLaunchr reads LocationManager parking; if the full
        // LocationManager shape still missed, resolve parking alone via stable strings.
        val parkOk = locationC != null &&
            resolveCarParkedConstant(locationC!!.returnType) != null
        if (!parkOk) {
            resolveParkingGetter(ctx.classLoader, apkPath, parkingEnum)?.let { parking ->
                locationC = parking
                parkingEnum = parking.returnType
                ModuleLog.gearhead(
                    "GH-DRIVE-010",
                    "parking via PhoneActivityLaunchr/LocationManager anchor " +
                        "${parking.declaringClass.name}.${parking.name}()",
                    always = true,
                )
            }
        }

        if (fusedParkingLd == null || !isValidFusedParkingLiveDataClass(fusedParkingLd!!)) {
            fusedParkingLd = resolveFusedParkingLiveDataClass(ctx.classLoader, apkPath)
        }
        if (parkedAppStop == null || !isValidParkedAppStopMethod(parkedAppStop!!)) {
            parkedAppStop = resolveParkedAppStopMethod(ctx.classLoader, apkPath)
        }
        if (baseSpeedUpdate == null || !isValidBaseSpeedUpdateMethod(baseSpeedUpdate!!)) {
            baseSpeedUpdate = resolveBaseSpeedUpdateMethod(
                ctx.classLoader,
                apkPath,
                locationC?.declaringClass,
            )
        }
        if (videoAppsSupported == null || !isVideoAppsSupportedMethod(videoAppsSupported!!)) {
            videoAppsSupported = resolveVideoAppsSupportedMethod(ctx.classLoader, apkPath)
        }

        if (parkedOnlyRestricted == null) {
            parkedOnlyRestricted = resolveParkedOnlyRestricted(ctx.classLoader, apkPath)
        }
        if (keyboardForceDisabled == null) {
            keyboardForceDisabled = resolveKeyboardForceDisabled(ctx.classLoader, apkPath)
        }
        if (sensorCallbacks.size < 3) {
            val extras = resolveExtraSensorCallbacks(ctx.classLoader, apkPath)
            if (extras.isNotEmpty()) {
                val merged = linkedSetOf<Method>()
                merged.addAll(sensorCallbacks)
                merged.addAll(extras)
                sensorCallbacks = merged.toList()
            }
        }

        if (carAppBlocked == null || carAppHostBlocked == null) {
            val carApp = resolveCarAppBlockedMethods(ctx.classLoader, apkPath)
            if (carAppBlocked == null) {
                carAppBlocked = carApp.constraintsBlocked
                carAppConstraints = carApp.constraintsClass ?: carAppConstraints
            }
            if (carAppHostBlocked == null) {
                carAppHostBlocked = carApp.hostBlocked
            }
        }

        if (kbdRestrictUpdate == null) {
            kbdRestrictUpdate = resolveKeyboardRestrictionUpdate(ctx.classLoader, apkPath)
        }
        if (searchHint == null) {
            searchHint = resolveSearchHintMethod(ctx.classLoader, apkPath)
        }

        val changed = locationQ != base.locationKeyboardEnabled ||
            locationS != base.locationWheelSpeedNonZero ||
            locationC != base.locationParkingState ||
            locationF != base.locationSpeed ||
            locationR != base.locationConfigAllowed ||
            locationExtraBools != base.locationExtraBools ||
            parkingEnum != base.parkingEnumClass ||
            fusedParkingLd != base.fusedParkingLiveDataClass ||
            parkedAppStop != base.parkedAppStopMethod ||
            baseSpeedUpdate != base.baseSpeedUpdateMethod ||
            videoAppsSupported != base.videoAppsSupportedMethod ||
            carAppBlocked != base.carAppKeyboardBlocked ||
            carAppConstraints != base.carAppConstraintsClass ||
            carAppHostBlocked != base.carAppHostKeyboardBlocked ||
            parkedOnlyRestricted != base.parkedOnlyRestricted ||
            keyboardForceDisabled != base.keyboardForceDisabled ||
            kbdRestrictUpdate != base.keyboardRestrictionUpdate ||
            searchHint != base.searchHintMethod ||
            sensorCallbacks != base.sensorCallbacks

        if (changed) {
            ModuleLog.gearhead(
                "GH-DRIVE-010",
                "driving-gate enrich locQ=${locationQ != null} locS=${locationS != null} " +
                    "locC=${locationC != null} locR=${locationR != null} " +
                    "locExtra=${locationExtraBools.size} fusedLd=${fusedParkingLd != null} " +
                    "parkedAppStop=${parkedAppStop != null} baseSpeed=${baseSpeedUpdate != null} " +
                    "videoSup=${videoAppsSupported != null} " +
                    "carAppBlocked=${carAppBlocked != null} carAppHost=${carAppHostBlocked != null} " +
                    "parkedOnly=${parkedOnlyRestricted != null} " +
                    "kbdForceDisabled=${keyboardForceDisabled != null} " +
                    "kbdUpdate=${kbdRestrictUpdate != null} " +
                    "sensors=${sensorCallbacks.size} parkingEnum=${parkingEnum?.simpleName}",
                always = true,
            )
        }

        return base.copy(
            sensorCallbacks = sensorCallbacks,
            locationKeyboardEnabled = locationQ,
            locationWheelSpeedNonZero = locationS,
            locationParkingState = locationC,
            locationSpeed = locationF,
            locationConfigAllowed = locationR,
            locationExtraBools = locationExtraBools,
            parkingEnumClass = parkingEnum,
            fusedParkingLiveDataClass = fusedParkingLd,
            parkedAppStopMethod = parkedAppStop,
            baseSpeedUpdateMethod = baseSpeedUpdate,
            videoAppsSupportedMethod = videoAppsSupported,
            carAppKeyboardBlocked = carAppBlocked,
            carAppConstraintsClass = carAppConstraints,
            carAppHostKeyboardBlocked = carAppHostBlocked,
            parkedOnlyRestricted = parkedOnlyRestricted,
            keyboardForceDisabled = keyboardForceDisabled,
            keyboardRestrictionUpdate = kbdRestrictUpdate,
            searchHintMethod = searchHint,
        )
    }

    private data class LocationManagerBundle(
        /** Keyboard-allowed bool; letter `q` preferred, nullable when R8 renamed (AA 18.3+). */
        val q: Method?,
        /** Unlimited / parked-allowed bool; letter `s` preferred, nullable when renamed. */
        val s: Method?,
        /** Parking enum getter — required for Customize / PhoneActivityLaunchr. */
        val c: Method,
        val r: Method?,
        val speed: Method?,
        val parkingEnum: Class<*>,
        /** Remaining 0-arg bools (video-allowed etc.) after q/s/r assignment. */
        val extraBools: List<Method> = emptyList(),
    )

    private data class CarAppBlockedBundle(
        val constraintsBlocked: Method?,
        val constraintsClass: Class<*>?,
        val hostBlocked: Method?,
    )

    private fun resolveLocationManagerBundle(
        classLoader: ClassLoader,
        apkPath: String?,
        parkingEnumHint: Class<*>?,
    ): LocationManagerBundle? {
        val candidates = linkedSetOf<String>()
        apkPath?.let {
            // Preferred seed "lib" is 17.4-era; 18.1+ still has GH.LocationManager near lzl/ndt.
            candidates += findDexClassNamesNearNeedle(it, "GH.LocationManager", "lib")
            candidates += findDexClassNamesNearNeedle(it, "GH.UnlimitedPrvdr", null)
            candidates += findDexClassNamesNearNeedle(it, "Keyboard/config enabled changed", "lib")
            candidates += findDexClassNamesNearNeedle(it, "CAR_PARKED", "lhi")
            candidates += findDexClassNamesNearNeedle(it, "GH_CAR_PARKED", null)
        }
        candidates += listOf("lib", "lhu", "lhe", "lzl")
        if (parkingEnumHint != null) {
            candidates += parkingEnumHint.simpleName
        }

        var best: LocationManagerBundle? = null
        var bestScore = -1
        for (name in candidates) {
            val bundle = locationBundleFromClass(classLoader, name) ?: continue
            val score = locationBundleScore(bundle)
            if (score > bestScore) {
                best = bundle
                bestScore = score
            }
        }
        if (best != null) {
            ModuleLog.gearhead(
                "GH-DRIVE-010",
                "LocationManager via ${best.c.declaringClass.name} " +
                    "(park=${best.c.name} q=${best.q?.name} s=${best.s?.name} score=$bestScore)",
                always = true,
            )
            return best
        }

        if (apkPath == null) return null
        val dexFiles = collectDexFiles(classLoader, listOf(apkPath), null)
        val seen = linkedSetOf<String>()
        for ((_, dex) in dexFiles) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedGearheadClass(name) || !seen.add(name)) continue
                    locationBundleFromClass(classLoader, name)?.let { bundle ->
                        ModuleLog.gearhead(
                            "GH-DRIVE-010",
                            "LocationManager via shape ${bundle.c.declaringClass.name} " +
                                "(park=${bundle.c.name})",
                            always = true,
                        )
                        return bundle
                    }
                }
            }
        }
        return null
    }

    private fun locationBundleScore(bundle: LocationManagerBundle): Int {
        var score = 10 // valid CAR_PARKED parking getter
        if (bundle.q != null) score += 3
        if (bundle.s != null) score += 3
        if (bundle.r != null) score += 2
        if (bundle.speed != null) score += 1
        // Prefer hosts that look like LocationManager (several 0-arg bools), not a
        // neighbor that only exposes an unrelated small enum (AA 18.3 false positive).
        val boolCount = listOfNotNull(bundle.q, bundle.s, bundle.r).size
        score += boolCount * 2
        return score
    }

    /**
     * LocationManager shape: parking enum getter is required and must resolve
     * `CAR_PARKED`; 0-arg boolean / Float getters are optional. Letter names
     * (q/s/r/f/d) are soft preferences only so AA 18.3+ (bools renamed to s/t/u/v,
     * no boolean q) still unlocks Customize.
     */
    private fun locationBundleFromClass(classLoader: ClassLoader, className: String): LocationManagerBundle? {
        val clazz = loadObfuscatedClass(classLoader, className) ?: return null
        if (clazz.isInterface || Modifier.isAbstract(clazz.modifiers)) return null
        // Parking getter was `c()` on 17.4; AA 18.x may keep `c()` or rename — match by shape.
        val parkingGetter = clazz.declaredMethodsOrEmpty().firstOrNull {
            it.parameterCount == 0 &&
                !Modifier.isStatic(it.modifiers) &&
                it.returnType.isEnum &&
                isParkingEnum(it.returnType) &&
                resolveCarParkedConstant(it.returnType) != null
        } ?: return null

        val boolGetters = clazz.declaredMethodsOrEmpty().filter {
            it.parameterCount == 0 &&
                !Modifier.isStatic(it.modifiers) &&
                it.returnType == Boolean::class.javaPrimitiveType
        }
        val used = mutableSetOf<Method>()
        fun preferBool(vararg names: String): Method? {
            for (name in names) {
                val hit = boolGetters.firstOrNull { it.name == name } ?: continue
                if (used.add(hit)) return hit
            }
            val fallback = boolGetters.firstOrNull { it !in used } ?: return null
            used.add(fallback)
            return fallback
        }

        // Prefer historical letters; otherwise take remaining 0-arg bools so renamed
        // AA 18.3 gates (s/t/u/v, no boolean q) still get force-true hooks.
        val q = preferBool("q")
        val s = preferBool("s")
        // Config allowed: historical `r`; AA 18.3 uses `t` beside keyboard `s`.
        val r = preferBool("r", "t")
        // Leftovers include video-allowed (ex. `v` / type-11 bit 0) for YouTube.
        val extraBools = boolGetters.filter { it !in used }

        val speed = clazz.declaredMethodsOrEmpty().firstOrNull {
            it.parameterCount == 0 &&
                !Modifier.isStatic(it.modifiers) &&
                it.returnType == java.lang.Float::class.java &&
                (it.name == "f" || it.name == "d")
        } ?: clazz.declaredMethodsOrEmpty().firstOrNull {
            it.parameterCount == 0 &&
                !Modifier.isStatic(it.modifiers) &&
                it.returnType == java.lang.Float::class.java
        }

        return LocationManagerBundle(
            q,
            s,
            parkingGetter,
            r,
            speed,
            parkingGetter.returnType,
            extraBools,
        )
    }

    /**
     * Parking-only discovery for Customize (`GH.PhoneActivityLaunchr` aborts on
     * `CAR_MOVING`). Anchors on stable dex strings — never R8 class letters.
     */
    private fun resolveParkingGetter(
        classLoader: ClassLoader,
        apkPath: String?,
        parkingEnumHint: Class<*>?,
    ): Method? {
        val candidates = linkedSetOf<String>()
        apkPath?.let {
            candidates += findDexClassNamesNearNeedle(it, "GH.LocationManager", null)
            candidates += findDexClassNamesNearNeedle(it, "GH.PhoneActivityLaunchr", null)
            candidates += findDexClassNamesNearNeedle(
                it,
                "Abort phone activity launch (user is driving)",
                null,
            )
            candidates += findDexClassNamesNearNeedle(it, "CAR_PARKED", null)
            candidates += findDexClassNamesNearNeedle(it, "CAR_MOVING", null)
        }
        if (parkingEnumHint != null) {
            candidates += parkingEnumHint.simpleName
        }

        var best: Method? = null
        var bestScore = -1
        for (name in candidates) {
            val getter = parkingGetterFromClass(classLoader, name) ?: continue
            // Prefer LocationManager-like hosts (0-arg bools) over unrelated neighbors.
            val bools = getter.declaringClass.declaredMethodsOrEmpty().count {
                it.parameterCount == 0 &&
                    !Modifier.isStatic(it.modifiers) &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }
            val score = 10 + bools * 3
            if (score > bestScore) {
                best = getter
                bestScore = score
            }
        }
        if (best != null) return best

        if (apkPath == null) return null
        val dexFiles = collectDexFiles(classLoader, listOf(apkPath), null)
        val seen = linkedSetOf<String>()
        for ((_, dex) in dexFiles) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedGearheadClass(name) || !seen.add(name)) continue
                    parkingGetterFromClass(classLoader, name)?.let { return it }
                }
            }
        }
        return null
    }

    private fun parkingGetterFromClass(classLoader: ClassLoader, className: String): Method? {
        val clazz = loadObfuscatedClass(classLoader, className) ?: return null
        if (clazz.isInterface || Modifier.isAbstract(clazz.modifiers)) return null
        return clazz.declaredMethodsOrEmpty().firstOrNull {
            it.parameterCount == 0 &&
                !Modifier.isStatic(it.modifiers) &&
                it.returnType.isEnum &&
                isParkingEnum(it.returnType) &&
                resolveCarParkedConstant(it.returnType) != null
        }
    }

    /**
     * Resolves the parked constant by enum **name** (`CAR_PARKED`), not R8 field
     * letters (`a`/`b`/`c` on AA 18.3). Rejects unrelated small enums near the
     * LocationManager dex window.
     */
    private fun resolveCarParkedConstant(enumClass: Class<*>): Any? {
        if (!enumClass.isEnum) return null
        @Suppress("UNCHECKED_CAST")
        val asEnum = enumClass as Class<out Enum<*>>
        for (name in listOf("CAR_PARKED", "GH_CAR_PARKED", "EVENT_CAR_PARKED")) {
            runCatching { java.lang.Enum.valueOf(asEnum, name) }.getOrNull()?.let { return it }
        }
        return runCatching {
            val field = enumClass.declaredFieldsOrEmpty().firstOrNull { field ->
                (field.name == "CAR_PARKED" ||
                    field.name == "GH_CAR_PARKED" ||
                    field.name == "EVENT_CAR_PARKED") &&
                    Modifier.isStatic(field.modifiers)
            } ?: return@runCatching null
            field.isAccessible = true
            field.get(null)
        }.getOrNull()
    }

    private fun resolveParkedOnlyRestricted(
        classLoader: ClassLoader,
        apkPath: String?,
    ): Method? {
        val candidates = linkedSetOf<String>()
        apkPath?.let {
            // Constraints log tag sits far from Llop; in AA 18.3 — use wide window + video string.
            candidates += findDexClassNamesNearNeedle(
                it,
                "CarApp.H.Constraints",
                null,
                WIDE_NEEDLE_WINDOW,
            )
            candidates += findDexClassNamesNearNeedle(
                it,
                "Video allowed changed to %s dispatched to app %s",
                null,
                WIDE_NEEDLE_WINDOW,
            )
            candidates += findDexClassNamesNearNeedle(
                it,
                "Keyboard enablement changed to %s dispatched to app %s",
                null,
                WIDE_NEEDLE_WINDOW,
            )
            candidates += findDexClassNamesNearNeedle(
                it,
                "ParkedOnlyOnClickListener onClick, restricted=%b",
                null,
                WIDE_NEEDLE_WINDOW,
            )
            candidates += findDexClassNamesNearNeedle(it, "isParkedOnly=", null, WIDE_NEEDLE_WINDOW)
        }
        for (name in candidates) {
            parkedOnlyGateFromClass(classLoader, name)?.let { hit ->
                ModuleLog.gearhead(
                    "GH-DRIVE-010",
                    "parked-only gate ${hit.declaringClass.name}.${hit.name}()",
                    always = true,
                )
                return hit
            }
        }
        // Full shape walk: static ()Z + ComponentName (AA 18.3 Constraints host).
        if (apkPath == null) return null
        val dexFiles = collectDexFiles(classLoader, listOf(apkPath), null)
        val seen = linkedSetOf<String>()
        for ((_, dex) in dexFiles) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedGearheadClass(name) || !seen.add(name)) continue
                    parkedOnlyGateFromClass(classLoader, name)?.let { hit ->
                        ModuleLog.gearhead(
                            "GH-DRIVE-010",
                            "parked-only gate via shape ${hit.declaringClass.name}.${hit.name}()",
                            always = true,
                        )
                        return hit
                    }
                }
            }
        }
        return null
    }

    private fun parkedOnlyGateFromClass(classLoader: ClassLoader, className: String): Method? {
        val clazz = loadObfuscatedClass(classLoader, className) ?: return null
        if (clazz.isInterface || clazz.name.contains('$')) return null
        val hasComponent = clazz.declaredFieldsOrEmpty().any { f ->
            f.type.name == "android.content.ComponentName" && !Modifier.isStatic(f.modifiers)
        }
        if (!hasComponent) return null
        return clazz.declaredMethodsOrEmpty().firstOrNull { isParkedOnlyRestrictedGate(it) }
            ?: clazz.declaredMethodsOrEmpty().firstOrNull {
                Modifier.isStatic(it.modifiers) &&
                    it.parameterCount == 0 &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }
    }

    private fun isValidFusedParkingLiveDataClass(clazz: Class<*>): Boolean {
        if (clazz.isInterface || Modifier.isAbstract(clazz.modifiers) || clazz.name.contains('$')) {
            return false
        }
        val hasGetValue = generateSequence(clazz as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethodsOrEmpty().asSequence() }
            .any {
                it.parameterCount == 0 &&
                    !Modifier.isStatic(it.modifiers) &&
                    it.returnType == Any::class.java &&
                    (it.name == "e" || it.name == "getValue")
            }
        val hasParkingEnumField = clazz.declaredFieldsOrEmpty().any {
            !Modifier.isStatic(it.modifiers) && it.type.isEnum && isParkingEnum(it.type)
        }
        val hasVoidRecompute = clazz.declaredMethodsOrEmpty().count {
            it.parameterCount == 0 &&
                !Modifier.isStatic(it.modifiers) &&
                it.returnType == Void.TYPE
        } >= 2
        return hasGetValue && hasParkingEnumField && hasVoidRecompute
    }

    /**
     * GH.FusedParkingLD LiveData host (ex. ncs). Wide needle — tag sits ~36KB from Lncs;.
     */
    private fun resolveFusedParkingLiveDataClass(
        classLoader: ClassLoader,
        apkPath: String?,
    ): Class<*>? {
        val candidates = linkedSetOf<String>()
        apkPath?.let {
            candidates += findDexClassNamesNearNeedle(
                it,
                "GH.FusedParkingLD",
                null,
                WIDE_NEEDLE_WINDOW,
            )
            candidates += findDexClassNamesNearNeedle(
                it,
                "Fused parking state changed to %b",
                null,
                WIDE_NEEDLE_WINDOW,
            )
        }
        for (name in candidates) {
            val clazz = loadObfuscatedClass(classLoader, name) ?: continue
            if (!isValidFusedParkingLiveDataClass(clazz)) continue
            ModuleLog.gearhead(
                "GH-DRIVE-010",
                "FusedParkingLD via ${clazz.name}",
                always = true,
            )
            return clazz
        }
        return null
    }

    private fun isValidParkedAppStopMethod(method: Method): Boolean {
        if (method.returnType != Void.TYPE || method.parameterCount != 1) return false
        if (Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers)) return false
        val arg = method.parameterTypes[0]
        if (arg.isPrimitive || arg == String::class.java || arg == CharSequence::class.java) {
            return false
        }
        // Prefer observer bridges (dC/onChanged) or short names on synthetic holders.
        return method.name == "dC" ||
            method.name == "onChanged" ||
            (method.name.length <= 2 && method.declaringClass.declaredFieldsOrEmpty().any { it.isSynthetic })
    }

    /**
     * ParkedAppMgr stop observer — void(Object) near Stopping dashboard log.
     * MethodReplacement no-ops it so isParkedOnly native apps are not killed.
     */
    private fun resolveParkedAppStopMethod(
        classLoader: ClassLoader,
        apkPath: String?,
    ): Method? {
        val candidates = linkedSetOf<String>()
        apkPath?.let {
            candidates += findDexClassNamesNearNeedle(
                it,
                "Stopping %s. Showing dashboard instead",
                null,
                WIDE_NEEDLE_WINDOW,
            )
            candidates += findDexClassNamesNearNeedle(
                it,
                "GH.ParkedAppMgr",
                null,
                WIDE_NEEDLE_WINDOW,
            )
        }
        var best: Method? = null
        var bestScore = -1
        for (name in candidates) {
            val clazz = loadObfuscatedClass(classLoader, name) ?: continue
            for (method in clazz.declaredMethodsOrEmpty()) {
                if (Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers)) {
                    continue
                }
                if (method.returnType != Void.TYPE || method.parameterCount != 1) continue
                val arg = method.parameterTypes[0]
                if (arg.isPrimitive || arg == String::class.java || arg == CharSequence::class.java) {
                    continue
                }
                // Bridge observers use Object; concrete payloads use short defpackage types.
                var score = 0
                if (method.name == "dC" || method.name == "onChanged") score += 10
                if (method.name.length <= 2) score += 2
                if (arg != Any::class.java) score += 5
                if (clazz.declaredFieldsOrEmpty().any { it.isSynthetic }) score += 4
                if (score > bestScore) {
                    best = method
                    bestScore = score
                }
            }
        }
        best?.let { hit ->
            ModuleLog.gearhead(
                "GH-DRIVE-010",
                "ParkedAppMgr stop via ${hit.declaringClass.name}.${hit.name}(" +
                    "${hit.parameterTypes[0].simpleName}) score=$bestScore",
                always = true,
            )
            return hit
        }
        return null
    }

    private fun isValidBaseSpeedUpdateMethod(method: Method): Boolean {
        if (Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers)) return false
        if (method.returnType != Void.TYPE || method.parameterCount != 2) return false
        val p = method.parameterTypes
        return p[0] == java.lang.Float::class.java && p[1] == Long::class.javaPrimitiveType
    }

    /**
     * GH.BaseSpeedProvider speed-to-parking update method: void(java.lang.Float, long).
     * Shared parent of WheelSpeedProvider, CarLocationProvider (rawId=10), and FusedLocationProvider.
     * Prefers walking already-discovered LocationManager's field graph (instant, zero R8 names),
     * falling back to stable log-tag DEX anchors.
     */
    private fun resolveBaseSpeedUpdateMethod(
        classLoader: ClassLoader,
        apkPath: String?,
        locationManagerClass: Class<*>?,
    ): Method? {
        val inspected = linkedSetOf<Class<*>>()
        fun inspectHierarchy(start: Class<*>?): Method? {
            var cur = start
            while (cur != null && cur != Any::class.java) {
                if (inspected.add(cur)) {
                    val hit = baseSpeedMethodFromClass(cur)
                    if (hit != null) return hit
                }
                cur = cur.superclass
            }
            return null
        }

        locationManagerClass?.declaredFieldsOrEmpty()?.forEach { field ->
            val type = field.type
            if (type.isPrimitive || type == Any::class.java || type.name.startsWith("java.")) return@forEach
            inspectHierarchy(type)?.let { hit ->
                ModuleLog.gearhead(
                    "GH-DRIVE-010",
                    "BaseSpeedProvider via LocationManager field ${hit.declaringClass.name}.${hit.name}(Float, long)",
                    always = true,
                )
                return hit
            }
        }

        val candidates = linkedSetOf<String>()
        apkPath?.let {
            candidates += findDexClassNamesNearNeedle(it, "GH.BaseSpeedProvider", null, WIDE_NEEDLE_WINDOW)
            candidates += findDexClassNamesNearNeedle(it, "GH.WheelSpeedProvider", null, WIDE_NEEDLE_WINDOW)
            candidates += findDexClassNamesNearNeedle(it, "GH.CarLocationProvider", null, WIDE_NEEDLE_WINDOW)
            candidates += findDexClassNamesNearNeedle(it, "GH.FusedLocationProvide", null, WIDE_NEEDLE_WINDOW)
        }
        for (name in candidates) {
            val clazz = loadObfuscatedClass(classLoader, name) ?: continue
            inspectHierarchy(clazz)?.let { hit ->
                ModuleLog.gearhead(
                    "GH-DRIVE-010",
                    "BaseSpeedProvider via anchor ${hit.declaringClass.name}.${hit.name}(Float, long)",
                    always = true,
                )
                return hit
            }
        }
        return null
    }

    private fun baseSpeedMethodFromClass(clazz: Class<*>): Method? {
        if (clazz.isInterface || clazz.name.contains('$')) return null
        val speedUpdate = clazz.declaredMethodsOrEmpty().firstOrNull { isValidBaseSpeedUpdateMethod(it) }
            ?: return null
        // Confirm BaseSpeedProvider shape: abstract class with 0-arg Float getter & parking-enum getter.
        val hasFloatGetter = clazz.declaredMethodsOrEmpty().any {
            !Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 0 &&
                it.returnType == java.lang.Float::class.java
        }
        val hasParkingGetter = clazz.declaredMethodsOrEmpty().any {
            !Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 0 &&
                it.returnType.isEnum &&
                isParkingEnum(it.returnType)
        }
        return if (hasFloatGetter && hasParkingGetter) speedUpdate else null
    }

    private fun isVideoAppsSupportedMethod(method: Method): Boolean {
        if (!Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers)) return false
        if (method.returnType != Boolean::class.javaPrimitiveType || method.parameterCount != 3) {
            return false
        }
        val p = method.parameterTypes
        return p[0].name == "com.google.android.gms.car.CarInfo" &&
            p[1].name == "com.google.android.gms.car.CarUiInfo" &&
            p[2] == Boolean::class.javaPrimitiveType
    }

    /**
     * Resolves Gearhead's head-unit video-app eligibility gate:
     * `static boolean *(CarInfo, CarUiInfo, boolean)` (called by CAR.VALIDATOR and AA Settings).
     * Purely public GMS FQCN signature — zero obfuscated names or version checks.
     */
    private fun resolveVideoAppsSupportedMethod(
        classLoader: ClassLoader,
        apkPath: String?,
    ): Method? {
        val candidates = linkedSetOf<String>()
        apkPath?.let {
            candidates += findDexClassNamesNearNeedle(
                it,
                "areVideoAppsSupported: %s, devHU: %s, pdkBypass: %s",
                null,
                WIDE_NEEDLE_WINDOW,
            )
            candidates += findDexClassNamesNearNeedle(
                it,
                "Failed to fetch CarUiInfo for parked video check",
                null,
                WIDE_NEEDLE_WINDOW,
            )
        }
        for (name in candidates) {
            val clazz = loadObfuscatedClass(classLoader, name) ?: continue
            val hit = clazz.declaredMethodsOrEmpty().firstOrNull { isVideoAppsSupportedMethod(it) }
            if (hit != null) {
                ModuleLog.gearhead(
                    "GH-DRIVE-010",
                    "videoAppsSupported via anchor ${hit.declaringClass.name}.${hit.name}(CarInfo, CarUiInfo, boolean)",
                    always = true,
                )
                return hit
            }
        }
        if (apkPath == null) return null
        val dexFiles = collectDexFiles(classLoader, listOf(apkPath), null)
        val seen = linkedSetOf<String>()
        for ((_, dex) in dexFiles) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedGearheadClass(name) || !seen.add(name)) continue
                    val clazz = loadObfuscatedClass(classLoader, name) ?: continue
                    val hit = clazz.declaredMethodsOrEmpty().firstOrNull { isVideoAppsSupportedMethod(it) }
                    if (hit != null) {
                        ModuleLog.gearhead(
                            "GH-DRIVE-010",
                            "videoAppsSupported via shape ${hit.declaringClass.name}.${hit.name}(CarInfo, CarUiInfo, boolean)",
                            always = true,
                        )
                        return hit
                    }
                }
            }
        }
        return null
    }

    /**
     * Phenotype flag that makes AppDecor OR type-11 bit 2 back on after sensor spoof
     * (`ContentBrowse__keyboard_force_disabled` / acma.e on AA 17.4).
     */
    private fun resolveKeyboardForceDisabled(
        classLoader: ClassLoader,
        apkPath: String?,
    ): Method? {
        val candidates = linkedSetOf<String>()
        apkPath?.let {
            candidates += findDexClassNamesNearNeedle(
                it,
                "ContentBrowse__keyboard_force_disabled",
                "acma",
            )
            candidates += findDexClassNamesNearNeedle(
                it,
                "Overriding driving status data!",
                "acma",
            )
        }
        candidates += listOf("acma")
        // Prefer short phenotype host (acma / addb-shaped) over dump helpers that share the string.
        val ordered = candidates.sortedBy { name ->
            when {
                name == "acma" -> 0
                name.length <= 4 -> 1
                else -> 2
            }
        }
        for (name in ordered) {
            val clazz = loadObfuscatedClass(classLoader, name) ?: continue
            // Require a cluster of static boolean 0-arg methods (phenotype host shape).
            val staticBools = clazz.declaredMethodsOrEmpty().filter {
                Modifier.isStatic(it.modifiers) &&
                    it.parameterCount == 0 &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }
            if (staticBools.size < 3 && name != "acma") continue
            // Prefer historical `e()`; otherwise first single-letter static bool (R8 may rename).
            val hit = staticBools.firstOrNull { it.name == "e" }
                ?: staticBools.firstOrNull { it.name.length == 1 }
                ?: continue
            ModuleLog.gearhead(
                "GH-DRIVE-010",
                "keyboard force-disabled ${clazz.name}.${hit.name}()",
                always = true,
            )
            return hit
        }
        return null
    }

    private fun resolveExtraSensorCallbacks(
        classLoader: ClassLoader,
        apkPath: String?,
    ): List<Method> {
        val seeds = linkedSetOf("lhs", "lic", "lht", "adyk", "lhp", "juv")
        apkPath?.let {
            seeds += findDexClassNamesNearNeedle(it, "GH.PreflightDriveStatus", "mdr")
            seeds += findDexClassNamesNearNeedle(it, "GH.LocationManager", "lic")
            seeds += findDexClassNamesNearNeedle(it, "Unable to setup driveStatusEventListener", "mdr")
            seeds += findDexClassNamesNearNeedle(it, "Overriding driving status data!", "lhs")
            seeds += findDexClassNamesNearNeedle(it, "onSensorChanged drivingStatus", "lhs")
        }
        val out = linkedSetOf<Method>()
        for (name in seeds) {
            val clazz = loadObfuscatedClass(classLoader, name) ?: continue
            clazz.declaredMethodsOrEmpty()
                .filter { isSensorCallback(it) && !Modifier.isAbstract(it.modifiers) }
                .forEach { out += it }
        }
        return out.toList()
    }

    private fun resolveCarAppBlockedMethods(
        classLoader: ClassLoader,
        apkPath: String?,
    ): CarAppBlockedBundle {
        val candidates = linkedSetOf<String>()
        apkPath?.let {
            candidates += findDexClassNamesNearNeedle(it, "GH.CarApp", "juv")
            candidates += findDexClassNamesNearNeedle(it, "Current status:", "jtg")
        }
        candidates += listOf("juv", "jtg")

        var constraintsBlocked: Method? = null
        var constraintsClass: Class<*>? = null
        var hostBlocked: Method? = null

        for (name in candidates) {
            val clazz = loadObfuscatedClass(classLoader, name) ?: continue
            if (constraintsBlocked == null) {
                clazz.declaredMethodsOrEmpty().firstOrNull { isCarAppKeyboardBlocked(it) }?.let { method ->
                    constraintsBlocked = method
                    constraintsClass = clazz
                }
            }
            if (hostBlocked == null) {
                clazz.declaredMethodsOrEmpty().firstOrNull { isCarAppHostKeyboardGate(it) }?.let { method ->
                    hostBlocked = method
                }
            }
        }
        return CarAppBlockedBundle(constraintsBlocked, constraintsClass, hostBlocked)
    }

    private fun resolveKeyboardRestrictionUpdate(
        classLoader: ClassLoader,
        apkPath: String?,
    ): Method? {
        val candidates = linkedSetOf<String>()
        apkPath?.let {
            candidates += findDexClassNamesNearNeedle(it, "isKeyboardAllowed", "gyr")
        }
        candidates += listOf("gyr", "gyq")
        for (name in candidates) {
            val clazz = loadObfuscatedClass(classLoader, name) ?: continue
            val hit = clazz.declaredMethodsOrEmpty().firstOrNull { isKeyboardRestrictionUpdate(it) }
            if (hit != null) {
                ModuleLog.gearhead(
                    "GH-DRIVE-010",
                    "keyboard restriction update ${clazz.name}.${hit.name}()",
                    always = true,
                )
                return hit
            }
        }
        return null
    }

    private fun resolveSearchHintMethod(classLoader: ClassLoader, apkPath: String?): Method? {
        val candidates = linkedSetOf<String>()
        apkPath?.let {
            candidates += findDexClassNamesNearNeedle(it, "isKeyboardAllowed", "gyq")
        }
        candidates += listOf("gyq", "kab")
        for (name in candidates) {
            val clazz = loadObfuscatedClass(classLoader, name) ?: continue
            clazz.declaredMethodsOrEmpty().firstOrNull { isSearchHintBuilder(it, clazz) }?.let { return it }
        }
        return null
    }

    private fun findDexClassNamesNearNeedle(
        apkPath: String,
        needle: String,
        preferredSimpleName: String? = null,
        windowBytes: Int = 4096,
    ): List<String> {
        // Always harvest short class descriptors near the string. Preferring an old R8 seed
        // (e.g. "lib") must NOT hide neighbors (AA 18.1 LocationManager is lzl, not lib).
        // Video/fused/ParkedAppMgr log tags often sit ~30–40KB from L…; use WIDE_NEEDLE_WINDOW.
        val nearby = linkedSetOf<String>()
        val classRegex = Regex("""L(?:defpackage/)?([a-z]{2,5});""")
        val half = windowBytes.coerceAtLeast(4096)
        runCatching {
            java.util.zip.ZipFile(File(apkPath)).use { zip ->
                val dexNames = zip.entries().asSequence()
                    .map { it.name }
                    .filter { it == "classes.dex" || it.matches(Regex("classes\\d+\\.dex")) }
                    .toList()
                for (dexName in dexNames) {
                    val entry = zip.getEntry(dexName) ?: continue
                    val text = zip.getInputStream(entry).readBytes().toString(Charsets.ISO_8859_1)
                    var idx = text.indexOf(needle)
                    while (idx >= 0) {
                        val start = (idx - half).coerceAtLeast(0)
                        val end = (idx + needle.length + half).coerceAtMost(text.length)
                        val slice = text.substring(start, end)
                        for (match in classRegex.findAll(slice)) {
                            nearby.add(match.groupValues[1])
                        }
                        idx = text.indexOf(needle, idx + needle.length)
                    }
                }
            }
        }.onFailure {
            ModuleLog.gearhead("GH-DRIVE-010", "dex anchor scan failed: ${it.message}", always = true)
        }
        val ordered = linkedSetOf<String>()
        if (!preferredSimpleName.isNullOrEmpty()) {
            ordered.add(preferredSimpleName)
        }
        ordered.addAll(nearby)
        return ordered.toList()
    }

    /**
     * Gearhead 174663004+ DemandController (qfx-shaped) carries log tag GH.DemandController.
     * Stale caches often have demand_l on a View false-positive but no demand_k — re-anchor here.
     */
    private fun enrichDemandAnchors(
        ctx: HookContext,
        base: DiscoveredTargets,
    ): DiscoveredTargets {
        if (base.demandOpen != null &&
            base.demandTranscription?.declaringClass == base.demandOpen?.declaringClass
        ) {
            return base
        }
        val resolved = resolveDemandControllerTargets(
            ctx,
            baseOpen = base.demandOpen,
            baseTranscription = base.demandTranscription,
            baseVoice = base.voiceController,
        )
        return base.copy(
            demandOpen = resolved.demandOpen,
            demandTranscription = resolved.demandTranscription,
            voiceController = resolved.voiceController ?: base.voiceController,
        )
    }

    /** Last-chance demand open resolver for hook install when cache/scan missed demand_k. */
    fun resolveDemandOpen(ctx: HookContext): Method? {
        cached?.demandOpen?.let { return it }
        return resolveDemandControllerTargets(ctx).demandOpen
    }

    private data class DemandControllerTargets(
        val demandOpen: Method?,
        val demandTranscription: Method?,
        val voiceController: Class<*>?,
    )

    private fun resolveDemandControllerTargets(
        ctx: HookContext,
        baseOpen: Method? = null,
        baseTranscription: Method? = null,
        baseVoice: Class<*>? = null,
    ): DemandControllerTargets {
        if (baseOpen != null &&
            baseTranscription?.declaringClass == baseOpen.declaringClass
        ) {
            return DemandControllerTargets(baseOpen, baseTranscription, baseVoice)
        }

        var demandOpen = baseOpen
        var demandTranscription = baseTranscription
        var voiceController = baseVoice

        val apkPath = ctx.sourcePaths.firstOrNull { it.endsWith(".apk") && apkContainsDex(it) }
            ?: ctx.sourcePath
        val anchoredNames = findDemandControllerClassNamesNearAnchor(apkPath)
        for (className in anchoredNames) {
            val hit = demandTargetsFromClass(ctx.classLoader, className, "anchor") ?: continue
            // AppCompat's ActionMode shares the k/l/j/m + Context shape, so a scan match only
            // stands when the log-tag anchor confirms its class.
            if (demandOpen == null || demandOpen.declaringClass.simpleName !in anchoredNames) {
                demandOpen = hit.demandOpen
            }
            if (demandTranscription == null || demandTranscription.declaringClass != hit.voiceController) {
                demandTranscription = hit.demandTranscription
            }
            if (voiceController == null) voiceController = hit.voiceController
            if (demandOpen != null) break
        }

        if (demandOpen == null) {
            val seen = mutableSetOf<String>()
            val dexFiles = collectDexFiles(
                ctx.classLoader,
                ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) },
                ctx.packageName,
            )
            for ((_, dex) in dexFiles) {
                var shapeHit: DemandControllerTargets? = null
                runCatching {
                    val entries = dex.entries()
                    while (entries.hasMoreElements()) {
                        val name = normalizeDexClassName(entries.nextElement())
                        if (!isObfuscatedGearheadClass(name) || !seen.add(name)) continue
                        shapeHit = demandTargetsFromClass(ctx.classLoader, name, "shape") ?: continue
                        break
                    }
                }
                val hit = shapeHit ?: continue
                demandOpen = hit.demandOpen
                demandTranscription = hit.demandTranscription
                voiceController = hit.voiceController
                break
            }
        }

        if (demandOpen == null && demandTranscription != null &&
            !looksLikeDemandController(demandTranscription.declaringClass, null)
        ) {
            demandTranscription = null
        }
        return DemandControllerTargets(demandOpen, demandTranscription, voiceController)
    }

    private fun demandTargetsFromClass(
        classLoader: ClassLoader,
        className: String,
        via: String,
    ): DemandControllerTargets? {
        val clazz = loadObfuscatedClass(classLoader, className) ?: return null
        if (!looksLikeDemandController(clazz, null)) return null
        val open = clazz.declaredMethodsOrEmpty().firstOrNull { isDemandOpenK(it) }
            ?: clazz.declaredMethodsOrEmpty().firstOrNull { isDemandOpenN(it) }
            ?: return null
        val transcription = clazz.declaredMethodsOrEmpty().firstOrNull { isDemandTranscriptionL(it) }
        ModuleLog.gearhead(
            "GH-DRIVE-010",
            "DemandController via $via ${clazz.name} open=${open.name} transcription=${transcription?.name}",
            always = true,
        )
        return DemandControllerTargets(open, transcription, clazz)
    }

    /** Find obfuscated class names in the dex window around GH.DemandController log tag. */
    private fun findDemandControllerClassNamesNearAnchor(apkPath: String): List<String> {
        val names = linkedSetOf<String>()
        val needles = listOf("GH.DemandController", "openDemandSpace:")
        runCatching {
            java.util.zip.ZipFile(File(apkPath)).use { zip ->
                val dexNames = zip.entries().asSequence()
                    .map { it.name }
                    .filter { it == "classes.dex" || it.matches(Regex("classes\\d+\\.dex")) }
                    .toList()
                for (dexName in dexNames) {
                    val entry = zip.getEntry(dexName) ?: continue
                    val bytes = zip.getInputStream(entry).readBytes()
                    val text = bytes.toString(Charsets.ISO_8859_1)
                    for (needle in needles) {
                        var idx = text.indexOf(needle)
                        while (idx >= 0) {
                            val start = (idx - 4096).coerceAtLeast(0)
                            val end = (idx + needle.length + 4096).coerceAtMost(text.length)
                            val slice = text.substring(start, end)
                            val pattern = Regex("""L(?:defpackage/)?([a-z]{2,5});""")
                            for (match in pattern.findAll(slice)) {
                                names.add(match.groupValues[1])
                            }
                            idx = text.indexOf(needle, idx + needle.length)
                        }
                    }
                }
            }
        }.onFailure {
            ModuleLog.gearhead(
                "GH-DRIVE-010",
                "demand anchor scan failed: ${it.message}",
                always = true,
            )
        }
        return names.toList()
    }

    fun invalidate(context: Context? = resolveHostContext()) {
        cached = null
        context?.let { DiscoveryCache.clear(it, DiscoveryCache.Namespace.GEARHEAD) }
    }

    private fun resolveFromCache(
        classLoader: ClassLoader,
        payload: DiscoveryCache.CachePayload,
    ): DiscoveredTargets? {
        fun methods(tag: String) = payload.members
            .filter { it.tag == tag }
            .mapNotNull { DiscoveryCache.resolveMethod(classLoader, it) }

        fun method(tag: String) = methods(tag).firstOrNull()
        fun clazz(tag: String) = payload.members
            .firstOrNull { it.tag == tag }
            ?.let { DiscoveryCache.resolveClass(classLoader, it) }

        fun ctor(tag: String) = payload.members
            .firstOrNull { it.tag == tag }
            ?.let { DiscoveryCache.resolveConstructor(classLoader, it) }

        return DiscoveredTargets(
            sensorCallbacks = methods(TAG_SENSOR),
            locationKeyboardEnabled = method(TAG_LOC_Q),
            locationWheelSpeedNonZero = method(TAG_LOC_S),
            locationParkingState = method(TAG_LOC_C),
            locationSpeed = method(TAG_LOC_F),
            locationConfigAllowed = method(TAG_LOC_R),
            locationExtraBools = methods(TAG_LOC_EXTRA_BOOL),
            parkingEnumClass = clazz(TAG_PARK_ENUM),
            fusedParkingLiveDataClass = clazz(TAG_FUSED_PARKING_LD),
            parkedAppStopMethod = method(TAG_PARKED_APP_STOP),
            baseSpeedUpdateMethod = method(TAG_BASE_SPEED_UPDATE),
            videoAppsSupportedMethod = method(TAG_VIDEO_APPS_SUPPORTED),
            assistantKeyboardEnabled = method(TAG_ASSIST_KBD),
            carUiTouchscreen = method(TAG_CAR_UI_A),
            carUiTouchpad = method(TAG_CAR_UI_B),
            carAppKeyboardBlocked = method(TAG_CAR_APP_BLOCKED),
            carAppConstraintsClass = clazz(TAG_CAR_APP_CONSTRAINTS),
            imeServiceClass = clazz(TAG_IME_SERVICE),
            imeCacheMethod = method(TAG_IME_CACHE),
            imeStartExternal = method(TAG_IME_START),
            imeFragmentBase = clazz(TAG_IME_FRAG_BASE),
            imeOnStart = method(TAG_IME_ON_START),
            imeUnlockMethods = methods(TAG_IME_UNLOCK_D),
            imeRotaryLockout = method(TAG_IME_ROTARY_K),
            imeFactory = method(TAG_IME_FACTORY_E),
            voiceController = clazz(TAG_VOICE_CTRL),
            voiceTriggerF = method(TAG_VOICE_F),
            voiceTriggerG = method(TAG_VOICE_G),
            voiceSessionStart = method(TAG_VOICE_SESSION),
            demandOpen = method(TAG_DEMAND_K),
            demandTranscription = method(TAG_DEMAND_L),
            demandOpenCause = method(TAG_DEMAND_B),
            textFieldCtor = ctor(TAG_TEXT_FIELD_CTOR),
            keyboardRestrictionCtor = ctor(TAG_KBD_RESTRICT_CTOR),
            keyboardRestrictionUpdate = method(TAG_KBD_RESTRICT_UPDATE),
            carAppHostKeyboardBlocked = method(TAG_CAR_APP_HOST_BLOCKED),
            parkedOnlyRestricted = method(TAG_PARKED_ONLY_RESTRICTED),
            keyboardForceDisabled = method(TAG_KBD_FORCE_DISABLED),
            searchHintMethod = method(TAG_SEARCH_HINT_D),
            keyboardCallbackInterface = clazz(TAG_KBD_CALLBACK),
            fromCache = true,
        )
    }

    private fun scan(ctx: HookContext): DiscoveredTargets {
        ModuleLog.gearhead(
            "GH-DRIVE-010",
            "dex scan starting paths=${ctx.sourcePaths.size}",
            always = true,
        )

        val carRegionId = runCatching {
            Reflect.findClass("com.google.android.gms.car.display.CarRegionId", ctx.classLoader)
        }.getOrNull()
        val voiceSessionConfig = runCatching {
            Reflect.findClass(
                "com.google.android.gearhead.sdk.assistant.VoiceSessionConfig",
                ctx.classLoader,
            )
        }.getOrNull()
        val fragmentClass = runCatching {
            Reflect.findClass("androidx.fragment.app.Fragment", ctx.classLoader)
        }.getOrNull() ?: runCatching {
            Reflect.findClass("android.support.v4.app.Fragment", ctx.classLoader)
        }.getOrNull() ?: runCatching {
            Reflect.findClass("android.app.Fragment", ctx.classLoader)
        }.getOrNull()

        // Shape-first: no short-name seeds or early exit — every cache miss walks dex by API shape.
        val sensorMethods = linkedSetOf<Method>()
        var parkingEnum: Class<*>? = null
        var locationQ: Method? = null
        var locationS: Method? = null
        var locationC: Method? = null
        var locationF: Method? = null
        var locationR: Method? = null
        var assistKbd: Method? = null
        var carUiA: Method? = null
        var carUiB: Method? = null
        var carAppBlocked: Method? = null
        var carAppConstraints: Class<*>? = null
        var imeService: Class<*>? = null
        var imeCache: Method? = null
        var imeStart: Method? = null
        var imeFragBase: Class<*>? = null
        var imeOnStart: Method? = null
        val imeUnlock = linkedSetOf<Method>()
        var imeRotary: Method? = null
        var imeFactory: Method? = null
        var voiceCtrl: Class<*>? = null
        var voiceF: Method? = null
        var voiceG: Method? = null
        var voiceSession: Method? = null
        var demandK: Method? = null
        var demandL: Method? = null
        var textFieldCtor: Constructor<*>? = null
        var kbdRestrictCtor: Constructor<*>? = null
        var kbdRestrictUpdate: Method? = null
        var carAppHostBlocked: Method? = null
        var searchHint: Method? = null
        var kbdCallback: Class<*>? = null
        var videoAppsSupported: Method? = null

        val seen = mutableSetOf<String>()
        var loaded = 0

        val dexFiles = collectDexFiles(ctx.classLoader, ctx.sourcePaths.ifEmpty { listOf(ctx.sourcePath) }, ctx.packageName)
        ModuleLog.gearhead(
            "GH-DRIVE-010",
            "dex sources=${dexFiles.size} (classLoader+apk multidex)",
            always = true,
        )

        for ((label, dex) in dexFiles) {
            runCatching {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val name = normalizeDexClassName(entries.nextElement())
                    if (!isObfuscatedGearheadClass(name)) continue
                    if (!seen.add(name)) continue
                    val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: continue
                    loaded++
                    if (isCoroutineLike(clazz)) continue

                    // Do not probe obfuscated enums during early hook install — loading or
                    // reflecting enum metadata can poison classes like kwv before PhenotypeContext
                    // is ready (projection crash loop). Parking enum is optional (GH warns when absent).

                    if (clazz.isInterface) {
                        if (kbdCallback == null && isKeyboardCallbackInterface(clazz)) {
                            kbdCallback = clazz
                        }
                        continue
                    }

                    for (method in clazz.declaredMethodsOrEmpty()) {
                        if (isSensorCallback(method) && !Modifier.isAbstract(method.modifiers)) {
                            sensorMethods += method
                        }
                        if (carRegionId != null &&
                            imeCache == null &&
                            isImeCacheMethod(method, carRegionId)
                        ) {
                            imeService = clazz
                            imeCache = method
                        }
                        if (imeStart == null &&
                            imeService != null &&
                            clazz == imeService &&
                            isMaybeStartExternal(method)
                        ) {
                            imeStart = method
                        }
                        if (voiceSessionConfig != null && voiceF == null) {
                            if (isVoiceControllerClass(clazz, voiceSessionConfig, null) &&
                                isVoiceTriggerF(method)
                            ) {
                                voiceCtrl = clazz
                                voiceF = method
                            }
                            if (isVoiceControllerClass(clazz, voiceSessionConfig, null) &&
                                isVoiceTriggerG(method)
                            ) {
                                voiceCtrl = clazz
                                voiceG = method
                            }
                            if (isVoiceSessionStart(method, voiceSessionConfig) &&
                                isVoiceControllerClass(clazz, voiceSessionConfig, null)
                            ) {
                                voiceCtrl = clazz
                                if (voiceSession == null || method.name == "ab") {
                                    voiceSession = method
                                }
                            }
                        }
                        if (demandK == null &&
                            isDemandOpenK(method) &&
                            looksLikeDemandController(clazz, null)
                        ) {
                            demandK = method
                        }
                        if (demandL == null &&
                            isDemandTranscriptionL(method) &&
                            looksLikeDemandController(clazz, null)
                        ) {
                            demandL = method
                        }
                        if (demandK == null &&
                            Modifier.isStatic(method.modifiers) &&
                            method.parameterCount == 0 &&
                            looksLikeDemandController(method.returnType, null)
                        ) {
                            demandK = method.returnType.declaredMethodsOrEmpty().firstOrNull { isDemandOpenK(it) }
                            demandL = method.returnType.declaredMethodsOrEmpty().firstOrNull { isDemandTranscriptionL(it) }
                        }
                        if (searchHint == null && isSearchHintBuilder(method, clazz)) {
                            searchHint = method
                        }
                        if (assistKbd == null && isAssistantKeyboardEnabled(method, clazz)) {
                            assistKbd = method
                        }
                        if (isCarUiFlagPair(clazz)) {
                            if (carUiA == null && method.name == "a" && isCarUiFlagMethod(method)) {
                                carUiA = method
                            }
                            if (carUiB == null && method.name == "b" && isCarUiFlagMethod(method)) {
                                carUiB = method
                            }
                        }
                        if (carAppBlocked == null && isCarAppKeyboardBlocked(method)) {
                            carAppBlocked = method
                            carAppConstraints = clazz
                        }
                        if (carAppHostBlocked == null && isCarAppHostKeyboardGate(method)) {
                            carAppHostBlocked = method
                        }
                        if (kbdRestrictUpdate == null && isKeyboardRestrictionUpdate(method)) {
                            kbdRestrictUpdate = method
                        }
                        if (videoAppsSupported == null && isVideoAppsSupportedMethod(method)) {
                            videoAppsSupported = method
                        }
                    }

                    for (ctor in clazz.declaredConstructorsOrEmpty()) {
                        if (textFieldCtor == null && isTextFieldCtor(ctor)) {
                            textFieldCtor = ctor
                        }
                        if (kbdRestrictCtor == null && isKeyboardRestrictionCtor(ctor, clazz)) {
                            kbdRestrictCtor = ctor
                        }
                    }

                    if (fragmentClass != null && fragmentClass.isAssignableFrom(clazz)) {
                        if (isImeFragmentBase(clazz)) {
                            imeFragBase = clazz
                            clazz.declaredMethodsOrEmpty().firstOrNull {
                                it.name == "onStart" && it.parameterCount == 0
                            }?.let { imeOnStart = it }
                        }
                    }
                }
            }.onFailure {
                ModuleLog.gearhead("GH-DRIVE-010", "dex enumerate failed $label: ${it.message}", always = true)
            }
        }

        // After IME service found, pick h()/start method on same class if missing.
        imeService?.let { svc ->
            if (imeStart == null) {
                imeStart = svc.declaredMethodsOrEmpty().firstOrNull {
                    it.parameterCount == 0 &&
                        it.returnType == Void.TYPE &&
                        !Modifier.isStatic(it.modifiers) &&
                        it.name == "h"
                }
            }
        }

        // Location manager: class with q()+s()+c() returning parking enum / booleans.
        if (parkingEnum != null) {
            for (name in seen) {
                val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: continue
                if (clazz.isInterface || Modifier.isAbstract(clazz.modifiers)) continue
                val q = clazz.declaredMethodsOrEmpty().firstOrNull {
                    it.parameterCount == 0 &&
                        it.returnType == Boolean::class.javaPrimitiveType &&
                        it.name == "q"
                }
                val s = clazz.declaredMethodsOrEmpty().firstOrNull {
                    it.parameterCount == 0 &&
                        it.returnType == Boolean::class.javaPrimitiveType &&
                        it.name == "s"
                }
                val c = clazz.declaredMethodsOrEmpty().firstOrNull {
                    it.parameterCount == 0 && it.returnType == parkingEnum && it.name == "c"
                }
                val f = clazz.declaredMethodsOrEmpty().firstOrNull {
                    it.parameterCount == 0 &&
                        it.returnType == java.lang.Float::class.java &&
                        (it.name == "f" || it.name == "d")
                }
                val r = clazz.declaredMethodsOrEmpty().firstOrNull {
                    it.parameterCount == 0 &&
                        it.returnType == Boolean::class.javaPrimitiveType &&
                        it.name == "r"
                }
                if (q != null && s != null && c != null) {
                    locationQ = q
                    locationS = s
                    locationC = c
                    locationF = f
                    locationR = r
                    break
                }
            }
        }

        imeFragBase?.let { base ->
            for (name in seen) {
                runCatching {
                    val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: return@runCatching
                    if (!base.isAssignableFrom(clazz) || Modifier.isAbstract(clazz.modifiers)) return@runCatching
                    clazz.declaredMethodsOrEmpty().firstOrNull {
                        it.name == "d" && it.parameterCount == 0 && !Modifier.isAbstract(it.modifiers)
                    }?.let { imeUnlock += it }
                    clazz.declaredMethodsOrEmpty().firstOrNull {
                        it.name == "k" &&
                            it.parameterCount == 0 &&
                            it.returnType == Boolean::class.javaPrimitiveType
                    }?.let { imeRotary = it }
                }
            }
            for (name in seen) {
                runCatching {
                    val clazz = loadObfuscatedClass(ctx.classLoader, name) ?: return@runCatching
                    clazz.declaredMethodsOrEmpty().firstOrNull {
                        it.parameterCount == 0 &&
                            it.returnType == base &&
                            !Modifier.isStatic(it.modifiers) &&
                            (it.name == "e" || Modifier.isAbstract(it.modifiers).not())
                    }?.let {
                        if (imeFactory == null || it.name == "e") imeFactory = it
                    }
                }
            }
        }

        val demandOpenCause = runCatching {
            val demand = Reflect.findClass(
                "com.google.android.gearhead.demand.DemandClientService",
                ctx.classLoader,
            )
            demand.getDeclaredMethod("b", Bundle::class.java).also { it.isAccessible = true }
        }.getOrNull()

        val scanned = DiscoveredTargets(
            sensorCallbacks = sensorMethods.toList(),
            locationKeyboardEnabled = locationQ,
            locationWheelSpeedNonZero = locationS,
            locationParkingState = locationC,
            locationSpeed = locationF,
            locationConfigAllowed = locationR,
            parkingEnumClass = parkingEnum,
            videoAppsSupportedMethod = videoAppsSupported,
            assistantKeyboardEnabled = assistKbd,
            carUiTouchscreen = carUiA,
            carUiTouchpad = carUiB,
            carAppKeyboardBlocked = carAppBlocked,
            carAppConstraintsClass = carAppConstraints,
            imeServiceClass = imeService,
            imeCacheMethod = imeCache,
            imeStartExternal = imeStart,
            imeFragmentBase = imeFragBase,
            imeOnStart = imeOnStart,
            imeUnlockMethods = imeUnlock.toList(),
            imeRotaryLockout = imeRotary,
            imeFactory = imeFactory,
            voiceController = voiceCtrl,
            voiceTriggerF = voiceF,
            voiceTriggerG = voiceG,
            voiceSessionStart = voiceSession,
            demandOpen = demandK,
            demandTranscription = demandL,
            demandOpenCause = demandOpenCause,
            textFieldCtor = textFieldCtor,
            keyboardRestrictionCtor = kbdRestrictCtor,
            keyboardRestrictionUpdate = kbdRestrictUpdate,
            carAppHostKeyboardBlocked = carAppHostBlocked,
            searchHintMethod = searchHint,
            keyboardCallbackInterface = kbdCallback,
            fromCache = false,
        )

        ModuleLog.gearhead(
            "GH-DRIVE-010",
            "shape-first dex scan done loaded=$loaded sensors=${sensorMethods.size} " +
                "ime=${imeService?.simpleName} voice=${voiceCtrl?.simpleName} " +
                "locQ=${locationQ != null} demandK=${demandK != null}",
            always = true,
        )

        return mergeStableFqcnAnchors(ctx.classLoader, carRegionId, scanned)
    }

    /**
     * Stable Google / platform FQCNs only — never obfuscated short-name seeds.
     */
    private fun mergeStableFqcnAnchors(
        classLoader: ClassLoader,
        carRegionId: Class<*>?,
        targets: DiscoveredTargets,
    ): DiscoveredTargets {
        if (targets.imeCacheMethod != null || carRegionId == null) return targets
        val touchIme = runCatching {
            Reflect.findClass(
                "com.google.android.projection.gearhead.input.TouchInputMethodService",
                classLoader,
            )
        }.getOrNull() ?: return targets

        var imeService = targets.imeServiceClass ?: touchIme
        var imeCache = targets.imeCacheMethod
        var cursor: Class<*>? = touchIme
        while (cursor != null && cursor != Any::class.java) {
            val cache = cursor.declaredMethodsOrEmpty().firstOrNull { isImeCacheMethod(it, carRegionId) }
            if (cache != null) {
                imeService = cursor
                imeCache = cache
                break
            }
            cursor = cursor.superclass
        }

        val imeStart = targets.imeStartExternal
            ?: imeService?.declaredMethodsOrEmpty()?.firstOrNull {
                it.name == "h" && it.parameterCount == 0 && it.returnType == Void.TYPE
            }

        if (imeCache == null) return targets
        ModuleLog.gearhead(
            "GH-DRIVE-010",
            "stable FQCN IME anchor ${imeService?.simpleName}.${imeCache.name}()",
            always = true,
        )
        return targets.copy(
            imeServiceClass = imeService,
            imeCacheMethod = imeCache,
            imeStartExternal = imeStart,
        )
    }

    private fun logDiscovery(t: DiscoveredTargets) {
        ModuleLog.gearhead(
            "GH-DRIVE-010",
            "discovered sensors=${t.sensorCallbacks.size} " +
                "imeService=${t.imeServiceClass?.name} " +
                "imeFrags=${t.imeUnlockMethods.size} " +
                "voice=${t.voiceController?.name} " +
                "demandOpen=${t.demandOpen?.declaringClass?.simpleName} " +
                "carAppBlocked=${t.carAppKeyboardBlocked != null} " +
                "carAppHost=${t.carAppHostKeyboardBlocked != null} " +
                "locQ=${t.locationKeyboardEnabled != null} " +
                "locC=${t.locationParkingState != null} " +
                "kbdUpdate=${t.keyboardRestrictionUpdate != null} " +
                "cache=${t.fromCache}",
            always = true,
        )
    }

    private fun looksLikeDemandController(clazz: Class<*>, demandIface: Class<*>?): Boolean {
        if (demandIface != null && demandIface.isAssignableFrom(clazz)) return true
        // qfx/qfy-shaped: Context field + k/l/j/m methods
        val names = clazz.declaredMethodsOrEmpty().map { it.name }.toSet()
        if (!("k" in names && "l" in names && "j" in names && "m" in names)) return false
        return clazz.declaredFieldsOrEmpty().any {
            Context::class.java.isAssignableFrom(it.type) && !Modifier.isStatic(it.modifiers)
        }
    }

    private fun isVoiceControllerClass(
        clazz: Class<*>,
        voiceSessionConfig: Class<*>,
        voiceIface: Class<*>?,
    ): Boolean {
        if (voiceIface != null && voiceIface.isAssignableFrom(clazz)) return true
        val hasSession = clazz.declaredMethodsOrEmpty().any { isVoiceSessionStart(it, voiceSessionConfig) }
        val hasF = clazz.declaredMethodsOrEmpty().any { isVoiceTriggerF(it) }
        return hasSession && hasF
    }

    private fun isSensorCallback(method: Method): Boolean {
        if (method.parameterCount != 4) return false
        val p = method.parameterTypes
        return p[0] == Int::class.javaPrimitiveType &&
            p[1] == Long::class.javaPrimitiveType &&
            p[2] == FloatArray::class.java &&
            p[3] == ByteArray::class.java &&
            method.returnType == Void.TYPE
    }

    private fun isParkingEnum(clazz: Class<*>): Boolean {
        if (!clazz.isEnum) return false
        if (clazz.simpleName in KNOWN_PARKING_ENUMS) return true
        // Avoid enumConstants — it runs enum static init and can poison classes like kwv
        // (PhenotypeContext not ready during early LSPosed hook install).
        val named = runCatching {
            clazz.declaredFieldsOrEmpty().any {
                it.name == "CAR_PARKED" || it.name == "GH_CAR_PARKED" || it.name == "EVENT_CAR_PARKED"
            }
        }.getOrDefault(false)
        if (named) return true
        // AA 18+: parking enum constants are R8-renamed (a/b/c). Accept small self-typed
        // static enum fields when discovered from a LocationManager-shaped host.
        return runCatching {
            val constants = clazz.declaredFieldsOrEmpty().count {
                Modifier.isStatic(it.modifiers) &&
                    it.type == clazz &&
                    !it.name.startsWith("$")
            }
            constants in 2..8
        }.getOrDefault(false)
    }

    private val KNOWN_PARKING_ENUMS = setOf("lhi", "lhb", "lht", "lys")

    private fun isParkedOnlyRestrictedGate(method: Method): Boolean {
        if (!Modifier.isStatic(method.modifiers)) return false
        if (method.parameterCount != 0) return false
        if (method.returnType != Boolean::class.javaPrimitiveType) return false
        if (method.name != "b") return false
        val clazz = method.declaringClass
        if (clazz.name.contains('$')) return false
        return clazz.declaredFieldsOrEmpty().any {
            it.type.name == "android.content.ComponentName" && !Modifier.isStatic(it.modifiers)
        }
    }

    private fun isKeyboardCallbackInterface(clazz: Class<*>): Boolean {
        if (!clazz.isInterface) return false
        val methods = clazz.declaredMethodsOrEmpty().filter { !it.isDefault }
        return methods.size == 1 &&
            methods[0].parameterCount == 1 &&
            methods[0].parameterTypes[0] == Boolean::class.javaPrimitiveType &&
            methods[0].returnType == Void.TYPE
    }

    private fun isImeCacheMethod(method: Method, carRegionId: Class<*>): Boolean {
        if (method.parameterCount != 2) return false
        return method.parameterTypes[0] == EditorInfo::class.java &&
            method.parameterTypes[1] == carRegionId &&
            method.returnType == Void.TYPE &&
            !Modifier.isStatic(method.modifiers) &&
            !Modifier.isAbstract(method.modifiers)
    }

    private fun isMaybeStartExternal(method: Method): Boolean {
        return method.parameterCount == 0 &&
            method.returnType == Void.TYPE &&
            !Modifier.isStatic(method.modifiers) &&
            method.name.length <= 2
    }

    private fun isVoiceTriggerF(method: Method): Boolean {
        return method.parameterCount == 1 &&
            method.parameterTypes[0] == Int::class.javaPrimitiveType &&
            method.returnType == Void.TYPE &&
            method.name == "F"
    }

    private fun isVoiceTriggerG(method: Method): Boolean {
        return method.parameterCount == 2 &&
            method.parameterTypes[0] == Int::class.javaPrimitiveType &&
            method.parameterTypes[1] == Bundle::class.java &&
            method.returnType == Void.TYPE &&
            method.name == "G"
    }

    private fun isVoiceSessionStart(method: Method, voiceSessionConfig: Class<*>): Boolean {
        return method.parameterCount == 1 &&
            method.parameterTypes[0] == voiceSessionConfig &&
            method.returnType == Void.TYPE &&
            !Modifier.isStatic(method.modifiers) &&
            method.name.length in 1..3
    }

    private fun isDemandOpenK(method: Method): Boolean {
        return method.parameterCount == 1 &&
            method.parameterTypes[0] == Int::class.javaPrimitiveType &&
            method.returnType == Void.TYPE &&
            method.name == "k" &&
            !Modifier.isStatic(method.modifiers) &&
            !Modifier.isAbstract(method.modifiers)
    }

    /** qfx.k() synthetic bridge — real openDemandSpace lives on n(int). */
    private fun isDemandOpenN(method: Method): Boolean {
        return method.parameterCount == 1 &&
            method.parameterTypes[0] == Int::class.javaPrimitiveType &&
            method.returnType == Void.TYPE &&
            method.name == "n" &&
            !Modifier.isStatic(method.modifiers) &&
            !Modifier.isAbstract(method.modifiers)
    }

    private fun isDemandTranscriptionL(method: Method): Boolean {
        return method.parameterCount == 1 &&
            method.parameterTypes[0] == Int::class.javaPrimitiveType &&
            method.returnType == Void.TYPE &&
            method.name == "l" &&
            !Modifier.isStatic(method.modifiers) &&
            !Modifier.isAbstract(method.modifiers)
    }

    private fun isSearchHintBuilder(method: Method, clazz: Class<*>): Boolean {
        if (method.parameterCount != 3) return false
        if (method.parameterTypes[1] != Boolean::class.javaPrimitiveType) return false
        if (Modifier.isStatic(method.modifiers)) return false
        if (method.name != "d") return false
        // Prefer classes that hold a boolean "keyboard allowed" style field.
        return clazz.declaredFieldsOrEmpty().any {
            it.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers)
        }
    }

    private fun isAssistantKeyboardEnabled(method: Method, clazz: Class<*>): Boolean {
        if (method.parameterCount != 0) return false
        if (method.returnType != Boolean::class.javaPrimitiveType) return false
        if (method.name != "a" || Modifier.isStatic(method.modifiers)) return false
        // Assistant settings managers typically expose boolean fields b/c.
        val boolFields = clazz.declaredFieldsOrEmpty().count {
            it.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers)
        }
        return boolFields >= 2
    }

    private fun isCarUiFlagMethod(method: Method): Boolean {
        return method.parameterCount == 0 &&
            method.returnType == Boolean::class.javaPrimitiveType &&
            !Modifier.isStatic(method.modifiers) &&
            method.name.length == 1
    }

    private fun isCarUiFlagPair(clazz: Class<*>): Boolean {
        val boolNoArg = clazz.declaredMethodsOrEmpty().filter {
            it.parameterCount == 0 &&
                it.returnType == Boolean::class.javaPrimitiveType &&
                !Modifier.isStatic(it.modifiers)
        }
        return boolNoArg.any { it.name == "a" } && boolNoArg.any { it.name == "b" } &&
            clazz.declaredFieldsOrEmpty().count {
                it.type == java.lang.Boolean::class.java && !Modifier.isStatic(it.modifiers)
            } >= 1
    }

    private fun isCarAppHostKeyboardGate(method: Method): Boolean {
        if (!Modifier.isStatic(method.modifiers)) return false
        if (method.parameterCount != 0) return false
        if (method.returnType != Boolean::class.javaPrimitiveType) return false
        if (method.name != "b") return false
        if (isCarAppKeyboardBlocked(method)) return false
        val clazz = method.declaringClass
        if (clazz.name.contains('$')) return false
        if (clazz.simpleName == "ahhr") return false
        return clazz.declaredMethodsOrEmpty().count {
            Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 0 &&
                it.returnType == Boolean::class.javaPrimitiveType
        } == 1
    }

    private fun isKeyboardRestrictionUpdate(method: Method): Boolean {
        if (method.parameterCount != 2) return false
        if (method.parameterTypes[1] != Boolean::class.javaPrimitiveType) return false
        if (method.returnType != Void.TYPE) return false
        if (Modifier.isStatic(method.modifiers)) return false
        return method.declaringClass.declaredFieldsOrEmpty().any {
            it.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers)
        }
    }

    private fun isCarAppKeyboardBlocked(method: Method): Boolean {
        if (!Modifier.isStatic(method.modifiers)) return false
        if (method.parameterCount != 0) return false
        if (method.returnType != Boolean::class.javaPrimitiveType) return false
        if (method.name != "b") return false
        // juv-style constraints host: instance fields include ComponentName + boolean keyboard flag.
        val clazz = method.declaringClass
        val hasComponent = clazz.declaredFieldsOrEmpty().any {
            it.type.name == "android.content.ComponentName" && !Modifier.isStatic(it.modifiers)
        }
        val hasBool = clazz.declaredFieldsOrEmpty().any {
            it.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers)
        }
        return hasComponent && hasBool
    }

    private fun isTextFieldCtor(ctor: Constructor<*>): Boolean {
        if (ctor.parameterCount < 9) return false
        val p = ctor.parameterTypes
        return p[0] == String::class.java &&
            p[2] == Boolean::class.javaPrimitiveType &&
            p[7] == Boolean::class.javaPrimitiveType &&
            p[8] == Boolean::class.javaPrimitiveType
    }

    private fun isKeyboardRestrictionCtor(ctor: Constructor<*>, clazz: Class<*>): Boolean {
        if (ctor.parameterCount != 2) return false
        if (ctor.parameterTypes[1] != Boolean::class.javaPrimitiveType) return false
        // Class should expose boolean field for isKeyboardAllowed.
        return clazz.declaredFieldsOrEmpty().any {
            it.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers)
        }
    }

    private fun isImeFragmentBase(clazz: Class<*>): Boolean {
        if (Modifier.isFinal(clazz.modifiers)) return false
        val lockField = clazz.declaredFieldsOrEmpty().firstOrNull {
            it.name == "c" && it.type == Boolean::class.javaPrimitiveType
        } ?: return false
        if (Modifier.isStatic(lockField.modifiers)) return false
        return clazz.declaredMethodsOrEmpty().any {
            it.name == "d" && it.parameterCount == 0 && Modifier.isAbstract(it.modifiers)
        }
    }

    private fun isCoroutineLike(clazz: Class<*>): Boolean {
        val name = clazz.name
        return name.contains("Continuation") ||
            name.endsWith("Kt") ||
            clazz.interfaces.any { it.name.contains("Continuation") }
    }

    private fun normalizeDexClassName(raw: String): String {
        var name = raw.trim()
        if (name.startsWith("L") && name.endsWith(";")) {
            name = name.substring(1, name.length - 1)
        }
        return name.replace('/', '.')
    }

    private fun isObfuscatedGearheadClass(binaryName: String): Boolean {
        val simple = binaryName.substringAfterLast('.').substringBefore('$')
        if (simple.length !in 2..5) return false
        if (!simple.all { it in 'a'..'z' }) return false
        if (binaryName.startsWith("defpackage.")) return true
        if (!binaryName.contains('.')) return true
        return false
    }

    private fun loadObfuscatedClass(classLoader: ClassLoader, binaryName: String): Class<*>? {
        val normalized = normalizeDexClassName(binaryName)
        val candidates = linkedSetOf(normalized)
        if (!normalized.contains('.')) candidates += "defpackage.$normalized"
        if (normalized.startsWith("defpackage.")) {
            candidates += normalized.removePrefix("defpackage.")
        }
        for (candidate in candidates) {
            // Avoid running DemandController/Voice static init during discovery — it can fail
            // early in LSPosed hook install and hide otherwise valid hook targets (qfx on 174663004).
            runCatching { return Class.forName(candidate, false, classLoader) }
            runCatching { return classLoader.loadClass(candidate) }
        }
        return null
    }

    private fun apkContainsDex(path: String): Boolean {
        if (!path.endsWith(".apk")) return true
        return runCatching {
            java.util.zip.ZipFile(path).use { zip -> zip.getEntry("classes.dex") != null }
        }.getOrDefault(true)
    }

    /** ClassLoader dexElements first (multidex); DexFile(apk) alone often misses secondary dex. */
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

        // ClassLoader often exposes only primary dex (~6803 types on Gearhead); always merge APK zip dex.
        val beforeApk = out.size
        val dexCache = resolveDexCacheDir("aa_ku_gearhead_dex", packageName)
        if (dexCache == null) {
            ModuleLog.gearhead(
                "GH-DRIVE-010",
                "WARN apk dex merge skipped — no cache dir",
                always = true,
            )
        } else {
            for (path in apkPaths) {
                if (!path.endsWith(".apk") || !apkContainsDex(path)) continue
                runCatching {
                    java.util.zip.ZipFile(path).use { zip ->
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
                    ModuleLog.gearhead(
                        "GH-DRIVE-010",
                        "apk dex extract failed ${File(path).name}: ${error.message}",
                        always = true,
                    )
                }
            }
            ModuleLog.gearhead(
                "GH-DRIVE-010",
                "apk dex merged=${out.size - beforeApk} total=${out.size}",
                always = true,
            )
        }
        return out
    }

    internal fun resolveDexCacheDir(subdir: String, packageName: String? = null): File? {
        fun cacheDirFor(ctx: Context): File? {
            val base = ctx.codeCacheDir ?: ctx.cacheDir ?: ctx.filesDir
            return File(base, subdir).apply { mkdirs() }
        }
        resolveHostContext()?.let { return cacheDirFor(it) }
        val pkg = packageName ?: return null
        resolveCacheContext(pkg)?.let { return cacheDirFor(it) }
        return null
    }

    fun resolveHostContext(): Context? {
        return runCatching {
            val at = Class.forName("android.app.ActivityThread")
            Reflect.callStaticMethod(at, "currentApplication") as? Context
        }.getOrNull()
    }

    /** Application may be null during early [onPackageReady]; package context still reaches app prefs. */
    fun resolveCacheContext(packageName: String): Context? {
        resolveHostContext()?.let { return it }
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val thread = Reflect.callStaticMethod(atClass, "currentActivityThread")
            val sysCtx = Reflect.callMethod(thread, "getSystemContext") as Context
            sysCtx.createPackageContext(packageName, Context.CONTEXT_INCLUDE_CODE)
        }.getOrNull()
    }
}
