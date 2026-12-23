package com.kirora.androidsdk.inapp

import android.os.LocaleList
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/**
 * The inbox's words: Kirora's [labels], each by language (the workspace's over Kirora's own), in the
 * nearest of the device's languages, then English. The SDK's own English ([sdk]) stands in for any
 * that are missing, as before Kirora has answered, and has the few words Kirora doesn't send.
 */
internal class InboxWords(labels: JsonObject?, val sdk: InAppWords, languages: List<String> = deviceLanguages()) {
    val title = label(labels, "title", languages) ?: sdk.inbox
    val emptyTitle = label(labels, "emptyTitle", languages) ?: sdk.inboxEmptyTitle
    val emptyText = label(labels, "emptyText", languages) ?: sdk.inboxEmptyText
    val markAllAsRead = label(labels, "markAllAsRead", languages) ?: sdk.markAllAsRead
    val markAsRead = label(labels, "markAsRead", languages) ?: sdk.markAsRead
    val markAsUnread = label(labels, "markAsUnread", languages) ?: sdk.markAsUnread
    val delete = label(labels, "delete", languages) ?: sdk.delete
    val close = label(labels, "close", languages) ?: sdk.close
    val loading = label(labels, "loading", languages) ?: sdk.inboxLoading
    val loadFailedTitle = label(labels, "loadFailedTitle", languages) ?: sdk.inboxLoadFailedTitle
    val loadFailedText = label(labels, "loadFailedText", languages) ?: sdk.inboxLoadFailedText
    val tryAgain = label(labels, "tryAgain", languages) ?: sdk.tryAgain
    val offline = label(labels, "offline", languages) ?: sdk.inboxOffline
    val refresh = label(labels, "refresh", languages) ?: sdk.refresh
    val cancel = label(labels, "cancel", languages) ?: sdk.cancel
    val closeOptions = label(labels, "closeOptions", languages) ?: sdk.closeOptions
    val backToApp = label(labels, "backToApp", languages) ?: sdk.backToApp
    val changeFailed = label(labels, "changeFailed", languages) ?: sdk.changeFailed
    private val unreadCount = label(labels, "unreadCount", languages)
    private val unreadMessage = label(labels, "unreadMessage", languages)

    /** The language the labels are in, for what Android words itself, such as how long ago. */
    val language: String = (labels?.get("title") as? JsonObject)?.let { byLanguage ->
        languages.firstNotNullOfOrNull { language -> listOf(language, language.substringBefore('-')).firstOrNull { has(byLanguage, it) } }
    } ?: "en"
    private val messageOptions = label(labels, "messageOptions", languages)

    fun unreadCount(count: Int): String = unreadCount?.replace("{count}", count.toString()) ?: sdk.unreadCount(count)
    /** What TalkBack hears before an unread message's title, with it. */
    fun unreadMessage(title: String): String = unreadMessage?.replace("{title}", title) ?: "${sdk.unread}: $title"
    fun messageOptions(title: String): String = messageOptions?.replace("{title}", title) ?: sdk.messageOptions(title)

    private companion object {
        fun deviceLanguages(): List<String> = LocaleList.getDefault().let { list -> List(list.size()) { list[it].toLanguageTag() } }

        fun has(byLanguage: JsonObject, language: String) = byLanguage.keySet().any { it.equals(language, ignoreCase = true) }

        /** For each language in turn, its own words or its main language's; then English. */
        fun label(labels: JsonObject?, name: String, languages: List<String>): String? {
            val byLanguage = labels?.get(name) as? JsonObject ?: return null
            fun words(language: String): String? {
                val key = byLanguage.keySet().firstOrNull { it.equals(language, ignoreCase = true) } ?: return null
                return (byLanguage.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString?.takeIf { it.isNotBlank() }
            }
            return languages.firstNotNullOfOrNull { words(it) ?: words(it.substringBefore('-')) } ?: words("en")
        }
    }
}
