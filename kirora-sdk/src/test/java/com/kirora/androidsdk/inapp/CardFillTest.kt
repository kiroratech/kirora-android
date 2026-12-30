package com.kirora.androidsdk.inapp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.MessageFrame
import com.kirora.androidsdk.inapp.ui.ModalContent
import com.kirora.androidsdk.inapp.ui.TooltipContent
import com.kirora.androidsdk.inapp.ui.arrowCenter
import com.kirora.androidsdk.inapp.ui.inAppWindow
import com.kirora.androidsdk.model.KiroraInAppAction
import java.util.concurrent.TimeUnit
import kotlin.math.abs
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** A message's own colour or gradient fills its whole card, on every kind of message. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class CardFillTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var activity: ComponentActivity? = null

    @After
    fun tearDown() {
        scope.cancel()
        activity?.setContentView(View(activity))
    }

    private object Hooks : DisplayHooks {
        override fun newReport(type: String) = JsonObject()
        override fun report(report: JsonObject, own: Boolean) = Unit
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

    private fun message(display: String, look: String, child: String = """{ "type": "text", "text": "Hello" }"""): MessageDisplay {
        val json = deliveryJson {
            add("display", JsonParser.parseString(display))
            add("steps", JsonParser.parseString("""[ { "id": "main", "root": { "type": "column", "padding": 16, $look, "children": [ $child ] } } ]"""))
        }
        return MessageDisplay((DeliveryCheck.check(json.toString()) as Checked.Ok).delivery, Hooks, scope) { android.os.SystemClock.elapsedRealtime() }
    }

    /** The screen with [content] over magenta, which shows wherever nothing is drawn. */
    private fun draw(insets: Insets? = null, content: @Composable () -> Unit): Bitmap {
        // A tooltip follows its element frame by frame, so it's never idle.
        rule.mainClock.autoAdvance = false
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get().also { this.activity = it }
        val view = ComposeView(activity).apply { setContent { content() } }
        view.setBackgroundColor(MAGENTA)
        activity.setContentView(view)
        ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeByFrame()
        if (insets != null) {
            val bars = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.systemBars(), insets).build()
            activity.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(view, bars) }
        }
        rule.mainClock.advanceTimeBy(1_000)
        ShadowLooper.idleMainLooper()
        return picture(view)
    }

    private fun picture(view: View) = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    /** Whether the close button's cross in [screen] is light, on a card where the text is dark. */
    private fun isCrossLight(screen: Bitmap): Boolean {
        val center = rule.onNodeWithContentDescription("Close").fetchSemanticsNode().boundsInRoot.center
        return Color(screen.getPixel(center.x.toInt(), center.y.toInt())).luminance() > 0.4f
    }

    private fun gradient(from: String, to: String) =
        """"backgroundGradient": { "type": "linear", "angle": 180, "stops": [ { "color": "$from", "at": 0 }, { "color": "$to", "at": 100 } ] }"""

    private fun assertColor(what: String, expected: Int, actual: Int) {
        val apart = listOf(16, 8, 0).maxOf { abs((expected shr it and 0xFF) - (actual shr it and 0xFF)) }
        assertTrue("$what: expected ${Integer.toHexString(expected)}, was ${Integer.toHexString(actual)}", apart <= 6)
    }

    @Test
    fun aBannersColourReachesTheEdgeBehindItsCloseButton() {
        val banner = message("""{ "mode": "banner", "position": "top" }""", """"backgroundColor": "#0B7050"""")
        val screen = draw { MessageFrame(banner) }
        // Beside the corner, past the close button's cross.
        assertColor("the end edge", GREEN, screen.getPixel(screen.width - 3, 24))
    }

    @Test
    fun aColourTheThemeDoesNotHaveIsTheThemesBackground() {
        val modal = message("""{ "mode": "modal" }""", """"backgroundColor": "notInTheTheme"""")
        val background = modal.message.theme.colors.getValue("background").light
        val screen = draw { MessageFrame(modal) }
        assertColor("the card", background, screen.getPixel(3, 24))
    }

    @Test
    fun aFullscreenMessagesColourReachesTheScreensEdgesAndItsWordsDoNot() {
        val message = message("""{ "mode": "fullscreen" }""", """"backgroundColor": "#0B7050"""")
        val screen = draw(Insets.of(0, 60, 0, 40)) { ModalContent(message, MutableTransitionState(true)) }
        assertColor("behind the status bar", GREEN, screen.getPixel(screen.width / 2, 5))
        assertColor("behind the navigation bar", GREEN, screen.getPixel(screen.width / 2, screen.height - 5))
        val words = rule.onNodeWithText("Hello").fetchSemanticsNode().boundsInRoot
        assertTrue("$words", words.top >= 60)
    }

    @Test
    fun aTooltipsArrowIsTheColourItsGradientHasThere() {
        for ((position, expected) in listOf("bottom" to GREEN, "top" to 0xFF101010.toInt())) {
            val tooltip = message("""{ "mode": "tooltip", "elementId": "e", "position": "$position" }""", gradient("#0B7050", "#101010"))
            val element = Rect(100, 200, 180, 240)
            val screen = draw { TooltipContent(tooltip, MutableTransitionState(true)) { element } }
            // The gap is 14 and the arrow's point about 10 of it: 11 from the element is inside the arrow.
            val y = if (position == "bottom") element.bottom + 11 else element.top - 11
            assertColor(position, expected, screen.getPixel(element.centerX(), y))
            activity!!.setContentView(View(activity))
        }
    }

    @Test
    fun theCloseButtonStandsOutFromTheGradientBehindIt() {
        // By the button the card is its first colour; the root's own colour is under the gradient, unseen.
        for ((look, isLight) in listOf(
            gradient("#101010", "#101010") to true,
            """"backgroundColor": "#FFFFFF", ${gradient("#101010", "#202020")}""" to true,
            """"backgroundColor": "#101010", ${gradient("#FFFFFF", "#F0F0F0")}""" to false
        )) {
            val banner = message("""{ "mode": "banner", "position": "top" }""", look)
            assertEquals(look, isLight, isCrossLight(draw { MessageFrame(banner) }))
            activity!!.setContentView(View(activity))
        }
    }

    @Test
    fun theCloseButtonsColourFollowsTheCardsSize() {
        val banner = message("""{ "mode": "banner", "position": "top" }""", gradient("#404040", "#FFFFFF"))
        var height by mutableStateOf(400.dp)
        // Near the top of a tall card it's over dark grey; in the middle of a short one, over light grey.
        assertTrue(isCrossLight(draw { Box { MessageFrame(banner, Modifier.height(height)) } }))
        height = 60.dp
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        val view = (activity!!.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
        assertFalse(isCrossLight(picture(view)))
    }

    @Test
    fun wordsThatScrollFadeIntoTheGradient() {
        val lines = (1..20).joinToString { """{ "type": "text", "text": "Line $it", "textColor": "#101010" }""" }
        val modal = message("""{ "mode": "modal" }""", gradient("#101010", "#101010"), child = """{ "type": "column", "children": [ $lines ] }""")
        val screen = draw { Box { MessageFrame(modal, maxHeight = 300.dp) } }
        val foot = (300 * activity!!.resources.displayMetrics.density).toInt()
        assertColor("just inside the card", 0xFF101010.toInt(), screen.getPixel(100, foot - 1))
        assertColor("just below the card", MAGENTA, screen.getPixel(100, foot + 1))
        // The words are the card's colour here, so every pixel of the fade is too.
        for (y in (foot - 38 until foot - 2 step 6)) assertColor("$y", 0xFF101010.toInt(), screen.getPixel(100, y))
    }

    @Test
    fun aStopBeforeTheLastCountsAsAtTheSamePlace() {
        val look = """"backgroundGradient": { "type": "linear", "angle": 180, "stops": [
            { "color": "#101010", "at": 60 }, { "color": "#FFFFFF", "at": 20 }, { "color": "#0B7050", "at": 100 } ] }"""
        val root = message("""{ "mode": "modal" }""", look).step.root as Component.Container
        assertEquals(listOf(60, 60, 100), root.gradient!!.stops.map { it.second })
    }

    /** Whether the status bar and the navigation bar have dark icons over a fullscreen message that looks like [look]. */
    private fun areBarIconsDark(look: String): Pair<Boolean, Boolean> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get().also { this.activity = it }
        val message = message("""{ "mode": "fullscreen" }""", look)
        val window = inAppWindow(activity, "test", {}, {}) { ModalContent(message, MutableTransitionState(true)) }
        window.show()
        repeat(3) {
            rule.waitForIdle()
            ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        }
        val bars = WindowCompat.getInsetsController(window.window!!, window.window!!.decorView)
        window.dismiss()
        return bars.isAppearanceLightStatusBars to bars.isAppearanceLightNavigationBars
    }

    @Test
    fun aFullscreenGradientSetsEachBarsIcons() {
        assertEquals(false to true, areBarIconsDark(gradient("#101010", "#FFFFFF")))
    }

    /**
     * Along this gradient, the middle of the top is at 67 on a wide screen (2 to 1) and 83 on a tall
     * one (1 to 2): only the wide screen's is the black between the two whites.
     */
    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun theBarIconsFollowTheScreensShape() {
        val diagonal = """"backgroundGradient": { "type": "linear", "angle": 45, "stops": [ { "color": "#FFFFFF", "at": 40 }, { "color": "#000000", "at": 41 }, { "color": "#000000", "at": 75 }, { "color": "#FFFFFF", "at": 76 } ] }"""
        assertEquals(false, areBarIconsDark(diagonal).first)
    }

    /** The backing is the card's colour, not the gradient's. */
    @Test
    fun theCloseButtonStandsOutFromItsBackingWhereItHasOne() {
        val box = """{ "type": "column", "backgroundColor": "#101010", "children": [ { "type": "text", "text": "Hello" } ] }"""
        val modal = message("""{ "mode": "modal" }""", gradient("#101010", "#101010"), child = box)
        val screen = draw { MessageFrame(modal) }
        val center = rule.onNodeWithContentDescription("Close").fetchSemanticsNode().boundsInRoot.center
        assertFalse(isCrossLight(screen))
        assertTrue("the backing", Color(screen.getPixel(center.x.toInt() + 10, center.y.toInt())).luminance() > 0.5f)
    }

    @Test
    fun aTooltipsArrowKeepsClearOfTheCornersOrGoesInTheMiddle() {
        assertEquals("level with the element", 150, arrowCenter(from = 100, length = 200, target = 150, clearance = 40))
        assertEquals("clear of the start", 140, arrowCenter(from = 100, length = 200, target = 90, clearance = 40))
        assertEquals("clear of the end", 260, arrowCenter(from = 100, length = 200, target = 400, clearance = 40))
        assertEquals("too short a side", 130, arrowCenter(from = 100, length = 60, target = 90, clearance = 40))
    }

    private companion object {
        const val MAGENTA = 0xFFFF00FF.toInt()
        const val GREEN = 0xFF0B7050.toInt()
    }
}
