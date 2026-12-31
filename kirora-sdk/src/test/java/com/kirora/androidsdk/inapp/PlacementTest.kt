package com.kirora.androidsdk.inapp

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.MessageFrame
import com.kirora.androidsdk.inapp.ui.shape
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** Where format 7 places children: fixed-width images, fit heights, fill children, centring and corners. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
// Real font metrics: the default fake font measures every character as one unit.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class PlacementTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var density = 1f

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

    private fun show(root: String, rtl: Boolean = false) {
        val json = deliveryJson {
            if (rtl) addProperty("direction", "rtl")
            add("display", JsonParser.parseString("""{ "mode": "modal" }"""))
            add("steps", JsonParser.parseString("""[ { "id": "main", "root": $root } ]"""))
        }
        val delivery = (DeliveryCheck.check(json.toString()) as Checked.Ok).delivery
        val message = MessageDisplay(delivery, Hooks, scope) { android.os.SystemClock.elapsedRealtime() }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        density = activity.resources.displayMetrics.density
        activity.setContentView(ComposeView(activity).apply { setContent { MessageFrame(message) } })
        rule.waitForIdle()
    }

    private fun units(rect: Rect) = Rect(rect.left / density, rect.top / density, rect.right / density, rect.bottom / density)

    /** A container's label or an image's alt text. */
    private fun box(label: String): Rect = units(rule.onNodeWithContentDescription(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot)

    private fun words(text: String): Rect = units(rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot)

    /** A button: its text merged into its clickable box. */
    private fun button(text: String): Rect = units(rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot)

    private fun near(expected: Float, actual: Float) = assertTrue("expected $expected, was $actual", abs(expected - actual) < 1.5f)

    private val tap = """ "actions": [ { "type": "dismiss" } ] """

    @Test
    fun anImageWithADrawnWidthAndNoAlignSitsAtTheStartWithoutShrinkingTheMessage() {
        show(
            """{ "type": "column", "id": "card", "label": "Card", $tap, "children": [
                 { "type": "image", "src": "https://cdn.example.com/a.png", "width": 400, "height": 200, "displayWidth": 120, "alt": "Logo" },
                 { "type": "text", "text": "Words" }
               ] }"""
        )
        val card = box("Card")
        val logo = box("Logo")
        near(120f, logo.width)
        near(card.left, logo.left)
        assertTrue("the message keeps its width: ${card.width}", card.width > 240f)
    }

    @Test
    fun anImageWithItsOwnAlignIsPlacedAcrossTheColumn() {
        show(
            """{ "type": "column", "id": "card", "label": "Card", $tap, "children": [
                 { "type": "image", "src": "https://cdn.example.com/a.png", "width": 400, "height": 200, "displayWidth": 120, "align": "center", "alt": "Middle" },
                 { "type": "image", "src": "https://cdn.example.com/b.png", "width": 400, "height": 200, "displayWidth": 120, "align": "end", "alt": "End" }
               ] }"""
        )
        val card = box("Card")
        near(120f, box("Middle").width)
        near(card.center.x, box("Middle").center.x)
        near(card.right, box("End").right)
    }

    /** The shared fixture image.json "variant-aligned", in a column. */
    private fun badge(rtl: Boolean) {
        val image = com.google.gson.JsonParser.parseString(
            javaClass.getResource("/in-app/in-app-conformance/image.json")!!.readText()
        ).let { if (it.isJsonArray) it.asJsonArray else it.asJsonObject.getAsJsonArray("cases") }
            .map { it.asJsonObject }.single { it.get("case").asString == "variant-aligned" }.get("component")
        show("""{ "type": "column", "id": "card", "label": "Card", $tap, "children": [ $image ] }""", rtl)
    }

    @Test
    fun theAlignedFixtureImageSitsAtTheEnd() {
        badge(rtl = false)
        near(80f, box("Gold badge").width)
        near(box("Card").right, box("Gold badge").right)
    }

    @Test
    fun theAlignedFixtureImageSitsAtTheLeftInRightToLeft() {
        badge(rtl = true)
        near(80f, box("Gold badge").width)
        near(box("Card").left, box("Gold badge").left)
    }

    @Test
    fun aCentredColumnWithAFitHeightIsAsTallAsItsContent() {
        show(
            """{ "type": "column", "gap": 24, "children": [
                 { "type": "column", "id": "inner", "label": "Inner", $tap, "justify": "center", "height": "fit", "children": [
                   { "type": "text", "text": "One" }, { "type": "text", "text": "Two" }, { "type": "text", "text": "Three" }
                 ] },
                 { "type": "text", "text": "After" }
               ] }"""
        )
        val inner = box("Inner")
        near(words("One").top, inner.top)
        near(words("Three").bottom, inner.bottom)
    }

    @Test
    fun aCornerRadiusStopsAtHalfTheShorterSide() {
        val pill = shape(64).createOutline(Size(200f, 40f), LayoutDirection.Ltr, Density(1f)) as Outline.Rounded
        assertEquals(20f, pill.roundRect.topLeftCornerRadius.x, 0.01f)
        assertEquals(20f, pill.roundRect.bottomRightCornerRadius.y, 0.01f)
        val ring = shape(64).createOutline(Size(24f, 24f), LayoutDirection.Ltr, Density(1f)) as Outline.Rounded
        assertEquals(12f, ring.roundRect.topLeftCornerRadius.x, 0.01f)
    }

    @Test
    fun aFillChildInARowSpansTheRestSoThePriceSitsAtTheEnd() {
        show(
            """{ "type": "column", "gap": 12, "children": [
                 { "type": "row", "id": "plan", "label": "Plan", $tap, "children": [
                   { "type": "column", "width": "fill", "children": [ { "type": "text", "text": "Pro" } ] },
                   { "type": "text", "text": "9.99" }
                 ] },
                 { "type": "row", "id": "stats", "label": "Stats", $tap, "gap": 8, "children": [
                   { "type": "column", "id": "a", "label": "Tile A", $tap, "children": [ { "type": "text", "text": "12" } ] },
                   { "type": "column", "id": "b", "label": "Tile B", $tap, "children": [ { "type": "text", "text": "345" } ] }
                 ] }
               ] }"""
        )
        near(box("Plan").right, words("9.99").right)
        val stats = box("Stats")
        near(stats.left, box("Tile A").left)
        near(stats.right, box("Tile B").right)
        near(box("Tile A").width, box("Tile B").width)
    }

    @Test
    fun aCentredColumnCentresItsTextBoxAndTheTextStillAlignsToTheStart() {
        show(
            """{ "type": "column", "id": "card", "label": "Card", $tap, "align": "center", "children": [
                 { "type": "text", "text": "Hi" },
                 { "type": "text", "text": "A much longer line of words" }
               ] }"""
        )
        val card = box("Card")
        val short = words("Hi")
        near(card.center.x, short.center.x)
        assertTrue("the box is as wide as its words: ${short.width}", short.width < card.width / 2)
        near(card.center.x, words("A much longer line of words").center.x)
    }

    @Test
    fun aFitButtonInARowStaysOnOneLineAndTheTextBesideItWraps() {
        show(
            """{ "type": "column", "gap": 12, "children": [
                 { "type": "row", "gap": 8, "align": "center", "children": [
                   { "type": "text", "text": "Get twenty percent off everything in the store this weekend only" },
                   { "type": "button", "id": "shop", "text": "Shop now", "actions": [ { "type": "dismiss" } ] }
                 ] },
                 { "type": "button", "id": "ref", "text": "Reference", "actions": [ { "type": "dismiss" } ] }
               ] }"""
        )
        val shop = button("Shop now")
        near(button("Reference").height, shop.height)
        val words = words("Get twenty percent off everything in the store this weekend only")
        assertTrue("the text wraps: ${words.height}", words.height > 30f)
        near(8f, shop.left - words.right)
    }

    @Test
    fun aLongFitButtonLabelEndsInAnEllipsisAndTheTextKeepsItsLongestWord() {
        show(
            """{ "type": "column", "gap": 12, "children": [
                 { "type": "row", "id": "row", "label": "Row", $tap, "width": 200, "gap": 8, "children": [
                   { "type": "text", "text": "Free delivery" },
                   { "type": "button", "id": "go", "text": "Continue to the checkout page now", "actions": [ { "type": "dismiss" } ] }
                 ] },
                 { "type": "button", "id": "ref", "text": "Reference", "actions": [ { "type": "dismiss" } ] }
               ] }"""
        )
        val go = button("Continue to the checkout page now")
        near(button("Reference").height, go.height)
        val text = words("Free delivery")
        val row = box("Row")
        // The text stops at its longest word, "delivery"; the button takes the rest and no more.
        assertTrue("the text keeps its longest word: ${text.width}", text.width > 40f)
        near(8f, go.left - text.right)
        assertTrue("the row doesn't overflow: ${go.right} > ${row.right}", go.right <= row.right + 1f)
        assertTrue("the row is as tall as its content: ${row.height}", row.height <= maxOf(text.height, go.height) + 1f)
    }

    @Test
    fun textInARowTakesOnlyTheWidthItsWordsNeed() {
        show(
            """{ "type": "row", "gap": 8, "children": [ { "type": "text", "text": "Price" }, { "type": "text", "text": "9.99" } ] }"""
        )
        near(8f, words("9.99").left - words("Price").right)
    }

    @Test
    fun spaceBetweenKeepsTheGapAndSharesOnlyTheSpaceLeft() {
        show(
            """{ "type": "column", "gap": 12, "padding": 24, "children": [
                 { "type": "column", "id": "fit", "label": "Fit", $tap, "justify": "spaceBetween", "gap": 12, "children": [
                   { "type": "text", "text": "A1" }, { "type": "text", "text": "A2" }
                 ] },
                 { "type": "column", "id": "tall", "label": "Tall", $tap, "justify": "spaceBetween", "gap": 12, "height": 200, "children": [
                   { "type": "text", "text": "B1" }, { "type": "text", "text": "B2" }, { "type": "text", "text": "B3" }
                 ] }
               ] }"""
        )
        near(12f, words("A2").top - words("A1").bottom)
        val tall = box("Tall")
        near(tall.top, words("B1").top)
        near(tall.bottom, words("B3").bottom)
        near(words("B2").top - words("B1").bottom, words("B3").top - words("B2").bottom)
    }

    @Test
    fun theCircleFixtureIsReadAndDrawnRound() {
        val column = com.google.gson.JsonParser.parseString(
            javaClass.getResource("/in-app/in-app-conformance/column.json")!!.readText()
        ).let { if (it.isJsonArray) it.asJsonArray else it.asJsonObject.getAsJsonArray("cases") }
            .map { it.asJsonObject }.single { it.get("case").asString == "variant-circle" }.get("component").asJsonObject
        assertEquals(999, column.get("borderRadius").asInt)
        val circle = shape(999).createOutline(Size(140f, 140f), LayoutDirection.Ltr, Density(1f)) as Outline.Rounded
        assertEquals(70f, circle.roundRect.topLeftCornerRadius.x, 0.01f)
        column.addProperty("id", "circle")
        column.addProperty("label", "Circle")
        column.add("actions", com.google.gson.JsonParser.parseString("[ { \"type\": \"dismiss\" } ]"))
        show("""{ "type": "column", "children": [ $column ] }""")
        near(140f, box("Circle").width)
    }

    @Test
    fun fitColumnsInARowEachTakeTheirContentsWidth() {
        val tile = { label: String, words: String -> """{ "type": "column", "label": "$label", "gap": 2, "padding": 12, "width": "fit", "backgroundColor": "accentSoft", "borderRadius": 12, "children": [
                 { "type": "text", "text": "$words", "fontSize": 20, "fontWeight": "bold" } ] }""" }
        show(
            """{ "type": "column", "children": [ { "type": "row", "gap": 8, "children": [
                 ${tile("A", "130 min")}, ${tile("B", "1,840")}, ${tile("C", "+2")} ] } ] }"""
        )
        val a = words("130 min"); val b = words("1,840"); val c = words("+2")
        // Each tile is its words and 12 of padding on each side, then a gap of 8.
        near(a.right + 12f + 8f + 12f, b.left)
        near(b.right + 12f + 8f + 12f, c.left)
    }
}
