package com.kirora.androidsdk.model

/**
 * An inbox message, for an app that draws its own list. Show its whole [title] and
 * [body]; offer Delete only where [deletable] is true.
 */
public class KiroraInboxMessage internal constructor(
    public val messageId: String,
    public val dispatchId: String,
    public val title: String,
    public val body: String?,
    /** A small square image beside the title. */
    public val iconUrl: String?,
    /** A wide picture under the words. */
    public val imageUrl: String?,
    /** Where activating the message goes, if anywhere. */
    public val actionUrl: String?,
    /** One or two buttons: the first drawn as primary, the second as secondary. */
    public val buttons: List<Button>,
    /** When it was sent, epoch ms. */
    public val sentAt: Long,
    public val read: Boolean,
    /** Whether the customer may delete it: the workspace allows it and it is not transactional. */
    public val deletable: Boolean,
    /** The message's language, a BCP 47 tag, for formatting [sentAt]. */
    public val language: String,
    /**
     * The colour to draw [iconUrl] in, keeping its transparency: a `#RRGGBB` hex or one of
     * background, text, accent, buttonText, error, accentSoft, mutedText and divider.
     */
    public val iconColor: String? = null,
    /** The fill behind the icon, in the same form as [iconColor]; the inbox's soft fill when null. */
    public val iconBackgroundColor: String? = null,
    /** Its words are written right to left. */
    internal val isRightToLeft: Boolean = false
) {
    public class Button internal constructor(public val title: String, public val url: String) {
        override fun toString(): String = "Button(title=$title)"
    }

    override fun toString(): String = "KiroraInboxMessage(messageId=$messageId, read=$read)"
}

/** Which of an inbox message's buttons was used. */
public enum class KiroraInboxButtonType {
    PRIMARY,
    SECONDARY
}

/** The inbox as `addInboxListener` hears it: at once, and on every change. */
public class KiroraInboxState internal constructor(
    public val unreadCount: Int,
    /** Newest first. */
    public val messages: List<KiroraInboxMessage>,
    /** Whether older messages exist than those held: `fetchNextInboxPage()` loads them. */
    public val hasMore: Boolean = false
) {
    override fun toString(): String = "KiroraInboxState(unreadCount=$unreadCount, messages=${messages.size}, hasMore=$hasMore)"

    internal companion object {
        val EMPTY = KiroraInboxState(0, emptyList())
    }
}
