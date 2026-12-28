package com.jon2g.aa_keyboard_unlock.prefs

import android.content.Context
import android.content.SharedPreferences
import com.jon2g.aa_keyboard_unlock.BuildConfig
import com.jon2g.aa_keyboard_unlock.LauncherIconVisibility
import java.io.File

object ModulePrefs {
    const val PREFS_NAME = "com.jon2g.aa_keyboard_unlock_prefs"
    const val MODULE_PACKAGE = "com.jon2g.aa_keyboard_unlock"

    const val KEY_ENABLED = "enabled"
    const val KEY_MAPS_BEHAVIORAL_HOOKS = "maps_behavioral_hooks"
    const val KEY_UNLOCK_LAUNCHER_PARKED_APPS = "unlock_launcher_parked_apps"
    const val KEY_UNLOCK_VIDEO_PARKED_ONLY = "unlock_video_parked_only"
    const val KEY_SENSOR_DIAGNOSTIC = "sensor_diagnostic"
    const val KEY_HIDE_LAUNCHER_ICON = "hide_launcher_icon"
    const val KEY_MAPS_MIC_UNTIL = "maps_mic_until"

    const val DEFAULT_ENABLED = true
    const val DEFAULT_MAPS_BEHAVIORAL_HOOKS = true
    const val DEFAULT_UNLOCK_LAUNCHER_PARKED_APPS = true
    const val DEFAULT_UNLOCK_VIDEO_PARKED_ONLY = true
    const val DEFAULT_SENSOR_DIAGNOSTIC = false
    const val DEFAULT_HIDE_LAUNCHER_ICON = false

    /** LSPosed allows world-readable prefs when [xposedsharedprefs] manifest meta-data is set. */
    private const val MODE_WORLD_READABLE = 0x00000001

    @Volatile
    var lastPrefSource: String = "unset"
        private set

    /** Baked in at compile time — install the logging APK to capture MAPS-DRIVE traces. */
    fun isDebug(): Boolean = BuildConfig.MODULE_DEBUG

    fun isEnabled(): Boolean = readBooleanPref(KEY_ENABLED, DEFAULT_ENABLED)

    fun isMapsBehavioralHooksEnabled(): Boolean =
        readBooleanPref(KEY_MAPS_BEHAVIORAL_HOOKS, DEFAULT_MAPS_BEHAVIORAL_HOOKS)

    /** Launcher customization + parked-only apps (#3: Customize, GameSnacks, Candy Crush). */
    fun isUnlockLauncherParkedAppsEnabled(): Boolean =
        readBooleanPref(KEY_UNLOCK_LAUNCHER_PARKED_APPS, DEFAULT_UNLOCK_LAUNCHER_PARKED_APPS)

    /** Parked-only video (#2: YouTube). Passenger/parked use only. */
    fun isUnlockVideoParkedOnlyEnabled(): Boolean =
        readBooleanPref(KEY_UNLOCK_VIDEO_PARKED_ONLY, DEFAULT_UNLOCK_VIDEO_PARKED_ONLY)

    /** Shared parked-composite normalizer is active whenever master + (#3 or #2) are on. */
    fun isAnyParkedCompositeEnabled(): Boolean =
        isEnabled() && (isUnlockLauncherParkedAppsEnabled() || isUnlockVideoParkedOnlyEnabled())

    /** Log-only sensor ingress diagnostic (Phase 1 / #4). Always false on release builds. */
    fun isSensorDiagnosticEnabled(): Boolean {
        if (!BuildConfig.MODULE_DEBUG) return false
        return readBooleanPref(KEY_SENSOR_DIAGNOSTIC, DEFAULT_SENSOR_DIAGNOSTIC)
    }

    private fun readBooleanPref(key: String, default: Boolean): Boolean {
        readViaXSharedPreferences(key, default)?.let {
            lastPrefSource = "xsp"
            return it
        }
        readViaPackageContext(key, default)?.let {
            lastPrefSource = "pkgctx"
            return it
        }
        readViaProvider(key, default)?.let {
            lastPrefSource = "provider"
            return it
        }
        // Rooted-lab mirror (set-module-prefs.sh syncs here) — survives SELinux on app prefs.
        readViaLabMirror(key)?.let {
            lastPrefSource = "labmirror"
            return it
        }
        lastPrefSource = "default"
        return default
    }

    /** World-readable prefs mirror for adb/lab when XSP/provider fail under SELinux. */
    private const val LAB_MIRROR_PATH =
        "/data/local/tmp/com.jon2g.aa_keyboard_unlock_prefs.xml"

    private fun readViaLabMirror(key: String): Boolean? {
        return runCatching {
            val text = File(LAB_MIRROR_PATH).takeIf { it.canRead() }?.readText() ?: return null
            val regex = Regex("""<boolean name="$key" value="(true|false)"\s*/>""")
            val match = regex.find(text) ?: return null
            match.groupValues[1] == "true"
        }.getOrNull()
    }

    private fun readViaXSharedPreferences(key: String, default: Boolean): Boolean? {
        return runCatching {
            val clazz = Class.forName("de.robv.android.xposed.XSharedPreferences")
            val pref = clazz.getConstructor(String::class.java, String::class.java)
                .newInstance(MODULE_PACKAGE, PREFS_NAME)
            runCatching { clazz.getMethod("makeWorldReadable").invoke(pref) }
            clazz.getMethod("reload").invoke(pref)
            // When SELinux blocks direct file reads (Android 17 / Vector), getBoolean silently
            // returns `default` instead of throwing. Require `contains(key)` so unreadable XSP
            // falls through to ContentProvider / labmirror instead of pinning defaults.
            val hasKey = clazz.getMethod("contains", String::class.java).invoke(pref, key) as? Boolean
            if (hasKey != true) return null
            clazz.getMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
                .invoke(pref, key, default) as Boolean
        }.getOrNull()
    }

    private fun readViaPackageContext(key: String, default: Boolean): Boolean? {
        val caller = hookContext() ?: return null
        return runCatching {
            val moduleCtx = caller.createPackageContext(MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY)
            val prefs = appPrefs(moduleCtx)
            if (!prefs.contains(key)) return null
            prefs.getBoolean(key, default)
        }.getOrNull()
    }

    private fun readViaProvider(key: String, default: Boolean): Boolean? {
        val caller = hookContext() ?: return null
        val uri = when (key) {
            KEY_ENABLED -> ModulePrefsProvider.URI_ENABLED
            KEY_MAPS_BEHAVIORAL_HOOKS -> ModulePrefsProvider.URI_MAPS_BEHAVIORAL_HOOKS
            KEY_UNLOCK_LAUNCHER_PARKED_APPS -> ModulePrefsProvider.URI_UNLOCK_LAUNCHER_PARKED_APPS
            KEY_UNLOCK_VIDEO_PARKED_ONLY -> ModulePrefsProvider.URI_UNLOCK_VIDEO_PARKED_ONLY
            KEY_SENSOR_DIAGNOSTIC -> ModulePrefsProvider.URI_SENSOR_DIAGNOSTIC
            else -> return null
        }
        return runCatching {
            ModulePrefsProvider.readBooleanOrNull(caller, uri)
        }.getOrNull()
    }

    private fun hookContext(): Context? {
        return runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            val currentApplication = activityThread.getMethod("currentApplication")
            (currentApplication.invoke(null) as? Context)?.let { return it }
            // Early zygote/hook install: Application may be null — fall back to system context.
            val thread = activityThread.getMethod("currentActivityThread").invoke(null) ?: return null
            val sysCtx = activityThread.getMethod("getSystemContext").invoke(thread) as? Context
                ?: return null
            sysCtx.createPackageContext(MODULE_PACKAGE, Context.CONTEXT_INCLUDE_CODE)
        }.getOrNull()
    }

    fun appPrefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun sharedWritablePrefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, MODE_WORLD_READABLE)

    fun setEnabled(context: Context, enabled: Boolean) {
        writeBooleanPref(context, KEY_ENABLED, enabled, ModulePrefsProvider.URI_ENABLED)
    }

    fun setMapsBehavioralHooksEnabled(context: Context, enabled: Boolean) {
        writeBooleanPref(
            context,
            KEY_MAPS_BEHAVIORAL_HOOKS,
            enabled,
            ModulePrefsProvider.URI_MAPS_BEHAVIORAL_HOOKS,
        )
    }

    fun setUnlockLauncherParkedAppsEnabled(context: Context, enabled: Boolean) {
        writeBooleanPref(
            context,
            KEY_UNLOCK_LAUNCHER_PARKED_APPS,
            enabled,
            ModulePrefsProvider.URI_UNLOCK_LAUNCHER_PARKED_APPS,
        )
    }

    fun setUnlockVideoParkedOnlyEnabled(context: Context, enabled: Boolean) {
        writeBooleanPref(
            context,
            KEY_UNLOCK_VIDEO_PARKED_ONLY,
            enabled,
            ModulePrefsProvider.URI_UNLOCK_VIDEO_PARKED_ONLY,
        )
    }

    fun setSensorDiagnosticEnabled(context: Context, enabled: Boolean) {
        writeBooleanPref(
            context,
            KEY_SENSOR_DIAGNOSTIC,
            enabled,
            ModulePrefsProvider.URI_SENSOR_DIAGNOSTIC,
        )
    }

    fun isHideLauncherIconEnabled(context: Context): Boolean =
        appPrefs(context).getBoolean(KEY_HIDE_LAUNCHER_ICON, DEFAULT_HIDE_LAUNCHER_ICON)

    fun setHideLauncherIconEnabled(context: Context, hide: Boolean) {
        writeHideLauncherIconPref(context, hide)
        LauncherIconVisibility.apply(context, hide)
    }

    fun writeHideLauncherIconPref(context: Context, hide: Boolean) {
        appPrefs(context).edit().putBoolean(KEY_HIDE_LAUNCHER_ICON, hide).apply()
        sharedWritablePrefs(context).edit().putBoolean(KEY_HIDE_LAUNCHER_ICON, hide).apply()
    }

    /** Disable the launcher alias once settings are reachable via a non-launcher component. */
    fun applySavedLauncherIconVisibility(context: Context) {
        if (isHideLauncherIconEnabled(context)) {
            LauncherIconVisibility.apply(context, hideLauncherIcon = true)
        }
    }

    private fun writeBooleanPref(context: Context, key: String, enabled: Boolean, uri: android.net.Uri) {
        appPrefs(context).edit().putBoolean(key, enabled).apply()
        sharedWritablePrefs(context).edit().putBoolean(key, enabled).apply()
        notifyPrefChange(context, uri)
    }

    private fun notifyPrefChange(context: Context, uri: android.net.Uri) {
        context.contentResolver.notifyChange(uri, null)
    }
}
