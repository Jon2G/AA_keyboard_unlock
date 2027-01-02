package com.jon2g.aa_keyboard_unlock.hooks

import java.io.File
import java.util.zip.ZipFile

/**
 * Finds short R8 class names stored near marker strings in an APK's dex files.
 *
 * Discovery looks up dozens of markers, so the dex files are read once, on the first lookup, and
 * kept as Latin-1 text for the life of this object. Drop it when discovery ends: on Gearhead 18.3
 * that text is about 27 MB.
 */
internal class DexAnchorIndex(val apkPath: String) {
    private val dexTexts: List<String> by lazy(LazyThreadSafetyMode.NONE) { readDexTexts() }
    private val lookups = HashMap<Pair<List<String>, Int>, List<String>>()

    /** Class names within [windowBytes] of any of [needles], in dex order. */
    fun classNamesNear(needles: List<String>, windowBytes: Int): List<String> =
        lookups.getOrPut(needles to windowBytes) {
            val names = linkedSetOf<String>()
            for (text in dexTexts) {
                for (needle in needles) {
                    var idx = text.indexOf(needle)
                    while (idx >= 0) {
                        val start = (idx - windowBytes).coerceAtLeast(0)
                        val end = (idx + needle.length + windowBytes).coerceAtMost(text.length)
                        collectClassNames(text, start, end, names)
                        idx = text.indexOf(needle, idx + needle.length)
                    }
                }
            }
            names.toList()
        }

    /**
     * Collects `xx` to `xxxxx` from `Lxx;` and `Ldefpackage/xx;` descriptors. Written by hand
     * because `Regex.findAll` starts a new matcher over the whole input for each match, which
     * took about a second per wide lookup on a phone.
     */
    private fun collectClassNames(text: String, start: Int, end: Int, into: MutableSet<String>) {
        var at = text.indexOf('L', start)
        while (at in start until end) {
            var from = at + 1
            if (text.startsWith(DEFAULT_PACKAGE, from)) from += DEFAULT_PACKAGE.length
            var to = from
            while (to < end && to - from <= MAX_NAME && text[to] in 'a'..'z') to++
            if (to < end && text[to] == ';' && to - from in MIN_NAME..MAX_NAME) {
                into.add(text.substring(from, to))
            }
            at = text.indexOf('L', at + 1)
        }
    }

    private fun readDexTexts(): List<String> =
        ZipFile(File(apkPath)).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.matches(DEX_ENTRY) }
                .map { entry -> zip.getInputStream(entry).use { it.readBytes() } }
                .map { it.toString(Charsets.ISO_8859_1) }
                .toList()
        }

    private companion object {
        val DEX_ENTRY = Regex("""classes\d*\.dex""")
        const val DEFAULT_PACKAGE = "defpackage/"
        const val MIN_NAME = 2
        const val MAX_NAME = 5
    }
}
