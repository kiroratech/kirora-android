package com.kirora.androidsdk.inapp

import androidx.activity.ComponentActivity
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.BannerContent
import com.kirora.androidsdk.inapp.ui.KeepClear
import com.kirora.androidsdk.inapp.ui.MessageFrame
import com.kirora.androidsdk.inapp.ui.onceLoaded
import com.kirora.androidsdk.model.KiroraInAppAction
import java.time.Duration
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
import org.robolectric.shadows.ShadowSystemClock

/** Messages drawn with Compose: every component, the close control, questions and their problems. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class MessageRenderTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() {
        scope.cancel()
        shownOn?.setContentView(android.view.View(shownOn))
        // A placement that left is kept a moment, in case it comes back: over before the next test.
        org.robolectric.shadows.ShadowLooper.idleMainLooper(com.kirora.androidsdk.ui.InAppPlacements.RETURN_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private class Hooks : DisplayHooks {
        val reports = ArrayList<JsonObject>()
        val types: List<String> get() = reports.map { it.get("type").asString }
        val openedLinks = ArrayList<String>()
        var outcome: InAppPresenter.Shown? = null
        override fun newReport(type: String) = JsonObject().apply { addProperty("type", type) }
        override fun report(report: JsonObject, own: Boolean) {
            reports.add(report)
        }
        override fun openLink(url: String) = openedLinks.add(url)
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
        override fun gone(outcome: InAppPresenter.Shown) {
            this.outcome = outcome
        }
    }

    private val hooks = Hooks()

    private var shownOn: ComponentActivity? = null

    private fun show(
        steps: String,
        display: String = """{ "mode": "modal" }""",
        change: JsonObject.() -> Unit = {},
        opening: Boolean = false,
        content: @androidx.compose.runtime.Composable (MessageDisplay) -> Unit = { MessageFrame(it) }
    ): MessageDisplay {
        val json = deliveryJson {
            add("display", JsonParser.parseString(display))
            add("steps", JsonParser.parseString(steps))
            change()
        }
        val delivery = (DeliveryCheck.check(json.toString()) as Checked.Ok).delivery
        val message = MessageDisplay(delivery, hooks, scope) { android.os.SystemClock.elapsedRealtime() }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContentView(ComposeView(activity).apply { setContent { content(message) } })
        shownOn = activity
        // Drawn, then past the time its taps are ignored.
        rule.waitForIdle()
        if (!opening) ShadowSystemClock.advanceBy(Duration.ofMillis(MessageDisplay.OPENING_MS))
        return message
    }

    /**
     * First in a modal on a 360-wide phone, a 0 to 10 scale stays on one row, below the close button,
     * whether its label shows and makes room or not (the default).
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aScaleFirstInAMessageStaysOnOneRowClearOfTheCloseButton() {
        val options = (0..10).joinToString { """{ "value": $it, "label": "$it" }""" }
        for (padding in listOf(16, 20, 24)) for (showLabel in listOf(true, false)) {
            show(
                """[ { "id": "main", "root": { "type": "column", "padding": $padding, "children": [
                     { "type": "choicePicker", "questionId": "nps", "label": "How likely?", "showLabel": $showLabel,
                       "displayStyle": "scale", "options": [ $options ] } ] } } ]""",
                // The phone's width less the modal's 24 at each side.
                content = { Box(Modifier.width(312.dp)) { MessageFrame(it) } }
            )
            val close = rule.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
            // A cell, not only its number.
            val first = rule.onNodeWithText("0").getUnclippedBoundsInRoot()
            val last = rule.onNodeWithText("10").getUnclippedBoundsInRoot()
            assertEquals("padding $padding, label $showLabel", first.top.value, last.top.value, 1f)
            assertTrue("padding $padding, label $showLabel: $last $close", last.top >= close.bottom)
            // Only one at a time.
            shownOn!!.setContentView(android.view.View(shownOn))
        }
    }

    /** A catalogue item's card: a tap anywhere on it opens its link and reports a click with the card's id. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aCardThatOpensALinkReportsItsClick() {
        for (type in listOf("row", "column")) {
            hooks.reports.clear()
            hooks.openedLinks.clear()
            show(
                """[ { "id": "main", "root": { "type": "column", "padding": 16, "children": [
                     { "type": "text", "text": "Picked for you" },
                     { "type": "$type", "id": "item-1", "label": "Running shoes, $80", "padding": 12,
                       "actions": [ { "type": "openUrl", "url": "https://example.com/shoes" } ],
                       "children": [ { "type": "text", "text": "Running shoes" }, { "type": "text", "text": "$80" } ] } ] } } ]"""
            )
            rule.onNodeWithContentDescription("Running shoes, $80")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button))
                .performClick()
            rule.waitForIdle()
            assertEquals(type, listOf("https://example.com/shoes"), hooks.openedLinks)
            val click = hooks.reports.single { it.get("type").asString == "clicked" }
            assertEquals(type, "item-1", click.get("componentId").asString)
            assertEquals(type, "main", click.get("stepId").asString)
            // Only one at a time.
            shownOn!!.setContentView(android.view.View(shownOn))
        }
    }

    /** The cross takes its colour from the message's fill, so a box of another colour under it needs the disc. */
    @Test
    fun theCloseButtonHasADiscOverABoxWithItsOwnFill() {
        fun needsDisc(root: String): Boolean {
            val message = show("""[ { "id": "main", "root": $root } ]""")
            return KeepClear(message.step.root, 8).needsDisc
        }
        val words = """[ { "type": "text", "text": "New" } ]"""
        val dark = """{ "type": "column", "backgroundColor": "#111111", "children": $words }"""
        assertTrue(needsDisc("""{ "type": "column", "children": [ $dark ] }"""))
        assertTrue(needsDisc("""{ "type": "column", "children": [ { "type": "column", "children": [ $dark ] } ] }"""))
        assertFalse(needsDisc("""{ "type": "column", "backgroundColor": "#111111", "children": $words }"""))
        assertFalse(needsDisc("""{ "type": "column", "children": $words }"""))
        assertFalse(needsDisc("""{ "type": "column", "children": [ { "type": "text", "text": "First" }, $dark ] }"""))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wordsInAStackKeepClearOfTheCloseButton() {
        show(
            """[ { "id": "main", "root": { "type": "column", "padding": 16, "children": [
                 { "type": "stack", "align": "topStart", "children": [
                   { "type": "column", "height": 120, "children": [] },
                   { "type": "text", "text": "Everything that is new in your account this week and next" } ] } ] } } ]"""
        )
        val words = rule.onNodeWithText("Everything that is new in your account this week and next").getUnclippedBoundsInRoot()
        assertTrue("$words", words.right <= rule.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot().left)
    }

    /** It fills the stack from its top; what's over it is by the button only in a top-aligned one. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aStacksFirstChildKeepsClearOfTheCloseButtonWhateverItsAlign() {
        for (align in listOf("center", "bottomStart", "top")) {
            show(
                """[ { "id": "main", "root": { "type": "stack", "align": "$align", "children": [
                     { "type": "column", "height": 160, "children": [ { "type": "text", "text": "Everything that is new in your account this week and next" } ] },
                     { "type": "text", "text": "Over" } ] } } ]"""
            )
            val words = rule.onNodeWithText("Everything that is new in your account this week and next").getUnclippedBoundsInRoot()
            val close = rule.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
            assertTrue("$align: $words $close", words.right <= close.left)
            assertEquals("$align: at the start", 0f, words.left.value, 1f)
            shownOn!!.setContentView(android.view.View(shownOn))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aStacksFirstRowKeepsItsBackgroundsWidthAndWordsOverItsTopStayInTheMiddle() {
        show(
            """[ { "id": "main", "root": { "type": "stack", "align": "top", "children": [
                 { "type": "row", "id": "band", "label": "Band", "height": 160, "backgroundColor": "accent", "actions": [ { "type": "dismiss" } ],
                   "children": [ { "type": "text", "text": "Everything that is new in your account this week and next" } ] },
                 { "type": "column", "children": [ { "type": "text", "text": "Over" } ] } ] } } ]"""
        )
        val band = rule.onNodeWithContentDescription("Band").getUnclippedBoundsInRoot()
        val words = rule.onNodeWithText("Everything that is new in your account this week and next", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val over = rule.onNodeWithText("Over").getUnclippedBoundsInRoot()
        val close = rule.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        assertTrue("$band $close", band.right >= close.right)
        assertTrue("$words $close", words.right <= close.left)
        assertEquals((band.left + band.right).value / 2, (over.left + over.right).value / 2, 1f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun whatFollowsAStackOfShortWordsStartsBelowTheCloseButton() {
        show(
            """[ { "id": "main", "root": { "type": "column", "children": [
                 { "type": "stack", "align": "center", "children": [ { "type": "text", "text": "Hi" } ] },
                 { "type": "text", "text": "Below" } ] } } ]"""
        )
        val below = rule.onNodeWithText("Below").getUnclippedBoundsInRoot()
        val close = rule.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        assertTrue("$below $close", below.top >= close.bottom)
    }

    /** The layouts every SDK draws alike (correction 24). */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theCloseButtonLinksAndButtonsAreLaidOutAsOnEveryPlatform() {
        fun button(id: String, text: String, variant: String) =
            """{ "type": "button", "id": "$id", "text": "$text", "variant": "$variant", "actions": [ { "type": "dismiss" } ] }"""
        show(
            """[ { "id": "main", "root": { "type": "column", "gap": 12, "padding": 24, "children": [
                 { "type": "text", "variant": "title", "text": "Delete this project and everything that is in it?" },
                 ${button("more", "Read more", "link")},
                 { "type": "row", "gap": 8, "children": [ ${button("no", "No", "secondary")}, ${button("yes", "Yes", "primary")} ] },
                 { "type": "row", "gap": 8, "children": [
                   ${button("keep", "Keep this project for now", "secondary")}, ${button("delete", "Delete this project for good", "primary")} ] }
               ] } } ]"""
        )
        fun words(text: String) = rule.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val close = rule.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        val title = words("Delete this project and everything that is in it?")
        // Beside the title, not above it, and never over its words.
        assertTrue("$title $close", title.top < close.bottom && title.right <= close.left)
        assertEquals(title.left.value, words("Read more").left.value, 1f)
        // Two short labels stay side by side, in the order written.
        assertEquals(words("No").top.value, words("Yes").top.value, 1f)
        assertTrue(words("No").right < words("Yes").left)
        // Two long ones stack, with the primary button on top.
        assertTrue(words("Delete this project for good").bottom < words("Keep this project for now").top)
    }

    @Test
    fun aModalShowsItsWordsAndItsButtonsWork() {
        show(
            """[ { "id": "main", "root": { "type": "column", "gap": 12, "children": [
                 { "type": "text", "variant": "title", "text": "New sign-in to your account" },
                 { "type": "button", "id": "mine", "text": "It was me", "variant": "link", "width": "fill", "actions": [ { "type": "dismiss" } ] }
               ] } } ]"""
        )
        rule.onNodeWithText("New sign-in to your account").assertIsDisplayed()
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
        rule.onNodeWithText("It was me").performClick()
        rule.waitForIdle()
        assertTrue(hooks.outcome!!.closed)
        assertTrue("dismissed" in hooks.types)
    }

    @Test
    fun aCountdownInAScrollingRowOrAFitColumnIsDrawn() {
        val countdown = """{ "type": "countdown", "endsAt": "2099-01-01T00:00:00.000Z", "units": ["hours", "minutes"],
            "labels": { "days": "Days", "hours": "Hours", "minutes": "Minutes", "seconds": "Seconds" } }"""
        val text = """{ "type": "text", "text": "Ends soon" }"""
        show("""[ { "id": "main", "root": { "type": "column", "children": [
            { "type": "row", "scrollable": true, "children": [ $text, $countdown ] },
            { "type": "row", "children": [ { "type": "column", "children": [ $countdown ] }, $text ] } ] } } ]""")
        rule.waitForIdle()
        assertEquals(2, rule.onAllNodesWithText("Minutes", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun aStackOutlivesACountdownThatEnded() {
        show("""[ { "id": "main", "root": { "type": "column", "children": [ { "type": "text", "text": "Still here" },
            { "type": "stack", "children": [ { "type": "countdown", "endsAt": "2001-01-01T00:00:00.000Z", "units": ["hours", "minutes"],
              "labels": { "days": "Days", "hours": "Hours", "minutes": "Minutes", "seconds": "Seconds" } } ] } ] } } ]""")
        rule.waitForIdle()
        rule.onNodeWithText("Still here").assertExists()
    }

    @Test
    fun aFullScreenStepsFootIsOnScreenUnderItsProgress() {
        show("""[ { "id": "a", "root": { "type": "column", "padding": 24, "children": [ { "type": "text", "text": "Hello" },
            { "type": "button", "id": "next", "text": "Next", "actions": [ { "type": "goToStep", "stepId": "b" } ] } ] } },
            { "id": "b", "root": { "type": "text", "text": "Bye" } } ]""", """{ "mode": "fullscreen" }""", { addProperty("progress", "dots") }) { MessageFrame(it, filling = true) }
        rule.waitForIdle()
        val next = rule.onNodeWithText("Next").fetchSemanticsNode()
        assertEquals("whole", next.size.height.toFloat(), next.boundsInRoot.height, 1f)
    }

    @Test
    fun choosingOtherWaitsForItsWordsWhereChoosingSubmits() {
        val message = show("""[ { "id": "a", "next": "b", "root": { "type": "choicePicker", "questionId": "why", "label": "Why?", "submitOnChoose": true,
            "options": [ { "value": "price", "label": "Price" }, { "value": "else", "label": "Something else", "text": { "questionId": "words", "placeholder": "Tell us" } } ] } },
            { "id": "b", "root": { "type": "text", "text": "Thanks" } } ]""")
        rule.waitForIdle()
        android.os.SystemClock.sleep(1_000)
        rule.onNodeWithText("Something else").performClick()
        rule.waitForIdle()
        assertEquals("a", message.stepId)
        assertFalse("completed" in hooks.types)
        rule.onNode(hasSetTextAction()).performTextInput("Too slow")
        rule.onNode(hasSetTextAction()).performImeAction()
        rule.waitForIdle()
        assertTrue("${hooks.types}", "completed" in hooks.types)
        assertEquals("b", message.stepId)
        assertEquals("Too slow", message.answers()["words"])
    }

    @Test
    fun aButtonWithAWidthFollowsItsColumnsAlign() {
        fun left(align: String): Float {
            show("""[ { "id": "main", "root": { "type": "column", "align": "$align", "children": [ { "type": "text", "text": "Hello" },
                { "type": "button", "id": "ok", "text": "OK $align", "width": 120, "actions": [ { "type": "dismiss" } ] } ] } } ]""")
            rule.waitForIdle()
            return rule.onNodeWithText("OK $align").fetchSemanticsNode().boundsInRoot.left
        }
        val (start, center, end) = listOf(left("start"), left("center"), left("end"))
        assertTrue("$start, $center, $end", start < center && center < end)
    }

    /** In a modal on a 320-wide phone, less its padding, five stars share the line, and ten take two. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fiveStarsStayOnOneLineOnANarrowPhone() {
        fun stars(count: Int, width: Int): List<DpRect> {
            val options = (1..count).joinToString { """{ "value": $it, "label": "Star $it" }""" }
            show(
                """[ { "id": "main", "root": { "type": "column", "padding": [64, 0, 0, 0], "children": [
                     { "type": "choicePicker", "questionId": "q", "label": "Rating", "displayStyle": "stars", "options": [ $options ] } ] } } ]""",
                // The outer box fills the screen, so the inner one can be narrower.
                content = { Box { Box(Modifier.width(width.dp)) { MessageFrame(it) } } }
            )
            return (1..count).map { rule.onNodeWithContentDescription("Star $it").getUnclippedBoundsInRoot() }
                .also { shownOn!!.setContentView(android.view.View(shownOn)) }
        }
        for (width in listOf(224, 232, 300)) {
            val five = stars(5, width)
            assertEquals("$width", 1, five.map { it.top }.distinct().size)
            assertTrue("$width: $five", five.last().right.value <= width + 1f && five.all { (it.right - it.left).value >= 43.5f })
        }
        assertEquals(48f, stars(5, 300).first().let { (it.right - it.left).value }, 1f)
        val ten = stars(10, 300)
        assertEquals(listOf(6, 4), ten.groupBy { it.top }.values.map { it.size })
    }

    /** Its words carry no mark, so it's only said; a label that shows says it for its control. */
    @Test
    fun whatIsRequiredIsSaidToScreenReaders() {
        show(
            """[ { "id": "main", "root": { "type": "column", "children": [
                 { "type": "checkbox", "questionId": "agree", "label": "I agree", "required": true },
                 { "type": "checkbox", "questionId": "news", "label": "Send me news" },
                 { "type": "choicePicker", "questionId": "country", "label": "Country", "required": true, "displayStyle": "dropdown",
                   "options": [ { "value": "a", "label": "A" }, { "value": "b", "label": "B" } ] },
                 { "type": "choicePicker", "questionId": "size", "label": "Size", "showLabel": true, "required": true, "displayStyle": "dropdown",
                   "options": [ { "value": "a", "label": "A" }, { "value": "b", "label": "B" } ] } ] } } ]"""
        )
        rule.onNodeWithContentDescription("I agree, required").assertExists()
        rule.onNodeWithText("I agree *", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithContentDescription("Send me news").assertExists()
        rule.onNodeWithContentDescription("Country, required").assertExists()
        rule.onNodeWithContentDescription("Size, required").assertExists()
        rule.onNodeWithContentDescription("Size").assertExists()
    }

    /** An empty star and a closed dropdown, as every other control. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun starsAndDropdownsAreOutlinedInTheThemesBorderColour() {
        val options = (1..5).joinToString { """{ "value": $it, "label": "Option $it" }""" }
        for (style in listOf("stars", "dropdown")) {
            show(
                """[ { "id": "main", "root": { "type": "column", "padding": [64, 16, 16, 16], "children": [
                     { "type": "choicePicker", "questionId": "q", "label": "Question", "displayStyle": "$style", "options": [ $options ] } ] } } ]""",
                change = {
                    getAsJsonObject("theme").getAsJsonObject("colors")
                        .add("border", JsonParser.parseString("""{ "light": "#FF0000", "dark": "#FF0000" }"""))
                }
            )
            rule.waitForIdle()
            val view = shownOn!!.window.decorView
            val image = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(image))
            val pixels = IntArray(view.width * view.height).also { image.getPixels(it, 0, view.width, 0, 0, view.width, view.height) }
            assertTrue(style, pixels.any { it == android.graphics.Color.RED })
            shownOn!!.setContentView(android.view.View(shownOn))
        }
    }

    /** Correction 24: with no width, it's as wide as what it holds, at its column's align. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aBadgeInAnAlignedColumnIsAsWideAsItsWords() {
        fun badge(align: String, type: String, holds: String = "", width: String = "", first: Boolean = true): Triple<DpRect, DpRect, DpRect> {
            val above = if (first) "" else """{ "type": "text", "text": "Above" },"""
            show(
                """[ { "id": "main", "root": { "type": "column", "align": "$align", "padding": 16, "children": [ $above
                     { "type": "$type", "id": "badge", "label": "Badge", "padding": [6, 12, 6, 12], "backgroundColor": "accent", $width
                       "actions": [ { "type": "dismiss" } ], "children": [ { "type": "text", "text": "10% off today" } $holds ] },
                     { "type": "divider" } ] } } ]"""
            )
            val bounds = rule.onNodeWithContentDescription("Badge").getUnclippedBoundsInRoot()
            val words = rule.onNodeWithText("10% off today", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val close = rule.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
            shownOn!!.setContentView(android.view.View(shownOn))
            return Triple(bounds, words, close)
        }
        val progress = """, { "type": "progress", "value": 1, "max": 2, "label": "Half" }"""
        for (type in listOf("column", "row")) for (first in listOf(true, false)) {
            val name = "$type, first: $first"
            val (full) = badge("stretch", type, first = false)
            val middle = (full.left + full.right).value / 2
            for (align in listOf("start", "center", "end")) {
                val (badge, words, close) = badge(align, type, first = first)
                assertEquals("$name $align", 12f, (words.left - badge.left).value, 1f)
                assertEquals("$name $align", 12f, (badge.right - words.right).value, 1f)
                when (align) {
                    "start" -> assertEquals(name, full.left.value, badge.left.value, 1f)
                    "center" -> assertEquals(name, middle, (badge.left + badge.right).value / 2, 1f)
                    else -> if (!first) assertEquals(name, full.right.value, badge.right.value, 1f)
                }
                if (first) assertTrue("$name $align: $badge $close", badge.right <= close.left)
            }
            // What has no width of its own takes the column's, as does one that asks to.
            val fills = listOf(badge("start", type, width = "\"width\": \"fill\",", first = false), badge("start", type, holds = progress, first = false))
            fills.forEach { (wide) -> assertEquals(name, full.right.value, wide.right.value, 1f) }
        }
    }

    @Test
    fun anUnlistedVimeoVideoKeepsItsHash() {
        fun video(src: String) = (show("""[ { "id": "main", "root": { "type": "video", "id": "v", "src": "$src", "poster": "https://example.com/p.png",
            "label": "Video", "width": 16, "height": 9 } } ]""").step.root as Component.Video).let { it.videoId to it.videoHash }
        assertEquals("123456789" to "abcdef1234", video("https://vimeo.com/123456789/abcdef1234"))
        assertEquals("123456789" to "abcdef1234", video("https://player.vimeo.com/video/123456789?h=abcdef1234"))
        assertEquals("123456789" to null, video("https://vimeo.com/123456789"))
    }

    @Test
    fun theCloseControlIsNamedAndCloses() {
        show("""[ { "id": "main", "root": { "type": "text", "text": "Hello" } } ]""")
        rule.onNodeWithContentDescription("Close").performClick()
        rule.waitForIdle()
        assertTrue(hooks.outcome!!.closed)
    }

    @Test
    fun anInlineMessageHasNoCloseControlUnlessDismissible() {
        val message = show("""[ { "id": "main", "root": { "type": "text", "text": "Hello" } } ]""", """{ "mode": "inline", "placementId": "home_top" }""") {
            com.kirora.androidsdk.ui.KiroraPlacement("home_top")
        }
        rule.runOnIdle { com.kirora.androidsdk.ui.InAppPlacements.shown["home_top"] = message }
        try {
            rule.onNodeWithText("Hello").assertIsDisplayed()
            assertEquals(0, rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Close"))).fetchSemanticsNodes().size)
        } finally {
            rule.runOnIdle { com.kirora.androidsdk.ui.InAppPlacements.shown.remove("home_top") }
        }
    }

    @Test
    fun aRequiredQuestionShowsWhyTheStepCannotBeLeft() {
        val display = show(
            """[ { "id": "ask", "root": { "type": "column", "children": [
                 { "type": "textField", "questionId": "email", "label": "Email", "inputType": "email", "required": true,
                   "requiredMessage": "Enter your email address" },
                 { "type": "button", "id": "send", "text": "Send", "actions": [ { "type": "submit" } ] }
               ] } } ]"""
        )
        rule.onNodeWithText("Send").performClick()
        rule.onNodeWithText("Enter your email address").assertIsDisplayed()
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)).performTextInput("not an email")
        rule.onNodeWithText("Send").performClick()
        rule.onNodeWithText("Enter a valid email address").assertIsDisplayed()
        assertEquals("not an email", display.entry("email"))
    }

    @Test
    fun everyComponentIsDrawn() {
        show(
            """[ { "id": "all", "root": { "type": "column", "gap": 8,
                 "backgroundGradient": { "type": "linear", "angle": 135, "stops": [ { "color": "accent", "at": 0 }, { "color": "background", "at": 100 } ] },
                 "children": [
                   { "type": "row", "gap": 8, "align": "stretch", "children": [
                     { "type": "text", "variant": "heading", "text": "Row one" },
                     { "type": "text", "variant": "caption", "text": "Row two", "maxLines": 1 } ] },
                   { "type": "stack", "align": "center", "children": [
                     { "type": "spacer", "height": 40 },
                     { "type": "text", "text": "On top" } ] },
                   { "type": "divider", "thickness": 2, "align": "center" },
                   { "type": "list", "style": "numbered", "items": [ "First", "Second" ] },
                   { "type": "text", "spans": [ { "text": "Read the " }, { "text": "terms", "bold": true } ] },
                   { "type": "countdown", "endsAt": "2099-01-01T00:00:00Z",
                     "labels": { "days": "days", "hours": "hours", "minutes": "minutes", "seconds": "seconds" } },
                   { "type": "choicePicker", "questionId": "size", "label": "Size", "displayStyle": "chips",
                     "options": [ { "value": "s", "label": "Small" }, { "value": "l", "label": "Large" } ] },
                   { "type": "choicePicker", "questionId": "score", "label": "Score", "displayStyle": "scale",
                     "minLabel": "Not likely", "maxLabel": "Very likely",
                     "options": [ { "value": 0, "label": "0" }, { "value": 1, "label": "1" }, { "value": 2, "label": "2" } ] },
                   { "type": "choicePicker", "questionId": "mood", "label": "Mood", "displayStyle": "emoji",
                     "options": [ { "value": 1, "label": "Bad" }, { "value": 2, "label": "Okay" }, { "value": 3, "label": "Good" } ] },
                   { "type": "choicePicker", "questionId": "plan", "label": "Plan", "displayStyle": "dropdown",
                     "options": [ { "value": "a", "label": "Basic" }, { "value": "b", "label": "Pro" } ] },
                   { "type": "checkbox", "questionId": "agree", "label": "I agree" },
                   { "type": "button", "id": "go", "text": "Continue", "variant": "secondary", "shadow": "medium",
                     "actions": [ { "type": "dismiss" } ] }
                 ] } } ]""",
            change = { addProperty("progress", "dots") }
        )
        listOf("Row one", "Row two", "On top", "First", "Second", "Small", "Large", "Not likely", "I agree", "Continue").forEach {
            rule.onNodeWithText(it).assertExists()
        }
        rule.onNodeWithText("Large").performClick()
        rule.onNodeWithText("I agree").performClick()
        rule.waitForIdle()
    }

    @Test
    fun choosingAnOptionStoresItsValue() {
        val display = show(
            """[ { "id": "ask", "root": { "type": "choicePicker", "questionId": "size", "label": "Size",
                 "options": [ { "value": "s", "label": "Small" }, { "value": "l", "label": "Large" } ] } } ]"""
        )
        rule.onNodeWithText("Large").performClick()
        rule.waitForIdle()
        assertEquals(listOf("l"), display.entry("size"))
    }

    @Test
    fun aLongDropdownSearchesAndItsPlaceholderEmptiesTheAnswer() {
        val options = (1..12).joinToString(", ") { """{ "value": "c$it", "label": "Country $it" }""" }
        val display = show(
            """[ { "id": "ask", "root": { "type": "choicePicker", "questionId": "country", "label": "Country",
                 "displayStyle": "dropdown", "placeholder": "Choose a country", "options": [ $options ] } } ]"""
        )
        rule.onNodeWithText("Choose a country").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Country 1")
        // "Country 1", "Country 10", "Country 11" and "Country 12" are left.
        rule.onNodeWithText("Country 2").assertDoesNotExist()
        rule.onNodeWithText("Country 11").performClick()
        rule.waitForIdle()
        assertEquals(listOf("c11"), display.entry("country"))

        rule.onNodeWithText("Country 11").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Atlantis")
        rule.onNodeWithText("No matches").assertIsDisplayed()
        rule.onNode(hasSetTextAction()).performTextClearance()
        // Not required, so the placeholder comes first and empties the answer.
        rule.onAllNodesWithText("Choose a country").onLast().performClick()
        rule.waitForIdle()
        assertEquals(emptyList<Any>(), display.entry("country"))
    }

    @Test
    fun theStepsMoveOnAndProgressFollows() {
        val display = show(
            """[ { "id": "one", "root": { "type": "button", "id": "next", "text": "Next", "actions": [ { "type": "submit" } ] } },
                 { "id": "two", "root": { "type": "text", "text": "Second step" } } ]""",
            change = { addProperty("progress", "text") }
        )
        rule.onNodeWithText("Step 1 of 2").assertIsDisplayed()
        rule.onNodeWithText("Next").performClick()
        rule.waitForIdle()
        assertEquals("two", display.stepId)
        rule.onNodeWithText("Second step").assertIsDisplayed()
        rule.onNodeWithText("Step 2 of 2").assertIsDisplayed()
    }

    @Test
    fun aFullscreenStepsLastButtonSitsAtTheFoot() {
        show(
            """[ { "id": "main", "root": { "type": "column", "gap": 12, "padding": [0, 24, 24, 24], "children": [
                 { "type": "text", "variant": "title", "text": "Level 4 unlocked" },
                 { "type": "spacer", "height": 40 },
                 { "type": "button", "id": "share", "text": "Share my progress", "width": "fill", "actions": [ { "type": "dismiss" } ] }
               ] } } ]""",
            display = """{ "mode": "fullscreen" }""",
            content = { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(androidx.compose.ui.unit.DpSize(390.dp, 800.dp))) { MessageFrame(it, androidx.compose.ui.Modifier.fillMaxSize(), filling = true) } }
        )
        val button = rule.onNodeWithText("Share my progress").fetchSemanticsNode().boundsInRoot
        val root = rule.onRoot().fetchSemanticsNode()
        val density = root.layoutInfo.density.density
        // 24 padding under the button, at the foot of the screen.
        assertEquals(root.boundsInRoot.bottom / density - 24f, button.bottom / density, 1f)
    }

    @Test
    fun textInACentredColumnIsCentred() {
        show(
            """[ { "id": "main", "root": { "type": "column", "align": "center", "children": [
                 { "type": "text", "text": "Level" },
                 { "type": "text", "text": "A much longer line of words" }
               ] } } ]""",
            content = { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(300.dp)) { MessageFrame(it, closable = false) } }
        )
        val short = rule.onNodeWithText("Level").fetchSemanticsNode().boundsInRoot
        val long = rule.onNodeWithText("A much longer line of words").fetchSemanticsNode().boundsInRoot
        // Each as wide as its words, both centred.
        assertTrue(short.width < long.width)
        assertEquals(short.center.x, long.center.x, 1f)
    }

    private val focused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)

    @Test
    fun theNextStepsHeadingTakesTheFocus() {
        show(
            """[ { "id": "one", "root": { "type": "button", "id": "next", "text": "Next", "actions": [ { "type": "submit" } ] } },
                 { "id": "two", "root": { "type": "column", "children": [
                   { "type": "text", "text": "Before" }, { "type": "text", "variant": "title", "text": "Second step" } ] } } ]"""
        )
        assertEquals("not as it opens", 0, rule.onAllNodes(focused).fetchSemanticsNodes().size)
        rule.onNodeWithText("Next").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Second step").assert(focused)
    }

    /** The field it was sent from had the focus, which must not hold the next step open. */
    @Test
    fun aThankYouAfterATypedAnswerStillClosesByItself() {
        for (thanks in listOf(""""variant": "title", "text": "Thank you"""", """"text": "Thank you"""")) {
            hooks.outcome = null
            val display = show(
                """[ { "id": "ask", "root": { "type": "column", "children": [
                       { "type": "choicePicker", "questionId": "why", "label": "Why?", "submitOnChoose": true, "options": [
                         { "value": "price", "label": "Price" },
                         { "value": "other", "label": "Other", "text": { "questionId": "words", "placeholder": "Tell us" } } ] } ] } },
                     { "id": "thanks", "autoDismiss": { "value": 4, "unit": "seconds" },
                       "root": { "type": "column", "children": [ { "type": "text", $thanks } ] } } ]"""
            )
            display.inView(true)
            rule.onNodeWithText("Other").performClick()
            rule.onNode(hasSetTextAction()).performClick()
            rule.onNode(hasSetTextAction()).performTextInput("Too slow")
            rule.onNode(hasSetTextAction()).assert(focused)
            rule.onNode(hasSetTextAction()).performImeAction()
            rule.waitForIdle()
            assertEquals("thanks", display.stepId)
            org.robolectric.shadows.ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(thanks, hooks.outcome?.closed == true)
            shownOn!!.setContentView(android.view.View(shownOn))
        }
    }

    @Test
    fun aProblemOutOfSightIsScrolledTo() {
        val filler = (1..8).joinToString(",") { """{ "type": "spacer", "height": 100 }""" }
        show(
            """[ { "id": "ask", "root": { "type": "column", "children": [
                 { "type": "choicePicker", "questionId": "size", "label": "Size", "required": true,
                   "options": [ { "value": "s", "label": "Small" }, { "value": "l", "label": "Large" } ] },
                 $filler,
                 { "type": "button", "id": "send", "text": "Send", "actions": [ { "type": "submit" } ] } ] } } ]""",
            content = { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(300.dp)) { MessageFrame(it) } }
        )
        rule.onNodeWithText("Send").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Small").assertIsDisplayed()
    }

    @Test
    fun oneTabsChoiceNeverShowsInTheNext() {
        val display = show(
            """[ { "id": "ask", "root": { "type": "column", "children": [ { "type": "tabs", "tabs": [
                 { "label": "First", "children": [ { "type": "choicePicker", "questionId": "a", "label": "A",
                   "options": [ { "value": "1", "label": "Red" }, { "value": "2", "label": "Blue" } ] } ] },
                 { "label": "Second", "children": [ { "type": "choicePicker", "questionId": "b", "label": "B",
                   "options": [ { "value": "3", "label": "Green" }, { "value": "4", "label": "Pink" } ] } ] } ] } ] } } ]"""
        )
        rule.onNodeWithText("Red").performClick()
        rule.onNodeWithText("Second").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Red").assertDoesNotExist()
        rule.onNodeWithText("Pink").performClick()
        rule.waitForIdle()
        assertEquals(listOf("1"), display.entry("a"))
        assertEquals(listOf("4"), display.entry("b"))
    }

    @Test
    fun aScaleInAStretchedRowIsDrawn() {
        show(
            """[ { "id": "s", "root": { "type": "row", "gap": 8, "align": "stretch", "children": [
                 { "type": "text", "text": "Beside" },
                 { "type": "choicePicker", "questionId": "score", "label": "Score", "displayStyle": "scale", "minLabel": "Low", "maxLabel": "High",
                   "options": [ { "value": 0, "label": "0" }, { "value": 1, "label": "1" } ] } ] } } ]"""
        )
        rule.onNodeWithText("Beside").assertIsDisplayed()
    }

    @Test
    fun aSwipeThatStartsAsABannerOpensDoesNotCloseIt() {
        val banner = show(
            """[ { "id": "main", "root": { "type": "text", "text": "Hello" } } ]""",
            """{ "mode": "banner", "position": "top" }""",
            opening = true
        ) { BannerContent(it, MutableTransitionState(true), PaddingValues(0.dp)) {} }
        fun swipeAway() {
            rule.onNodeWithText("Hello").performTouchInput { down(center) }
            // The wait ends while the finger is still down.
            ShadowSystemClock.advanceBy(Duration.ofMillis(MessageDisplay.OPENING_MS))
            rule.onNodeWithText("Hello").performTouchInput {
                repeat(5) { moveBy(Offset(0f, -60f)) }
                up()
            }
        }
        swipeAway()
        rule.waitForIdle()
        assertFalse(banner.isGone)
        swipeAway()
        rule.waitForIdle()
        assertTrue(banner.isGone)
    }

    @Test
    fun nothingShowsUntilTheHtmlHasLoaded() {
        val json = deliveryJson {
            add("steps", JsonParser.parseString("""[ { "id": "s", "root": { "type": "column", "children": [
                { "type": "text", "text": "Sale" }, { "type": "html", "id": "promo", "title": "Promo", "html": "<p>Sale</p>" } ] } } ]"""))
        }
        val delivery = (DeliveryCheck.check(json.toString(), Allowed(html = true, push = false)) as Checked.Ok).delivery
        val message = MessageDisplay(delivery, hooks, scope) { android.os.SystemClock.elapsedRealtime() }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContentView(ComposeView(activity).apply {
            setContent {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.onceLoaded(message)) {
                    androidx.compose.foundation.text.BasicText("Sale")
                }
            }
        })
        rule.onNodeWithText("Sale").assertDoesNotExist()
        rule.runOnIdle { message.htmlLoaded("promo") }
        rule.onNodeWithText("Sale").assertExists()
    }

    /**
     * Over a picture, a box with a look of its own keeps its size and moves aside whole; one that
     * asks to fill keeps the picture's width, and only its words move (correction 24).
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aBadgeOverAPictureKeepsItsSizeAndAnOverlayItsWidth() {
        for (type in listOf("column", "row")) for (inner in listOf("center", "stretch")) for (look in listOf("\"backgroundColor\": \"accent\"", "\"borderColor\": \"accent\"")) {
            fun bounds(align: String, width: String = ""): Triple<DpRect, DpRect, DpRect> {
                show(
                    """[ { "id": "main", "root": { "type": "stack", "align": "$align", "children": [
                         { "type": "column", "height": 160, "children": [] },
                         { "type": "$type", "id": "badge", "label": "Badge", "align": "$inner", "padding": 8, $look, $width
                           "actions": [ { "type": "dismiss" } ], "children": [ { "type": "text", "text": "New" } ] } ] } } ]"""
                )
                val badge = rule.onNodeWithContentDescription("Badge").getUnclippedBoundsInRoot()
                val words = rule.onNodeWithText("New", useUnmergedTree = true).getUnclippedBoundsInRoot()
                val close = rule.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
                shownOn!!.setContentView(android.view.View(shownOn))
                return Triple(badge, words, close)
            }
            val name = "$type $inner $look"
            val (away) = bounds("bottomStart")
            val (badge, _, close) = bounds("topEnd")
            assertEquals(name, (away.bottom - away.top).value, (badge.bottom - badge.top).value, 1f)
            assertEquals(name, (away.right - away.left).value, (badge.right - badge.left).value, 1f)
            assertTrue("$name: $badge $close", badge.right <= close.left)
            val (wide, _, button) = bounds("topEnd", """"width": 120,""")
            assertEquals(name, 120f, (wide.right - wide.left).value, 1f)
            assertTrue("$name: $wide $button", wide.right <= button.left)
            val (overlay, words) = bounds("topEnd", """"width": "fill",""")
            assertTrue("$name: $words $close", words.right <= close.left)
            assertTrue("$name: $overlay $close", overlay.right >= close.right)
        }
    }

    /** Buttons stay where they are while one says "Copied", side by side or stacked, in a fit column too. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun buttonsStayInPlaceWhileOneSaysCopied() {
        for ((label, width) in listOf("Copy" to 190, "Copy this long discount code" to 260)) {
            val row = """{ "type": "row", "gap": 8, "children": [
                { "type": "button", "id": "copy", "text": "$label", "variant": "secondary", "actions": [ { "type": "copyText", "text": "SAVE" } ] },
                { "type": "button", "id": "shop", "text": "Shop now", "variant": "primary", "actions": [ { "type": "dismiss" } ] } ] }"""
            show(
                """[ { "id": "main", "root": { "type": "row", "children": [ { "type": "column", "width": "fit", "children": [ $row ] } ] } } ]""",
                content = { Box(Modifier.width(width.dp)) { MessageFrame(it, closable = false) } }
            )
            val before = rule.onNodeWithText("Shop now").getUnclippedBoundsInRoot()
            rule.mainClock.autoAdvance = false
            rule.onNodeWithText(label).performClick()
            rule.mainClock.advanceTimeBy(100)
            rule.onNodeWithText("Copied").assertExists()
            assertEquals(label, before, rule.onNodeWithText("Shop now").getUnclippedBoundsInRoot())
            rule.mainClock.autoAdvance = true
            shownOn!!.setContentView(android.view.View(shownOn))
        }
    }
}
