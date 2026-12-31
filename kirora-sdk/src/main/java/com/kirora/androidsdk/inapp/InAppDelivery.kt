package com.kirora.androidsdk.inapp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.kirora.androidsdk.utils.JsonSnapshot
import com.kirora.androidsdk.utils.stringField

/**
 * One on-screen delivery (Message Format clause 4), as much of it as the SDK needs to hold,
 * order and confirm it. The format's
 * `deliveryId` is Kirora's [messageId] and its `messageId` is [dispatchId] (in-app-messaging.md,
 * correction 3).
 */
internal class InAppDelivery(
    /** As received, to save it with the state version that describes it. */
    val raw: String,
    val messageId: String,
    val dispatchId: String,
    val revision: Long,
    /** Lower shows first (in-app-messaging.md, "Priority"); always below 2^53. */
    val priority: Long,
    /** Epoch ms, by Kirora's clock. */
    val expiresAt: Long,
    /** `modal`, `fullscreen`, `banner` or `inline`. */
    val mode: String,
    /** A banner's `top` or `bottom`, a modal's `top`, `center` or `bottom`. */
    val position: String?,
    /** An inline message's placement. */
    val placementId: String?,
    /** What it draws, read on receipt (format 14.2). */
    val message: Message,
    /** The keys and words the marketer set for the app's own code (format 4.7), if any. */
    val extras: Map<String, String>?
) {
    /**
     * Where it shows: one modal or fullscreen message at a time, one banner in each position, and
     * one message in each placement (format 5.1).
     */
    val place: String
        get() = when {
            placementId != null -> "inline:$placementId"
            mode == "banner" -> "banner:${position ?: "top"}"
            // One tooltip at each element (format 5.1); a tour's steps share its first element's place.
            mode == "tooltip" -> "tooltip:${message.display.elementId}"
            else -> INTERRUPTING
        }

    /** Beside the app's own content, which stays in use: not a modal, a fullscreen message or a tooltip. */
    val isInlineOrBanner: Boolean
        get() = mode == "inline" || mode == "banner"

    companion object {
        const val INTERRUPTING = "interrupting"
    }
}

/** What receiving a delivery comes to (format 14.2). */
internal sealed class Checked {
    class Ok(val delivery: InAppDelivery) : Checked()
    object Invalid : Checked()
    class Unsupported(val feature: String) : Checked()
}

/**
 * Checks a delivery as received (format 14.2 and 13.3): parsed, within the size limit, its
 * format and display mode drawable on Android, and every property the SDK holds it by present.
 * The renderer checks the steps' components before anything is drawn.
 */
internal object DeliveryCheck {
    /** The highest format version this SDK supports (format 13.1). */
    const val FORMAT = "1.0"
    private val VERSION = Regex("(\\d+)\\.\\d+")

    /** The major version of [format], or null when it isn't written as major.minor. */
    fun majorOf(format: String): String? = VERSION.matchEntire(format)?.groupValues?.get(1)

    /** Ids in the format (clause 2.3). */
    val ID = Regex("^[A-Za-z0-9_-]{1,64}$")

    /** Clause 18. */
    private const val MAX_BYTES = 100 * 1024

    fun check(raw: String, allowed: Allowed = Allowed.NONE): Checked {
        if (JsonSnapshot.utf8Length(raw) > MAX_BYTES) return Checked.Invalid
        val json = try {
            JsonParser.parseString(raw) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return Checked.Invalid
        return check(raw, json, allowed)
    }

    fun check(json: JsonElement?, allowed: Allowed = Allowed.NONE): Checked {
        val root = json as? JsonObject ?: return Checked.Invalid
        return check(root.toString(), allowed)
    }

    private fun check(raw: String, json: JsonObject, allowed: Allowed): Checked = try {
        Checked.Ok(read(raw, json, allowed))
    } catch (rejected: Rejected) {
        rejected.feature?.let { Checked.Unsupported(it) } ?: Checked.Invalid
    } catch (rejected: MessageReader.Rejected) {
        rejected.feature?.let { Checked.Unsupported(it) } ?: Checked.Invalid
    }

    private class Rejected(val feature: String? = null) : Exception(feature, null, false, false)

    private fun invalid(): Nothing = throw Rejected()
    private fun unsupported(feature: String): Nothing = throw Rejected(feature)

    private fun read(raw: String, json: JsonObject, allowed: Allowed): InAppDelivery {
        val format = json.string("format")
        val major = majorOf(format) ?: invalid()
        if (major != majorOf(FORMAT)) unsupported("format")
        val expiresAt = IsoTime.parse(json.string("expiresAt")) ?: invalid()
        val messageId = json.id("messageId")
        val dispatchId = json.id("dispatchId")
        val revision = json.integer("revision", min = 1)
        val priority = json.integer("priority", min = 0)
        val message = MessageReader.read(json, allowed)
        val display = message.display
        return InAppDelivery(
            raw = raw,
            messageId = messageId,
            dispatchId = dispatchId,
            revision = revision,
            priority = priority,
            expiresAt = expiresAt,
            mode = display.mode,
            position = display.position,
            placementId = display.placementId,
            message = message,
            extras = (json.get("extras") as? JsonObject)?.entrySet()
                ?.mapNotNull { (key, value) -> (value as? JsonPrimitive)?.takeIf { it.isString }?.let { key to it.asString } }
                ?.toMap()
        )
    }

    private fun JsonObject.string(name: String): String = stringField(name) ?: invalid()

    private fun JsonObject.id(name: String): String = string(name).takeIf { ID.matches(it) } ?: invalid()

    /** A whole number in a JSON number, from [min] up to 2^53 (every platform reads it exactly). */
    private fun JsonObject.integer(name: String, min: Long): Long {
        val primitive = (get(name) as? JsonPrimitive)?.takeIf { it.isNumber } ?: invalid()
        val value = primitive.asBigDecimal
        val whole = try {
            value.longValueExact()
        } catch (_: ArithmeticException) {
            invalid()
        }
        if (whole < min || whole > MAX_SAFE_INTEGER) invalid()
        return whole
    }

    private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
}
