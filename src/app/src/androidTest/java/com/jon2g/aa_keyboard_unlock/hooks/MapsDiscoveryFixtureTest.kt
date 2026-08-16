package com.jon2g.aa_keyboard_unlock.hooks

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jon2g.aa_keyboard_unlock.hooks.OfflineMapsDiscovery.assertPrimaryTargets
import com.jon2g.aa_keyboard_unlock.hooks.OfflineMapsDiscovery.discoverFromApk
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MapsDiscoveryFixtureTest {

    @Test
    fun archivedMapsApksDiscoverPrimaryTargets() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val apkDirPath = args.getString("aaKuApkDir").orEmpty().ifBlank {
            System.getenv("AA_KU_APK_DIR").orEmpty()
        }
        assumeTrue("Set AA_KU_APK_DIR or instrumentation arg aaKuApkDir", apkDirPath.isNotBlank())

        val apkDir = File(apkDirPath)
        val manifest = File(apkDir, "maps-manifest.json")
        assumeTrue("Missing maps-manifest.json at $manifest", manifest.isFile)

        val entries = JSONObject(manifest.readText()).getJSONArray("entries")
        assumeTrue("No manifest entries", entries.length() > 0)

        val cacheDir = File(context.codeCacheDir, "aa_ku_offline_discovery").apply { mkdirs() }
        val failures = mutableListOf<String>()

        for (i in 0 until entries.length()) {
            val entry = entries.getJSONObject(i)
            if (entry.optString("package") != "com.google.android.apps.maps") continue
            val fileName = entry.getString("file")
            val versionCode = entry.getLong("versionCode")
            val apkFile = File(apkDir, fileName)
            if (!apkFile.isFile) {
                failures += "$fileName missing for versionCode=$versionCode"
                continue
            }
            try {
                val targets = discoverFromApk(apkFile, cacheDir)
                assertPrimaryTargets(targets, versionCode)
            } catch (error: Throwable) {
                failures += "versionCode=$versionCode ($fileName): ${error.message}"
            }
        }

        if (failures.isNotEmpty()) {
            throw AssertionError("Maps dex gate failures:\n${failures.joinToString("\n")}")
        }
    }
}
