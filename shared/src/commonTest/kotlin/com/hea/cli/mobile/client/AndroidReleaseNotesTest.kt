package com.hea.cli.mobile.client

import com.hea.cli.mobile.app.AppLanguages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AndroidReleaseNotesTest {
    private val notes = "English\nFixes LAN sync.\nKeeps photos.\n\n简体中文\n修复同步。\n\n繁體中文\n修正同步。"

    @Test fun selectAgainWithTheSameSignedTextAfterLanguageSwitch() {
        assertEquals("修复同步。", androidReleaseNotes(notes, "zh-Hans-SG"))
        assertEquals("Fixes LAN sync.\nKeeps photos.", androidReleaseNotes(notes, "en_GB"))
        assertEquals("修正同步。", androidReleaseNotes(notes, "zh-HK"))
        assertEquals("修复同步。", androidReleaseNotes(notes, "zh_CN"))
    }

    @Test fun useEnglishForMissingOrUnsupportedLanguages() {
        for (locale in listOf("pt-BR", "de", "xx", "")) {
            assertEquals("Fixes LAN sync.\nKeeps photos.", androidReleaseNotes(notes, locale))
        }
        assertEquals("Fixes sync.", androidReleaseNotes("English\nFixes sync.", "zh-CN"))
    }

    @Test fun oldUntaggedChineseWithEnglishProductNamesNeverAppearsInEnglish() {
        val old = "修复局域网同步问题。保留 NAS 上的文件。"
        assertNull(androidReleaseNotes(old, "en-US"))
        assertNull(androidReleaseNotes(old, "de-DE"))
        assertEquals(old, androidReleaseNotes(old, "zh-CN"))
        assertNull(androidReleaseNotes("Fixes LAN sync.", "zh-CN"))
        assertEquals("Fixes LAN sync.", androidReleaseNotes("Fixes LAN sync.", "en-US"))
    }

    @Test fun everyPublishedHeadingUsesTheAppCatalog() {
        val full = AppLanguages.options.sortedBy { it.resourceId != "en" }
            .joinToString("\n\n") { it.nativeName + "\nBody " + it.resourceId }
        for (language in AppLanguages.options) {
            assertEquals("Body " + language.resourceId, androidReleaseNotes(full, language.tag))
        }
    }

    @Test fun doNotShowRawMalformedOrAmbiguousSections() {
        for (bad in listOf("", "English", "English\nNAS 修复", "English\nFix\n简体中文\n同步",
            notes + "\n\nEnglish\nAgain", "English\nFix\n\nUnknown\nText",
            "简体中文\n修复\n\nEnglish\nFix", "English\r\nFix", notes + "\n\nDeutsch\n  ")) {
            assertNull(androidReleaseNotes(bad, "en"))
        }
    }

    @Test fun sameUtf16LimitAsTheSignedManifest() {
        val body = "Fix" + "🙂".repeat(4994) + "."
        val exact = "English\n" + body
        assertEquals(10000, exact.length)
        assertEquals(body, androidReleaseNotes(exact, "en"))
        assertNull(androidReleaseNotes(exact + "x", "en"))
    }
}
