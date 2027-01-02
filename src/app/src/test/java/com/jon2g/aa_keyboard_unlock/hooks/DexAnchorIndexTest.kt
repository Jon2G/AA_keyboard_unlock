package com.jon2g.aa_keyboard_unlock.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DexAnchorIndexTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun apk(vararg entries: Pair<String, String>): File =
        tmp.newFile("base.apk").also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, text) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.toByteArray(Charsets.ISO_8859_1))
                    zip.closeEntry()
                }
            }
        }

    @Test
    fun findsShortClassNamesOnBothSidesOfTheMarker() {
        val index = DexAnchorIndex(
            apk("classes.dex" to "Labc; GH.Tag Ldefpackage/xyz; Lcom/example/Foo; Ltoolong;").path,
        )
        assertEquals(listOf("abc", "xyz"), index.classNamesNear(listOf("GH.Tag"), 4096))
    }

    @Test
    fun matchesTheDescriptorPattern() {
        val text = "GH.Tag La; Lab; Labcde; Labcdef; Lab Lab1; LLcd; Ldefpackage/a; " +
            "Ldefpackage/ef; Lx/gh; LAb; Ldefpackage; Lij;Lkl;Lmn"
        val pattern = Regex("""L(?:defpackage/)?([a-z]{2,5});""")
        val expected = pattern.findAll(text).map { it.groupValues[1] }.distinct().toList()
        val index = DexAnchorIndex(apk("classes.dex" to text).path)
        assertEquals(listOf("ab", "abcde", "cd", "ef", "ij", "kl"), expected)
        assertEquals(expected, index.classNamesNear(listOf("GH.Tag"), 4096))
    }

    @Test
    fun ignoresClassNamesOutsideTheWindow() {
        val index = DexAnchorIndex(
            apk("classes.dex" to "Lfar;" + " ".repeat(100) + "Lnear; GH.Tag").path,
        )
        assertEquals(listOf("near"), index.classNamesNear(listOf("GH.Tag"), 20))
        assertEquals(listOf("far", "near"), index.classNamesNear(listOf("GH.Tag"), 200))
    }

    @Test
    fun readsEveryDexFileAndNothingElse() {
        val index = DexAnchorIndex(
            apk(
                "classes.dex" to "GH.Tag Laaa;",
                "classes2.dex" to "GH.Tag Lbbb; GH.Tag Laaa;",
                "assets/classes3.dex" to "GH.Tag Lccc;",
                "resources.arsc" to "GH.Tag Lddd;",
            ).path,
        )
        assertEquals(listOf("aaa", "bbb"), index.classNamesNear(listOf("GH.Tag"), 64))
        assertTrue(index.classNamesNear(listOf("GH.Missing"), 64).isEmpty())
    }

    @Test
    fun readsTheApkOnlyOnce() {
        val file = apk("classes.dex" to "GH.First Laaa;" + " ".repeat(100) + "GH.Second Lbbb;")
        val index = DexAnchorIndex(file.path)
        assertEquals(listOf("aaa"), index.classNamesNear(listOf("GH.First"), 16))
        assertTrue(file.delete())
        assertEquals(listOf("bbb"), index.classNamesNear(listOf("GH.Second"), 16))
    }
}
