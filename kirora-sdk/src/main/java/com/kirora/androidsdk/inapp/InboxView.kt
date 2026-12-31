package com.kirora.androidsdk.inapp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.kirora.androidsdk.model.KiroraInboxMessage
import com.kirora.androidsdk.model.KiroraInboxState
import com.kirora.androidsdk.utils.stringField

/**
 * The inbox as the app and Kirora's own panel see it: the messages and unread count, and the
 * workspace's inbox settings with its default theme from `connected` (template 5.3).
 */
internal class InboxView(
    val state: KiroraInboxState,
    val look: JsonObject?,
    /** A whole list is held: from Kirora, or saved before. */
    val loaded: Boolean = false,
    /** Kirora can't be reached: the list is the one saved before, or none. */
    val offline: Boolean = false
) {
    companion object {
        val EMPTY = InboxView(KiroraInboxState.EMPTY, null)

        /** The public message an entry holds (format 5.6); null if its display can't be read. */
        fun message(entry: InboxEntry): KiroraInboxMessage? {
            val display = entry.delivery.get("display") as? JsonObject ?: return null
            val buttons = (display.get("buttons") as? JsonArray)?.mapNotNull { item ->
                val button = item as? JsonObject ?: return@mapNotNull null
                val title = button.stringField("title") ?: return@mapNotNull null
                val url = button.stringField("url") ?: return@mapNotNull null
                KiroraInboxMessage.Button(title, url)
            }.orEmpty()
            return KiroraInboxMessage(
                messageId = entry.messageId,
                dispatchId = entry.dispatchId,
                title = display.stringField("title") ?: return null,
                body = display.stringField("body"),
                iconUrl = display.stringField("iconUrl"),
                imageUrl = display.stringField("imageUrl"),
                actionUrl = display.stringField("actionUrl"),
                buttons = buttons,
                sentAt = entry.sentAt,
                read = entry.read,
                deletable = entry.deletable,
                language = entry.delivery.stringField("language") ?: "en",
                // Checked when the entry arrived (InboxEntry.of).
                iconColor = display.stringField("iconColor"),
                iconBackgroundColor = display.stringField("iconBackgroundColor"),
                isRightToLeft = entry.delivery.stringField("direction") == "rtl"
            )
        }
    }
}
