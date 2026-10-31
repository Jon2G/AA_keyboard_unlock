package com.jon2g.aa_keyboard_unlock.prefs

import android.content.Context
import android.content.SharedPreferences
import com.jon2g.aa_keyboard_unlock.BuildConfig
import java.io.File

object ModulePrefs {
    const val PREFS_NAME = "com.jon2g.aa_keyboard_unlock_prefs"
    const val MODULE_PACKAGE = "com.jon2g.aa_keyboard_unlock"

    const val KEY_ENABLED = "enabled"
    const val KEY_MAPS_BEHAVIORAL_HOOKS = "maps_behavioral_hooks"
    const val KEY_MAPS_MIC_UNTIL = "maps_mic_until"

    const val DEFAULT_ENABLED = true
    const val DEFAULT_MAPS_BEHAVIORAL_HOOKS = true

    /** LSPosed allows world-readable prefs when [xposedsharedprefs] manifest meta-data is set. */
    private const val MODE_WORLD_READABLE = 0x00000001

    @Volatile
    var lastPrefSource: String = "unset"
        private set

    /** Baked in at compile time — install the logging APK to capture MAPS-DRIVE traces. */
    fun isDebug(): Boolean = BuildConfig.MODULE_DEBUG

    fun isEnabled(): Boolean {
        readViaXSharedPreferences(KEY_ENABLED, DEFAULT_ENABLED)?.let {
            lastPrefSource = "xsp"
            return it
        }
        readViaPackageContext(KEY_ENABLED, DEFAULT_ENABLED)?.let {
            lastPrefSource = "pkgctx"
            return it
        }
        readViaProvider(KEY_ENABLED, DEFAULT_ENABLED)?.let {
            lastPrefSource = "provider"
            return it
        }
        readViaLabMirror(KEY_ENABLED)?.let {
            lastPrefSource = "labmirror"
            return it
        }
        lastPrefSource = "default"
        return DEFAULT_ENABLED
    }

    fun isMapsBehavioralHooksEnabled(): Boolean {
        readViaXSharedPreferences(KEY_MAPS_BEHAVIORAL_HOOKS, DEFAULT_MAPS_BEHAVIORAL_HOOKS)?.let {
            lastPrefSource = "xsp"
            return it
        }
        readViaPackageContext(KEY_MAPS_BEHAVIORAL_HOOKS, DEFAULT_MAPS_BEHAVIORAL_HOOKS)?.let {
            lastPrefSource = "pkgctx"
            return it
        }
        readViaProvider(KEY_MAPS_BEHAVIORAL_HOOKS, DEFAULT_MAPS_BEHAVIORAL_HOOKS)?.let {
            lastPrefSource = "provider"
            return it
        }
        // Rooted-lab mirror (set-module-prefs.sh syncs here) — survives SELinux on app prefs.
        readViaLabMirror(KEY_MAPS_BEHAVIORAL_HOOKS)?.let {
            lastPrefSource = "labmirror"
            return it
        }
        lastPrefSource = "default"
        return DEFAULT_MAPS_BEHAVIORAL_HOOKS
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
            // Do not require File.canRead() — SELinux may deny the check while getBoolean works
            // under LSPosed xposedsharedprefs, and early hooks may race the file.
            clazz.getMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
                .invoke(pref, key, default) as Boolean
        }.getOrNull()
    }

    private fun readViaPackageContext(key: String, default: Boolean): Boolean? {
        val caller = hookContext() ?: return null
        return runCatching {
            val moduleCtx = caller.createPackageContext(MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY)
            appPrefs(moduleCtx).getBoolean(key, default)
        }.getOrNull()
    }

    private fun readViaProvider(key: String, default: Boolean): Boolean? {
        val caller = hookContext() ?: return null
        val uri = when (key) {
            KEY_ENABLED -> ModulePrefsProvider.URI_ENABLED
            KEY_MAPS_BEHAVIORAL_HOOKS -> ModulePrefsProvider.URI_MAPS_BEHAVIORAL_HOOKS
            else -> return null
        }
        return runCatching {
            ModulePrefsProvider.readBoolean(caller, uri, default)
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

    private fun writeBooleanPref(context: Context, key: String, enabled: Boolean, uri: android.net.Uri) {
        appPrefs(context).edit().putBoolean(key, enabled).apply()
        sharedWritablePrefs(context).edit().putBoolean(key, enabled).apply()
        notifyPrefChange(context, uri)
    }

    private fun notifyPrefChange(context: Context, uri: android.net.Uri) {
        context.contentResolver.notifyChange(uri, null)
    }
}
