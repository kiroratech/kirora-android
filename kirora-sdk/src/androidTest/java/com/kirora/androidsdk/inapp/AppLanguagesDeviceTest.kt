package com.kirora.androidsdk.inapp

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Reading the languages an installed app declares, which this test app does in its manifest. */
@RunWith(AndroidJUnit4::class)
internal class AppLanguagesDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun theDeclaredLanguagesAreRead() {
        assertEquals(setOf("en-US", "de", "pt-BR"), declaredAppLanguages(context).toSet())
    }

    /** What Android 7 to 12 use; it works on every version. */
    @Test
    fun theDeclaredLanguagesAreReadFromTheManifest() {
        assertEquals(listOf("en-US", "de", "pt-BR"), languagesInManifest(context))
    }
}
