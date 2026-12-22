package com.kirora.androidsdk.inapp

import com.kirora.androidsdk.inapp.ui.scaleColumns
import com.kirora.androidsdk.inapp.ui.trailingButtons
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

/** Layout rules Android shares with the web SDK's renderer. */
internal class LayoutRulesTest {
    @Test
    fun aScaleFillsItsRowsEvenly() {
        // 0 to 10 in a 352-wide message: 6 and 5, never 10 and a lone 11th.
        assertEquals(6, scaleColumns(11, 352f))
        // In a 280-wide modal, 5 fit, so three rows: 4, 4 and 3.
        assertEquals(4, scaleColumns(11, 280f))
        assertEquals(5, scaleColumns(5, 280f))
        assertEquals(1, scaleColumns(3, 20f))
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
