package com.kirora.androidsdk.inapp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Coloured icons (format 6.21): an image's tint, and an inbox message's icon colours. */
internal class IconColourTest {

    private fun image(extra: String): Component.Image {
        val json = deliveryJson {
            val root = JsonParser.parseString(
                """{ "type": "image", "src": "https://cdn.example.com/icons/gift-black.png", "width": 144, "height": 144, "displayWidth": 32, "decorative": true $extra }"""
            )
            getAsJsonArray("steps")[0].asJsonObject.add("root", root)
        }
        return MessageReader.read(json, Allowed.NONE).steps.first().root as Component.Image
    }

    @Test
    fun anImageKeepsItsTintColour() {
        assertEquals("accent", image(""", "tintColor": "accent"""").tintColor)
        assertEquals("#2447D6", image(""", "tintColor": "#2447D6"""").tintColor)
        assertNull(image("").tintColor)
    }

    private fun inbox(change: JsonObject.() -> Unit): com.kirora.androidsdk.model.KiroraInboxMessage? {
        val text = javaClass.getResource("/in-app/in-app-format/inbox-message.json")!!.readText()
        val delivery = (JsonParser.parseString(text) as JsonObject).apply { getAsJsonObject("display").change() }
        return InboxView.message(InboxEntry(delivery, "m", "d", 1, Long.MAX_VALUE, 0, read = false, deletable = true))
    }

    @Test
    fun anInboxMessageCarriesItsIconColours() {
        val message = inbox {}!!
        assertEquals("accent", message.iconColor)
        assertEquals("accentSoft", message.iconBackgroundColor)
    }

    private fun arriving(display: String): InboxEntry? = InboxEntry.of(JsonParser.parseString(
        """{"delivery":{"format":"1.0","messageId":"11111111-1111-4111-8111-111111111111","dispatchId":"88888888-8888-4888-8888-888888888888",
        "revision":1,"priority":0,"expiresAt":"2099-01-01T00:00:00.000Z","language":"en","direction":"ltr",
        "display":{"mode":"inbox","title":"Hello","sentAt":"2026-12-20T09:00:00.000Z"$display}},"read":false,"deletable":true}"""
    ) as JsonObject)

    @Test
    fun anInboxIconColourIsAHexOrOneOfEightNames() {
        assertNotNull(arriving(""","iconColor":"#0B1433","iconBackgroundColor":"divider""""))
        // Any other value refuses the entry, as any other invalid field does.
        assertNull(arriving(""","iconBackgroundColor":"heading""""))
        assertNull(arriving(""","iconColor":"blue""""))
        assertNull(arriving(""","iconColor":7"""))
    }
}
