package com.kirora.androidsdk.inapp

import androidx.compose.ui.unit.DpRect
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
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
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.MessageFrame
import com.kirora.androidsdk.inapp.ui.onceLoaded
import com.kirora.androidsdk.model.KiroraInAppAction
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

/** Messages drawn with Compose: every component, the close control, questions and their problems. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class MessageRenderTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() = scope.cancel()

    private class Hooks : DisplayHooks {
        val types = ArrayList<String>()
        var outcome: InAppPresenter.Shown? = null
        override fun newReport(type: String) = JsonObject().apply { addProperty("type", type) }
        override fun report(report: JsonObject, own: Boolean) {
            types.add(report.get("type").asString)
        }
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
        override fun gone(outcome: InAppPresenter.Shown) {
            this.outcome = outcome
        }
    }

    private val hooks = Hooks()

    private fun show(
        steps: String,
        display: String = """{ "mode": "modal" }""",
        change: JsonObject.() -> Unit = {},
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
        return message
    }

    /** First in the message, a question's label makes room for the close button; its scale doesn't. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aScaleBesideTheCloseButtonStaysOnOneRow() {
        val (scale, close) = scaleFirst(showLabel = true)
        val label = rule.onNodeWithContentDescription("How likely are you to recommend us to a friend?").getUnclippedBoundsInRoot()
        assertTrue("$label $close", label.right <= close.left && label.bottom <= scale.top)
    }

    /** Without a label, which is the default, it starts below the button. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aScaleWithoutALabelStartsBelowTheCloseButton() {
        val (scale, close) = scaleFirst(showLabel = false)
        assertTrue("$scale $close", close.bottom <= scale.top)
    }

    /** A 0 to 10 scale first in a message: where it's drawn, on one row, and where the close button is. */
    private fun scaleFirst(showLabel: Boolean): Pair<DpRect, DpRect> {
        val options = (0..10).joinToString { """{ "value": $it, "label": "$it" }""" }
        show(
            """[ { "id": "main", "root": { "type": "column", "padding": 24, "children": [
                 { "type": "choicePicker", "questionId": "nps", "label": "How likely are you to recommend us to a friend?",
                   "showLabel": $showLabel, "displayStyle": "scale", "options": [ $options ] } ] } } ]"""
        )
        fun words(text: String) = rule.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(words("0").top.value, words("10").top.value, 1f)
        return words("0") to rule.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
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
}
