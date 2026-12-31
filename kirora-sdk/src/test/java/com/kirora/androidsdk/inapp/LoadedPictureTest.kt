package com.kirora.androidsdk.inapp

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.LruCache
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.InAppImages
import com.kirora.androidsdk.inapp.ui.ModalContent
import com.kirora.androidsdk.inapp.ui.TooltipContent
import com.kirora.androidsdk.model.KiroraInAppAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Sizes that content must not change once it's drawn: a picture's when it loads, and a tooltip's with its content. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class LoadedPictureTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() = scope.cancel()

    private object Hooks : DisplayHooks {
        override fun newReport(type: String) = JsonObject().apply { addProperty("type", type) }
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

    private fun display(root: String, display: String): MessageDisplay {
        val json = deliveryJson {
            add("display", JsonParser.parseString(display))
            add("steps", JsonParser.parseString("""[ { "id": "s", "root": $root } ]"""))
        }
        val checked = DeliveryCheck.check(json.toString(), Allowed(html = false, push = false))
        check(checked is Checked.Ok) { "not drawable: $root" }
        return MessageDisplay(checked.delivery, Hooks, scope) { android.os.SystemClock.elapsedRealtime() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun load(url: String, width: Int, height: Int) {
        val cache = InAppImages::class.java.getDeclaredField("cache").apply { isAccessible = true }.get(InAppImages) as LruCache<String, Bitmap>
        cache.put("2000|$url", Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888))
    }

    // By hand, so nothing waits for a message that is never idle.
    @org.junit.Before
    fun setUp() { rule.mainClock.autoAdvance = false }

    private val activity by lazy { Robolectric.buildActivity(ComponentActivity::class.java).setup().get() }

    /** The picture's and the row's text's sizes and places, in dp, with a file of [file] pixels, or none loaded. */
    private fun measure(root: String, file: Pair<Int, Int>?): List<Int> {
        // Nothing answers there, so without a file it fails at once.
        val url = "https://127.0.0.1:1/p-${file?.first ?: 0}-${root.hashCode()}.png"
        file?.let { load(url, it.first, it.second) }
        val display = display(root.replace("URL", url), """{ "mode": "modal" }""")
        activity.setContentView(ComposeView(activity).apply { setContent { ModalContent(display, MutableTransitionState(true)) } })
        rule.mainClock.advanceTimeBy(100)
        fun SemanticsNode.dp() = boundsInRoot.let { listOf(size.width / 2, size.height / 2, (it.left / 2).toInt(), (it.top / 2).toInt()) }
        val sizes = rule.onNodeWithContentDescription("Pic").fetchSemanticsNode().dp() + rule.onNodeWithText("Beside").fetchSemanticsNode().dp()
        activity.setContentView(android.view.View(activity))
        return sizes
    }

    private fun pic(width: String, more: String = "") =
        """{ "type": "image", "src": "URL", "width": 112, "height": 112, "displayWidth": $width, "alt": "Pic"$more }"""
    private val beside = """{ "type": "text", "text": "Beside" }"""

    private val layouts = mapOf(
        "column" to """{ "type": "column", "padding": 24, "children": [ %s, $beside ] }""",
        "centred column" to """{ "type": "column", "padding": 24, "align": "center", "children": [ %s, $beside ] }""",
        "row" to """{ "type": "column", "padding": 24, "children": [ { "type": "row", "gap": 12, "children": [ %s, $beside ] } ] }""",
        "stretched row" to """{ "type": "column", "padding": 24, "children": [ { "type": "row", "gap": 12, "align": "stretch", "children": [ %s, $beside ] } ] }""",
        "scrolling row" to """{ "type": "column", "padding": 24, "children": [ { "type": "row", "gap": 12, "scrollable": true, "children": [ %s, $beside ] } ] }""",
        "fit column in a row" to """{ "type": "column", "padding": 24, "children": [ { "type": "row", "gap": 12, "children": [
            { "type": "column", "width": "fit", "children": [ %s ] }, $beside ] } ] }""",
        "fill column in a stretched row" to """{ "type": "column", "padding": 24, "children": [ { "type": "row", "gap": 12, "align": "stretch", "children": [
            { "type": "column", "width": "fill", "children": [ %s ] }, { "type": "column", "width": "fill", "justify": "end", "children": [ $beside ] } ] } ] }"""
    )

    @Test
    fun aLoadedPictureNeverChangesTheSizeTheMessageSet() {
        val wrong = ArrayList<String>()
        for ((name, layout) in layouts) for (width in listOf("56", "\"fit\"", "\"fill\"")) for (more in listOf("", """, "displayHeight": 40""")) {
            val root = layout.replace("%s", pic(width, more))
            val before = measure(root, null)
            // Its own 112, in dp however dense the screen, where the message has room for it.
            if (width == "\"fit\"" && more.isEmpty() && before.take(2) != listOf(112, 112)) wrong += "$name $width: $before"
            if (width == "56" && before.take(2) != listOf(56, if (more.isEmpty()) 56 else 40)) wrong += "$name $width$more: $before"
            for (file in listOf(28 to 28, 900 to 300)) {
                val after = measure(root, file)
                if (after != before) wrong += "$name $width$more, a ${file.first}x${file.second} file: $before, then $after"
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun aTooltipIsAsTallAsItsContentWhenATabChangesIt() {
        val long = (1..5).joinToString { """{ "type": "text", "text": "Line $it" }""" }
        val display = display(
            """{ "type": "column", "padding": 16, "children": [
                { "type": "tabs", "tabs": [ { "label": "Short", "children": [ { "type": "text", "text": "One" } ] }, { "label": "Long", "children": [ $long ] } ] },
                { "type": "text", "text": "Foot" } ] }""",
            """{ "mode": "tooltip", "elementId": "e", "position": "top" }"""
        )
        activity.setContentView(ComposeView(activity).apply { setContent { TooltipContent(display, MutableTransitionState(true)) { Rect(80, 1000, 400, 1060) } } })
        rule.mainClock.advanceTimeBy(1_000)
        fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
        fun foot() = rule.onNodeWithText("Foot").fetchSemanticsNode().boundsInRoot
        // Above its element: its foot stays where it is, whole, and its head moves.
        val foot = foot()
        val head = top("Short")
        rule.onNodeWithText("Long").performClick()
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals("taller", foot, foot())
        assertTrue("taller: ${top("Short")} above $head", top("Short") < head - 100)
        rule.onNodeWithText("Short").performClick()
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals("shorter again", foot, foot())
        assertEquals(head, top("Short"))
    }
}
