package com.kirora.androidsdk.inapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Which languages the inbox's own words are looked for in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class AppLanguagesTest {

    @Test
    fun anAppThatDeclaresNoneIsInEnglish() {
        assertEquals(emptyList<String>(), inboxLanguages(listOf("fr-FR", "de"), emptyList()))
    }

    @Test
    fun onlyTheLanguageTheAppSetsIsUsed() {
        assertEquals(listOf("pt-BR"), inboxLanguages(RuntimeEnvironment.getApplication(), "pt-BR"))
    }

    @Test
    fun onlyALanguageTagIsValid() {
        for (tag in listOf("fr", "pt-BR", "zh-Hant-TW", "es-419")) assertEquals(tag, tag.validLanguageTagOrNull())
        assertEquals("he", "iw".validLanguageTagOrNull())
        assertEquals("id-ID", "in-ID".validLanguageTagOrNull())
        for (text in listOf("", " fr", "pt_BR", "French (France)", "fr-", "f", "en-a", "x-private")) assertNull(text, text.validLanguageTagOrNull())
    }

    @Test
    fun onlyLanguagesTheAppDeclaresAreUsedInTheUsersOrder() {
        assertEquals(listOf("de", "en-US"), inboxLanguages(listOf("fr-FR", "de-AT", "en-GB"), listOf("en-US", "de")))
        assertEquals("the same region first", listOf("pt-PT"), inboxLanguages(listOf("pt-PT"), listOf("pt-BR", "pt-PT")))
        assertEquals("no repeats", listOf("en"), inboxLanguages(listOf("en-GB", "en-US"), listOf("en", "de")))
    }

    @Test
    fun aLanguageInAnotherScriptIsNotAMatch() {
        assertEquals(listOf("zh-Hant"), inboxLanguages(listOf("zh-TW"), listOf("zh-CN", "zh-Hant")))
        assertEquals(emptyList<String>(), inboxLanguages(listOf("zh-TW"), listOf("zh-CN", "en")))
    }

    @Test
    fun withNoMatchTheAppsOnlyLanguageIsUsedOrEnglish() {
        assertEquals(listOf("fr"), inboxLanguages(listOf("ja-JP"), listOf("fr")))
        assertEquals("none, so English", emptyList<String>(), inboxLanguages(listOf("ja-JP"), listOf("de", "fr")))
    }

    @Test
    @Config(sdk = [31, 34])
    fun anAppWithNoDeclarationDeclaresNone() {
        assertEquals(emptyList<String>(), declaredAppLanguages(RuntimeEnvironment.getApplication()))
    }
}
