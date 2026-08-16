package com.jon2g.aa_keyboard_unlock.hooks

import com.jon2g.aa_keyboard_unlock.xposed.HookContext
import dalvik.system.DexClassLoader
import io.github.libxposed.api.XposedInterface
import java.io.File
import java.lang.reflect.Proxy

/**
 * Offline Maps dex discovery for regression fixtures (no LSPosed / no live Maps process).
 */
object OfflineMapsDiscovery {
    private const val MAPS_PACKAGE = "com.google.android.apps.maps"

    private val offlineXposed: XposedInterface by lazy {
        Proxy.newProxyInstance(
            XposedInterface::class.java.classLoader,
            arrayOf(XposedInterface::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                Boolean::class.javaPrimitiveType, Boolean::class.javaObjectType -> false
                Int::class.javaPrimitiveType, Int::class.javaObjectType -> 0
                else -> null
            }
        } as XposedInterface
    }

    fun discoverFromApk(apkFile: File, cacheDir: File): MapsSignatureDiscovery.DiscoveredTargets {
        require(apkFile.isFile) { "APK not found: ${apkFile.absolutePath}" }
        cacheDir.mkdirs()
        val classLoader = DexClassLoader(
            apkFile.absolutePath,
            cacheDir.absolutePath,
            null,
            javaClass.classLoader,
        )
        val ctx = HookContext(
            xposed = offlineXposed,
            classLoader = classLoader,
            packageName = MAPS_PACKAGE,
            processName = MAPS_PACKAGE,
            sourcePath = apkFile.absolutePath,
            sourcePaths = listOf(apkFile.absolutePath),
        )
        return MapsSignatureDiscovery.discoverForOfflineTest(ctx)
    }

    fun assertPrimaryTargets(
        targets: MapsSignatureDiscovery.DiscoveredTargets,
        versionCode: Long,
    ) {
        val errors = mutableListOf<String>()
        if (targets.isEffectivelyEmpty()) {
            errors += "effectively empty targets"
        }
        if (targets.searchHeaderTaps.isEmpty()) {
            errors += "no search header taps"
        }
        if (targets.rekBindings.isEmpty()) {
            errors += "no rek bindings"
        }
        if (targets.carParamsPatches.isEmpty()) {
            errors += "no car params patches"
        }
        if (targets.carImeBindings.isEmpty()) {
            errors += "no car IME bindings"
        }
        if (targets.stats.dexEntries <= 1 && targets.stats.pathsScanned > 0) {
            errors += "dexEntries=${targets.stats.dexEntries} (expected multidex merge)"
        }
        if (errors.isNotEmpty()) {
            throw AssertionError(
                "Maps discovery failed for versionCode=$versionCode: ${errors.joinToString(", ")}",
            )
        }
    }
}
