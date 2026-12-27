package com.kirora.androidsdk.inapp

import android.os.SystemClock
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kirora.androidsdk.inapp.ui.BarIconsOver
import com.kirora.androidsdk.inapp.ui.activeColorScheme
import com.kirora.androidsdk.inapp.ui.inAppWindow
import com.kirora.androidsdk.inapp.ui.isDark
import com.kirora.androidsdk.model.KiroraColorScheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** `setColorScheme` while a message is open, in the SDK's window and in the app's own screen. */
@RunWith(AndroidJUnit4::class)
internal class ColorSchemeDeviceTest {
    @Volatile private var onScreen: Boolean? = null
    @Volatile private var inWindow: Boolean? = null

    @After
    fun tearDown() {
        activeColorScheme.value = KiroraColorScheme.SYSTEM
    }

    /** Waits up to 5 seconds for both to be drawn as [dark]. */
    private fun assertBoth(dark: Boolean) {
        val until = SystemClock.elapsedRealtime() + 5_000
        while ((onScreen != dark || inWindow != dark) && SystemClock.elapsedRealtime() < until) Thread.sleep(50)
        assertEquals("in the app's screen", dark, onScreen)
        assertEquals("in the SDK's window", dark, inWindow)
    }

    @Test
    fun whatIsOpenRedrawsWhenItChanges() {
        activeColorScheme.value = KiroraColorScheme.LIGHT
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply { setContent { onScreen = isDark() } })
                inAppWindow(activity, "test", {}, {}) { inWindow = isDark() }.show()
            }
            assertBoth(dark = false)
            // From another thread too, as a bridge may call it.
            activeColorScheme.value = KiroraColorScheme.DARK
            assertBoth(dark = true)
            scenario.onActivity { activeColorScheme.value = KiroraColorScheme.LIGHT }
            assertBoth(dark = false)
        }
    }

    /** The app switches its own theme, and so its bars, while a message with a faint overlay is open. */
    @Test
    fun theBarIconsFollowTheAppsScreen() {
        activeColorScheme.value = KiroraColorScheme.LIGHT
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var window: Window
            fun assertDarkIcons(wanted: Boolean) {
                var dark: Boolean? = null
                val until = SystemClock.elapsedRealtime() + 5_000
                while (dark != wanted && SystemClock.elapsedRealtime() < until) {
                    Thread.sleep(50)
                    scenario.onActivity { dark = bars(window).isAppearanceLightStatusBars }
                }
                assertEquals(wanted, dark)
            }
            scenario.onActivity { activity ->
                bars(activity.window).isAppearanceLightStatusBars = true
                val dialog = inAppWindow(activity, "test", {}, {}) { BarIconsOver(Color(0x26000000)) }
                dialog.show()
                window = dialog.window!!
            }
            assertDarkIcons(true)
            scenario.onActivity { activity ->
                activeColorScheme.value = KiroraColorScheme.DARK
                bars(activity.window).isAppearanceLightStatusBars = false
            }
            assertDarkIcons(false)
        }
    }

    private fun bars(window: Window) = WindowCompat.getInsetsController(window, window.decorView)
}
