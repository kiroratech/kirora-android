package com.kirora.androidsdk.inapp

import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import android.util.TypedValue
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.KiroraTestBase
import com.kirora.androidsdk.inapp.ui.InAppImages
import com.kirora.androidsdk.inapp.ui.InboxLook
import com.kirora.androidsdk.inapp.ui.MessageFrame
import com.kirora.androidsdk.inapp.ui.ModalContent
import com.kirora.androidsdk.inapp.ui.activeColorScheme
import com.kirora.androidsdk.inapp.ui.inAppWindow
import com.kirora.androidsdk.inapp.ui.isDark
import com.kirora.androidsdk.model.KiroraColorScheme
import com.kirora.androidsdk.model.KiroraColorScheme.DARK
import com.kirora.androidsdk.model.KiroraColorScheme.LIGHT
import com.kirora.androidsdk.model.KiroraColorScheme.SYSTEM
import com.kirora.androidsdk.model.KiroraInAppAction
import com.kirora.androidsdk.model.KiroraInboxTheme
import com.kirora.androidsdk.model.KiroraOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper

/** `colorScheme` and `setColorScheme` (sdk-interface.md, "Light and dark"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class ColorSchemeTest : KiroraTestBase() {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var activity: ComponentActivity

    @After
    fun reset() {
        scope.cancel()
        activeColorScheme.value = SYSTEM
    }

    private fun draw(content: @Composable () -> Unit) {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContentView(ComposeView(activity).apply { setContent { content() } })
        rule.waitForIdle()
    }

    private fun options(scheme: KiroraColorScheme) = KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, colorScheme = scheme)

    @Test
    fun theOptionAppliesAtStartAndSetColorSchemeReplacesItUntilTheClientEnds() {
        assertEquals(SYSTEM, KiroraOptions("kirora_pk_test").colorScheme)
        assertEquals(DARK, KiroraOptions.Builder("kirora_pk_test").colorScheme(DARK).build().withClientKey("other").colorScheme)
        val first = start(options(DARK))
        assertEquals(DARK, activeColorScheme.value)
        first.setColorScheme(LIGHT)
        assertEquals(LIGHT, activeColorScheme.value)

        val second = start(options(DARK))
        ShadowLooper.idleMainLooper()
        first.setColorScheme(LIGHT)
        assertEquals("the new client's stays", DARK, activeColorScheme.value)
        second.destroy()
        ShadowLooper.idleMainLooper()
        assertEquals(SYSTEM, activeColorScheme.value)
    }

    /** Each scheme, and each inbox `mode` over it, on a device set to [night]. */
    private fun assertDrawn(night: Boolean) {
        val drawn = HashMap<Pair<KiroraColorScheme, KiroraColorScheme?>, Boolean>()
        val modes = KiroraColorScheme.entries + null
        draw {
            for (mode in modes) {
                val look = InboxLook(null, CheckedInboxTheme(KiroraInboxTheme(mode = mode)) {})
                drawn[activeColorScheme.value to mode] = isDark(look.mode)
            }
        }
        for (scheme in KiroraColorScheme.entries) {
            activeColorScheme.value = scheme
            rule.waitForIdle()
            for (mode in modes) {
                val expected = when (mode ?: scheme) { SYSTEM -> night; LIGHT -> false; DARK -> true }
                assertEquals("$scheme, inbox mode $mode", expected, drawn[scheme to mode])
            }
        }
    }

    @Test
    fun theInboxFollowsItUnlessItsThemeHasAModeOnALightDevice() = assertDrawn(night = false)

    @Test
    @Config(qualifiers = "+night")
    fun theInboxFollowsItUnlessItsThemeHasAModeOnADarkDevice() = assertDrawn(night = true)

    /** Forced dark on a light device, the way AppCompat's `setDefaultNightMode` does it. */
    class ForcedDarkActivity : ComponentActivity() {
        override fun attachBaseContext(base: Context) {
            super.attachBaseContext(base)
            applyOverrideConfiguration(Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_YES })
        }
    }

    @Test
    fun systemFollowsAThemeTheAppForcesOnItsScreenAndInTheSdksWindow() {
        val forced = Robolectric.buildActivity(ForcedDarkActivity::class.java).setup().get()
        var onScreen: Boolean? = null
        var inWindow: Boolean? = null
        forced.setContentView(ComposeView(forced).apply { setContent { onScreen = isDark() } })
        val window = inAppWindow(forced, "test", {}, {}) { inWindow = isDark() }
        window.show()
        rule.waitForIdle()
        assertEquals(true, onScreen)
        assertEquals(true, inWindow)
        window.dismiss()
    }

    private class Hooks : DisplayHooks {
        val types = ArrayList<String>()
        override fun newReport(type: String) = JsonObject().apply { addProperty("type", type) }
        override fun report(report: JsonObject, own: Boolean) { types.add(report.get("type").asString) }
        override fun openLink(url: String) = true
        override fun track(name: String, properties: JsonObject?) = Unit
        override fun copyText(text: String) = Unit
        override fun requestReview() = Unit
        override suspend fun requestPush(marketingConsent: Boolean) = Unit
        override fun runAction(action: KiroraInAppAction) = true
        override fun fits(stepId: String) = true
        override fun elementPresent(stepId: String) = true
        override val displayedBefore = false
        override fun noteDisplayed() = Unit
        override fun kiroraNow() = System.currentTimeMillis()
        override fun announce(text: String) = Unit
        override fun gone(outcome: InAppPresenter.Shown) = Unit
    }

    private val hooks = Hooks()

    private fun message(mode: String, steps: String): MessageDisplay {
        val json = deliveryJson(mode = mode) { add("steps", JsonParser.parseString(steps)) }
        return MessageDisplay((DeliveryCheck.check(json.toString()) as Checked.Ok).delivery, hooks, scope) { android.os.SystemClock.elapsedRealtime() }
    }

    /** How many pixels of the screen are [color]. */
    private fun pixels(color: Long): Int {
        rule.waitForIdle()
        val view = activity.window.decorView
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        return IntArray(view.width * view.height).also { image.getPixels(it, 0, view.width, 0, 0, view.width, view.height) }.count { it == color.toInt() }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aMessageOnScreenRedrawsAndKeepsItsStepAndAnswers() {
        val display = message(
            "modal",
            """[ { "id": "one", "root": { "type": "button", "id": "next", "text": "Next", "actions": [ { "type": "goToStep", "stepId": "two" } ] } },
                 { "id": "two", "root": { "type": "column", "padding": 40, "children": [
                   { "type": "textField", "questionId": "name", "label": "Name" } ] } } ]"""
        )
        draw { MessageFrame(display) }
        rule.waitForIdle()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(MessageDisplay.OPENING_MS))
        rule.onNodeWithText("Next").performClick()
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).performTextInput("Ada")
        assertTrue(pixels(LIGHT_BACKGROUND) > 1_000)
        // Its text is that colour too.
        assertTrue(pixels(DARK_BACKGROUND) < 1_000)
        val before = hooks.types.toList()

        activeColorScheme.value = DARK
        assertTrue(pixels(DARK_BACKGROUND) > 1_000)
        assertEquals("two", display.step.id)
        assertEquals("Ada", display.entry("name"))
        rule.onNodeWithText("Ada").assertExists()
        assertEquals("nothing more is reported", before, hooks.types)
    }

    /** A full-screen message colours the whole window itself, behind its frame. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aFullScreenMessageRedrawsItsWholeWindow() {
        val display = message("fullscreen", """[ { "id": "one", "root": { "type": "text", "text": "Hello" } } ]""")
        draw { ModalContent(display, MutableTransitionState(true)) }
        val whole = activity.window.decorView.let { it.width * it.height }
        assertTrue(pixels(LIGHT_BACKGROUND) > whole * 0.8)
        activeColorScheme.value = DARK
        assertTrue(pixels(DARK_BACKGROUND) > whole * 0.8)
    }

    private fun AlertDialog.isLight(): Boolean =
        TypedValue().also { context.theme.resolveAttribute(android.R.attr.isLightTheme, it, true) }.data != 0

    @Test
    fun aPhoneFieldsCountryListFollowsItAndClosesWithItsMessage() {
        val display = message("modal", """[ { "id": "one", "root": { "type": "textField", "questionId": "phone", "label": "Phone",
            "inputType": "phone", "countryPicker": true, "defaultCountry": "GB",
            "countries": [ ["GB", "44"], ["NG", "234"] ] } } ]""")
        val shown = mutableStateOf(true)
        draw { if (shown.value) MessageFrame(display) }
        activeColorScheme.value = DARK
        rule.waitForIdle()
        rule.onNodeWithContentDescription(display.words.country).performClick()
        rule.waitForIdle()
        val dark = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(dark.isShowing)
        assertFalse(dark.isLight())

        activeColorScheme.value = LIGHT
        rule.waitForIdle()
        val light = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertFalse(dark.isShowing)
        assertTrue(light.isShowing && light.isLight())

        shown.value = false
        rule.waitForIdle()
        assertFalse("left behind", light.isShowing)
    }

    @Test
    fun aPictureStaysWhenTheOtherOneCantBeLoaded() {
        @Suppress("UNCHECKED_CAST")
        val cache = InAppImages::class.java.getDeclaredField("cache").apply { isAccessible = true }.get(InAppImages) as LruCache<String, Bitmap>
        val display = message("modal", """[ { "id": "one", "root": { "type": "image", "src": "https://127.0.0.1:1/light.png",
            "darkSrc": "https://127.0.0.1:1/dark.png", "width": 100, "height": 100, "alt": "A bag" } } ]""")
        activeColorScheme.value = LIGHT
        var maxPx = 0
        draw { maxPx = with(LocalDensity.current) { minOf(1000.dp.roundToPx(), 2_048) } }
        cache.put("$maxPx|https://127.0.0.1:1/light.png", Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888))
        draw { MessageFrame(display) }
        rule.onNodeWithText("A bag").assertDoesNotExist()
        activeColorScheme.value = DARK
        repeat(20) {
            Thread.sleep(50)
            ShadowLooper.idleMainLooper()
            rule.waitForIdle()
        }
        rule.onNodeWithText("A bag").assertDoesNotExist()
        assertFalse(hooks.types.toString(), "failed" in hooks.types)
    }

    private companion object {
        /** The theme's `background` in [deliveryJson]. */
        const val LIGHT_BACKGROUND = 0xFFFFFFFF
        const val DARK_BACKGROUND = 0xFF111111
    }
}
