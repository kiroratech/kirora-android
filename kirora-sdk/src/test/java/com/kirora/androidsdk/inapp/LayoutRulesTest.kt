package com.kirora.androidsdk.inapp

import com.kirora.androidsdk.inapp.ui.ScaleRows
import com.kirora.androidsdk.inapp.ui.buttonWidths
import com.kirora.androidsdk.inapp.ui.scaleRows
import com.kirora.androidsdk.inapp.ui.trailingButtons
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

/** Layout rules Android shares with the web SDK's renderer. */
internal class LayoutRulesTest {
    @Test
    fun aScaleStaysOnOneRowWhileItsCellsCanBeTapped() {
        // Apart while each is 32 wide or more, then joined down to 24.
        assertEquals(ScaleRows(11, joined = false), scaleRows(11, 392f))
        assertEquals(ScaleRows(11, joined = true), scaleRows(11, 391f))
        assertEquals(ScaleRows(11, joined = true), scaleRows(11, 272f))
        assertEquals(ScaleRows(5, joined = false), scaleRows(5, 280f))
        // Narrower still, it wraps with its rows evened out: 6 and 5, never 7 and 4.
        assertEquals(ScaleRows(6, joined = false), scaleRows(11, 256f))
        assertEquals(ScaleRows(1, joined = false), scaleRows(3, 20f))
    }

    @Test
    fun buttonsStackWhenALabelDoesNotFit() {
        fun widths(labels: List<Int>, fills: Boolean, room: Int?) =
            buttonWidths(labels, labels.map { null }, labels.map { fills }, room)?.toList()
        assertEquals(listOf(100, 80), widths(listOf(100, 80), fills = false, room = 180))
        assertEquals(null, widths(listOf(100, 80), fills = false, room = 179))
        // Sharing the row, each needs its label to fit its own share.
        assertEquals(listOf(101, 100), widths(listOf(100, 80), fills = true, room = 201))
        assertEquals(null, widths(listOf(120, 40), fills = true, room = 200))
        // Side by side wherever the width isn't limited.
        assertEquals(listOf(100, 80), widths(listOf(100, 80), fills = true, room = null))
        // Nor does a fixed width too small for its label stack there.
        assertEquals(listOf(100), buttonWidths(listOf(100), listOf(60), listOf(false), null)?.toList())
        // A fixed width too small for its label.
        assertEquals(null, buttonWidths(listOf(100), listOf(60), listOf(false), 300))
    }

    /** The children of a step's root column, as a checked delivery holds them. */
    private fun children(json: String): List<Component> {
        val delivery = deliveryJson {
            add("steps", JsonParser.parseString("""[{ "id": "main", "root": { "type": "column", "children": $json } }]"""))
        }
        val checked = DeliveryCheck.check(delivery, Allowed(html = false, push = false))
        return ((checked as Checked.Ok).delivery.message.steps.first().root as Component.Container).children
    }

    @Test
    fun aStepsLastButtonsAreItsFoot() {
        val text = """{ "type": "text", "text": "Hello" }"""
        fun button(id: String) = """{ "type": "button", "id": "$id", "text": "OK", "actions": [{ "type": "dismiss" }] }"""
        val button = button("ok")
        val row = """{ "type": "row", "children": [${button("more")}] }"""
        assertEquals(1, trailingButtons(children("[$text, $button]")))
        assertEquals(2, trailingButtons(children("[$text, $button, $row]")))
        assertEquals(0, trailingButtons(children("[$button, $text]")))
        // Never the whole step.
        assertEquals(0, trailingButtons(children("[$button]")))
    }
}
