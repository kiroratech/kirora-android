package com.kirora.androidsdk.inapp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A delivery as Kirora sends one, with [change] applied (format 4.2). */
internal fun deliveryJson(
    messageId: String = "11111111-1111-4111-8111-111111111111",
    dispatchId: String = "22222222-2222-4222-8222-222222222222",
    revision: Long = 1,
    priority: Long = 200_000_000_000,
    expiresAt: String = "2099-01-01T00:00:00.000Z",
    mode: String = "modal",
    change: JsonObject.() -> Unit = {}
): JsonObject = (JsonParser.parseString(
    """
    {
      "format": "1.0",
      "messageId": "$messageId",
      "dispatchId": "$dispatchId",
      "revision": $revision,
      "priority": $priority,
      "expiresAt": "$expiresAt",
      "language": "en",
      "direction": "ltr",
      "display": { "mode": "$mode" },
      "theme": {
        "colors": {
          "background": { "light": "#FFFFFF", "dark": "#111111" },
          "text": { "light": "#111111", "dark": "#FFFFFF" },
          "accent": { "light": "#2E5BDA", "dark": "#8CA8F5" },
          "buttonText": { "light": "#FFFFFF", "dark": "#111111" }
        }
      },
      "steps": [ { "id": "step_1", "root": { "type": "text", "id": "t", "text": "Hello" } } ]
    }
    """.trimIndent()
) as JsonObject).apply(change)

internal class InAppParsingTest {

    private fun events(text: String): List<StreamEvent> {
        val found = ArrayList<StreamEvent>()
        var lines = 0
        readEvents(Buffer().writeUtf8(text), onActivity = { lines++ }) { found.add(it) }
        return found
    }

    @Test
    fun readsNamedEventsAndSkipsPings() {
        val found = events("event: connected\ndata: {\"a\":1}\n\n: ping\n\nevent: ready\ndata: {\"stateVersion\":3}\n\n")
        assertEquals(listOf("connected", "ready"), found.map { it.name })
        assertEquals("{\"stateVersion\":3}", found[1].data)
    }

    @Test
    fun joinsDataLinesAndReadsCarriageReturns() {
        val found = events("event: delivery\r\ndata: one\r\ndata: two\r\n\r\ndata: unnamed\n\n")
        assertEquals(StreamEvent("delivery", "one\ntwo"), found[0])
        assertEquals("message", found[1].name)
    }

    @Test
    fun anEventCutOffBeforeItsBlankLineIsNotHandedOn() {
        assertTrue(events("event: delivery\ndata: {}\n").isEmpty())
    }

    @Test
    fun readsDateTimesWithOffsetsAndFractions() {
        assertEquals(1_797_760_800_000L, IsoTime.parse("2026-12-20T10:00:00Z"))
        assertEquals(1_797_760_800_123L, IsoTime.parse("2026-12-20T10:00:00.123Z"))
        assertEquals(1_797_760_800_000L, IsoTime.parse("2026-12-20T11:00:00.000+01:00"))
        assertNull(IsoTime.parse("2026-02-30T10:00:00Z"))
        assertNull(IsoTime.parse("2026-12-20 10:00:00"))
        assertNull(IsoTime.parse(null))
    }

    @Test
    fun acceptsADeliveryAndKeepsWhatItIsHeldBy() {
        val checked = DeliveryCheck.check(deliveryJson(revision = 3, mode = "banner") {
            getAsJsonObject("display").addProperty("position", "bottom")
        }.toString())
        val delivery = (checked as Checked.Ok).delivery
        assertEquals(3L, delivery.revision)
        assertEquals("banner:bottom", delivery.place)
        assertEquals(200_000_000_000L, delivery.priority)
    }

    @Test
    fun rejectsWhatAndroidCannotDraw() {
        fun feature(json: JsonObject) = (DeliveryCheck.check(json.toString()) as Checked.Unsupported).feature
        assertEquals("cornerBanner", feature(deliveryJson(mode = "banner") { getAsJsonObject("display").addProperty("position", "topEnd") }))
        assertEquals("format", feature(deliveryJson { addProperty("format", "2.0") }))
        assertEquals("scrollPercent", feature(deliveryJson { getAsJsonObject("display").addProperty("scrollPercent", 50) }))
        assertEquals("carousel", feature(deliveryJson(mode = "carousel")))
    }

    @Test
    fun rejectsAnInvalidDelivery() {
        fun invalid(json: String) = DeliveryCheck.check(json) is Checked.Invalid
        assertTrue(invalid("not json"))
        assertTrue(invalid(deliveryJson { remove("messageId") }.toString()))
        assertTrue(invalid(deliveryJson { addProperty("revision", 0) }.toString()))
        assertTrue(invalid(deliveryJson { addProperty("priority", 1.5) }.toString()))
        assertTrue(invalid(deliveryJson { addProperty("expiresAt", "tomorrow") }.toString()))
        assertTrue(invalid(deliveryJson { remove("steps") }.toString()))
        assertTrue(invalid("{\"pad\":\"" + "x".repeat(100 * 1024) + "\"}"))
    }

    @Test
    fun anUnknownModalPositionFallsBackToItsDefault() {
        val checked = DeliveryCheck.check(deliveryJson { getAsJsonObject("display").addProperty("position", "middle") }.toString())
        assertEquals("center", (checked as Checked.Ok).delivery.position)
    }
}
