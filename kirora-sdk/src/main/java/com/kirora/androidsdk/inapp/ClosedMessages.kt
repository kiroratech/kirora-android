package com.kirora.androidsdk.inapp

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.kirora.androidsdk.utils.KiroraLogger
import com.kirora.androidsdk.utils.stringField
import java.io.IOException

/**
 * The messages one user closed, kept until each expires so none shows again (format 14.2). Saved
 * at once, but never over closes that can't be read yet. Used on the session's thread only.
 */
internal class ClosedMessages(
    private val file: JsonFile,
    private val subject: String,
    /** Kirora's time, which expiry is measured against. */
    private val now: () -> Long,
    /** The session ended: nothing more is saved, as the user may have signed out. */
    private val ended: () -> Boolean
) {
    private val expiries = HashMap<String, Long>()
    /** Whether [expiries] includes those saved before: not until the file can be read. */
    private var read = false

    /**
     * Adds the closes saved before, once: tried again until the file can be read. [skip]: asked
     * for again since. Answers those just added that still hold.
     */
    fun load(skip: (String) -> Boolean): List<String> {
        if (read) return emptyList()
        val saved = try {
            file.load() as? JsonObject
        } catch (e: IOException) {
            KiroraLogger.w("Closed in-app messages can't be read now; trying again later", e)
            return emptyList()
        }
        read = true
        val unsaved = expiries.isNotEmpty()
        // Only this user's: someone else on the device may not have closed the same message.
        val mine = saved?.takeIf { it.stringField("subject") == subject }?.get("closed") as? JsonObject
        val added = ArrayList<String>()
        mine?.entrySet()?.forEach { (id, at) ->
            val expiresAt = (at as? JsonPrimitive)?.takeIf { it.isNumber }?.asLong ?: return@forEach
            if (skip(id)) return@forEach
            expiries.putIfAbsent(id, expiresAt)
            if (expiresAt > now()) added.add(id)
        }
        if (unsaved) save()
        return added
    }

    operator fun contains(messageId: String): Boolean {
        val expiresAt = expiries[messageId] ?: return false
        if (expiresAt > now()) return true
        expiries.remove(messageId)
        return false
    }

    fun add(messageId: String, expiresAt: Long) {
        expiries[messageId] = expiresAt
        save()
    }

    fun remove(messageId: String) {
        if (expiries.remove(messageId) != null) save()
    }

    /** What was saved and still can't be read goes, rather than wait to be merged. */
    fun forgetUnreadable() {
        if (read) return
        read = true
        synchronized(file) { file.write(null) }
        save()
    }

    private fun save() {
        // While the file can't be read, new closes wait in memory rather than replace it.
        if (!read) return
        // Under the file's lock, as it's deleted: never written again once the user signed out.
        synchronized(file) { if (!ended()) file.write(json()) }
    }

    private fun json(): JsonObject? {
        val now = now()
        expiries.values.removeAll { it <= now }
        if (expiries.isEmpty()) return null
        return JsonObject().apply {
            addProperty("subject", subject)
            add("closed", JsonObject().apply { expiries.forEach { (id, at) -> addProperty(id, at) } })
        }
    }
}
