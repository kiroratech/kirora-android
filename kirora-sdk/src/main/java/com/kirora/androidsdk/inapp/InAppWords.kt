package com.kirora.androidsdk.inapp

/**
 * The words the SDK supplies itself: accessible names and messages a delivery leaves to the SDK
 * (format 6.1). English, which the format asks for when the SDK doesn't have the message's
 * language; one place to add others.
 */
internal class InAppWords private constructor() {
    val close = "Close"
    val answerThis = "Answer this question"
    val tickToContinue = "Tick this box to continue"
    val invalidEmail = "Enter a valid email address"
    val invalidPhone = "Enter a valid phone number"
    val invalidNumber = "Enter a valid number"
    val choose = "Choose an option"
    val search = "Search"
    val noMatches = "No matches"
    val copied = "Copied"
    val play = "Play video"
    val pause = "Pause"
    val soundOn = "Turn sound on"
    val soundOff = "Turn sound off"
    val fullScreen = "Full screen"
    val exitFullScreen = "Exit full screen"
    val required = "required"
    val country = "Country"
    val inbox = "Inbox"
    val inboxEmptyTitle = "No messages yet"
    val inboxEmptyText = "Messages you receive will appear here."
    val inboxLoading = "Loading messages"
    val inboxOffline = "You’re offline. These are your saved messages."
    val inboxLoadFailedTitle = "Couldn’t load messages"
    val inboxLoadFailedText = "Check your connection and try again."
    val tryAgain = "Try again"
    val refresh = "Refresh"
    val backToApp = "Back to the app"
    val cancel = "Cancel"
    val closeOptions = "Close options"
    val markAllAsRead = "Mark all as read"
    val changeFailed = "Couldn’t save that change. Try again."
    val markAsRead = "Mark as read"
    val markAsUnread = "Mark as unread"
    val delete = "Delete"
    val unread = "Unread"
    val messageWindow = "Message"

    fun chooseAtLeast(count: Int) = "Choose at least $count options"
    fun atLeastCharacters(count: Int) = "Enter at least $count ${if (count == 1) "character" else "characters"}"
    /** Where someone is in a message of several steps; only the numbers in a [language] there are no words for yet. */
    fun stepOf(step: Int, count: Int, language: String): String {
        val english = language.lowercase().let { it == "en" || it.startsWith("en-") }
        return if (english) "Step $step of $count" else "$step / $count"
    }
    fun stars(count: Int) = if (count == 1) "1 star" else "$count stars"
    fun unreadCount(count: Int) = "$count unread"
    fun messageOptions(title: String) = "Options for $title"

    companion object {
        private val ENGLISH = InAppWords()

        /** The words for [language] (a BCP 47 tag), or English. */
        fun of(@Suppress("UNUSED_PARAMETER") language: String): InAppWords = ENGLISH
    }
}
