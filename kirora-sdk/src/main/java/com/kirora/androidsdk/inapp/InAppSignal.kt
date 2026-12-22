package com.kirora.androidsdk.inapp

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.kirora.androidsdk.model.KiroraInAppEvent
import com.kirora.androidsdk.model.KiroraInAppEventType
import com.kirora.androidsdk.utils.stringField

internal typealias InAppSignal = KiroraInAppEvent

/** The signal a report makes, if any (format 15.6). */
internal fun signalOf(report: JsonObject, dispatchId: String, extras: Map<String, String>?): InAppSignal? {
    fun text(name: String) = report.stringField(name)
    val messageId = text("messageId") ?: return null
    val reason = text("reason")
    val type = when (text("type")) {
        "displayed" -> KiroraInAppEventType.SHOWN
        "clicked" -> KiroraInAppEventType.CLICKED
        "dismissed" -> KiroraInAppEventType.DISMISSED
        // An expiry, or an image or video that failed, is no failure the app hears of.
        "failed" -> if (reason == "invalid" || reason == "htmlFailed") KiroraInAppEventType.FAILED else return null
        "unsupported" -> KiroraInAppEventType.FAILED
        else -> return null
    }
    return KiroraInAppEvent(
        type = type,
        messageId = messageId,
        dispatchId = dispatchId,
        componentId = if (type == KiroraInAppEventType.CLICKED) text("componentId") else null,
        reason = when (type) {
            KiroraInAppEventType.FAILED -> if (text("type") == "unsupported") "unsupported" else reason
            else -> null
        },
        extras = extras ?: emptyMap()
    )
}
