package com.kirora.androidsdk.inapp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.kirora.androidsdk.utils.KiroraLogger
import com.kirora.androidsdk.utils.booleanField
import com.kirora.androidsdk.utils.longField
import com.kirora.androidsdk.utils.stringField

/** One inbox message (format 5.6) as held: what the stream's `inbox` event carried. */
internal class InboxEntry(
    val delivery: JsonObject,
    val messageId: String,
    val dispatchId: String,
    val revision: Long,
    /** Epoch ms, by Kirora's clock. */
    val expiresAt: Long,
    val sentAt: Long,
    var read: Boolean,
    val deletable: Boolean
) {
    fun toJson(): JsonObject = JsonObject().apply {
        add("delivery", delivery)
        addProperty("read", read)
        addProperty("deletable", deletable)
    }

    companion object {
        /** The names an inbox icon colour may take: the inbox has no theme to check others against (6.21). */
        private val ICON_COLORS = setOf("background", "text", "accent", "buttonText", "error", "accentSoft", "mutedText", "divider")
        private val HEX = Regex("#[0-9A-Fa-f]{6}")

        private fun isIconColor(value: JsonElement?): Boolean {
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.asString ?: return false
            return text in ICON_COLORS || HEX.matches(text)
        }

        /**
         * The entry an `inbox` event's data describes, or null when it can't be held: its format's
         * major version, an inbox display, and none of what only an on-screen message has. The
         * debug log says why one is left out.
         */
        fun of(data: JsonObject): InboxEntry? {
            val messageId = runCatching { (data.get("delivery") as? JsonObject)?.stringField("messageId") }.getOrNull()
                ?.takeIf(DeliveryCheck.ID::matches)
            val reason = try {
                return read(data, messageId)
            } catch (leftOut: LeftOut) {
                leftOut.reason
            } catch (e: Exception) {
                "it could not be read (${e.javaClass.simpleName})"
            }
            KiroraLogger.d("Inbox message ${messageId ?: "with no valid id"} was left out: $reason")
            return null
        }

        /** Why an entry can't be held, in words for the debug log: never the message's own. */
        private class LeftOut(val reason: String) : Exception(reason, null, false, false)

        private fun read(data: JsonObject, messageId: String?): InboxEntry {
            val delivery = data.get("delivery") as? JsonObject ?: throw LeftOut("it has no delivery")
            val display = delivery.get("display") as? JsonObject ?: throw LeftOut("it has no display")
            val format = delivery.stringField("format") ?: throw LeftOut("it has no format")
            if (DeliveryCheck.majorOf(format) != DeliveryCheck.majorOf(DeliveryCheck.FORMAT)) throw LeftOut("this SDK can't read its format")
            if (display.stringField("mode") != "inbox") throw LeftOut("it isn't an inbox message")
            listOf("steps", "theme", "pageRules", "animation", "trigger").firstOrNull(delivery::has)
                ?.let { throw LeftOut("an inbox message can't have $it") }
            if (messageId == null) throw LeftOut("its messageId is missing or not valid")
            val dispatchId = delivery.stringField("dispatchId")?.takeIf(DeliveryCheck.ID::matches)
                ?: throw LeftOut("its dispatchId is missing or not valid")
            val revision = delivery.longField("revision")?.takeIf { it >= 1 } ?: throw LeftOut("its revision is missing or not valid")
            val expiresAt = IsoTime.parse(delivery.stringField("expiresAt")) ?: throw LeftOut("its expiresAt is missing or not valid")
            val sentAt = IsoTime.parse(display.stringField("sentAt")) ?: throw LeftOut("its sentAt is missing or not valid")
            if (display.stringField("title")?.length !in 1..120) throw LeftOut("its title is missing or too long")
            // An icon colour that isn't a hex or one of the names refuses the entry (6.21).
            listOf("iconColor", "iconBackgroundColor").firstOrNull { display.has(it) && !isIconColor(display.get(it)) }
                ?.let { throw LeftOut("its $it is not valid") }
            return InboxEntry(
                delivery = delivery,
                messageId = messageId,
                dispatchId = dispatchId,
                revision = revision,
                expiresAt = expiresAt,
                sentAt = sentAt,
                read = data.booleanField("read"),
                deletable = data.booleanField("deletable")
            )
        }
    }
}

/**
 * One customer's inbox, kept in step with Kirora over the stream (`connected`, `inbox`,
 * `inboxState`, `ready`), as the web SDK's `Inbox` keeps it, and with the
 * changes made here. The session makes the calls to Kirora. Not thread-safe: the session uses it
 * from its own dispatcher only.
 */
internal class InAppInbox(
    /** Kirora's time now, which expiry is measured against; null until it's known. */
    private val now: () -> Long?,
    /** Something changed: saved, and told to listeners. */
    private val changed: () -> Unit
) {
    private var entries = LinkedHashMap<String, InboxEntry>()
    /** After a full Connect, the entries arriving before `ready`, which replace the rest. */
    private var incoming: LinkedHashMap<String, InboxEntry>? = null
    /** Read changes and deletions that arrive while a full Connect's entries do. */
    private val changedWhileLoading = HashMap<String, Any>()

    var unreadCount = 0
        private set

    /** The workspace's inbox settings and default theme, from `connected` (template 5.3). */
    var settings: JsonObject? = null
        private set

    /** Where older entries than those sent at Connect start (`GET /inbox`); null when there are none. */
    var nextCursor: String? = null
        private set

    val hasMore: Boolean get() = nextCursor != null

    /** Whether a whole list is held: from Kirora, or saved before. */
    var loaded = false
        private set

    /** `connected`: the settings, and unless nothing changed, the unread count. The entries up to `ready` are all there are. */
    fun connected(data: JsonObject) {
        val before = settings
        (data.get("inbox") as? JsonObject)?.let { settings = it }
        val unchanged = (data.get("unchanged") as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean == true
        if (!unchanged) {
            incoming = LinkedHashMap()
            changedWhileLoading.clear()
            // The list is replaced, so a page still loading for the old one is left out.
            page = null
            countStamp = ++lastStamp
            tellCount(data, countStamp)
            // Connect sends the newest 100; older pages already fetched go with the rest at `ready`.
            nextCursor = data.stringField("inboxNextCursor")
        }
        val theme = settings?.get("theme")
        if (settings != before && theme != null && !theme.isJsonNull && MessageReader.theme(theme) == null) {
            KiroraLogger.d("The workspace's inbox theme could not be read, so the default theme is used")
        }
        update(changed = !unchanged || settings != before)
    }

    /** An older page being fetched from [cursor], and what changed meanwhile, which its copies may not show. */
    class Page(val cursor: String) {
        val changes = HashMap<String, Any>()
    }

    /** A message deleted here, kept until Kirora answers; [unread]: the count goes back up with it. */
    private class Removed(var entry: InboxEntry, val stamp: Long, var unread: Boolean)

    private val removed = HashMap<String, Removed>()

    private var page: Page? = null

    /** The next older page is about to be fetched; null when there is none. */
    fun startPage(): Page? {
        if (allRead?.confirmed == true) allRead = null
        return nextCursor?.let { Page(it) }.also { page = it }
    }

    /**
     * [loading] arrived: its entries join those held, and [next] is where the page after it starts.
     * Left out when a full Connect has replaced the list since. What changed as it loaded still
     * holds. The count is Kirora's, for the whole inbox, so a page never changes it.
     */
    fun addPage(loading: Page, items: JsonArray, next: String?) {
        if (page !== loading) return
        page = null
        // Asked for since `connected`: it follows the entries still arriving, which replace the list at `ready`.
        val into = incoming ?: entries
        for (item in items) {
            val entry = (item as? JsonObject)?.let(InboxEntry::of) ?: continue
            val known = into[entry.messageId]
            val change = loading.changes[entry.messageId]
            if (known != null || change == DELETED || entry.messageId in removed) continue
            val all = allRead
            if (change != null) {
                entry.read = change as Boolean
            } else if (all != null && !entry.read) {
                // Marked read here with all the rest, before it was held.
                entry.read = true
                latestStamps[entry.messageId] = all.stamp
                all.changes.add(ReadChange(entry, all.stamp, read = true, changed = true, before = null))
            }
            into[entry.messageId] = entry
        }
        nextCursor = next
        update()
    }

    /** [loading] failed: it can be asked for again. */
    fun endPage(loading: Page) {
        if (page === loading) page = null
    }

    /** `ready`: the entries sent at Connect replace those held. What changed as they arrived still holds. */
    fun ready() {
        val arrived = incoming ?: return
        for ((messageId, change) in changedWhileLoading) {
            if (change == DELETED) arrived.remove(messageId) else arrived[messageId]?.read = change as Boolean
        }
        changedWhileLoading.clear()
        // One being deleted stays out until Kirora answers.
        for ((messageId, gone) in removed) arrived.remove(messageId)?.let { gone.entry = it }
        entries = arrived
        incoming = null
        loaded = true
        update()
    }

    /** An `inbox` event: an entry at Connect, or a new one later. */
    fun receive(data: JsonObject) {
        // A new one brings the whole inbox's count, right even when this entry isn't held.
        val counted = tellCount(data, ++lastStamp)
        val entry = InboxEntry.of(data)
        val added = entry != null && hold(entry, counted)
        if (added || counted) update()
    }

    /** Holds [entry], unless it's an old copy. True when the list shown changed. */
    private fun hold(entry: InboxEntry, counted: Boolean): Boolean {
        incoming?.let {
            it[entry.messageId] = entry
            return false
        }
        removed[entry.messageId]?.let {
            if (entry.revision > it.entry.revision) it.entry = entry
            return false
        }
        val known = entries[entry.messageId]
        if (known != null && known.revision >= entry.revision) return false
        if (known == null && !entry.read && !counted) unreadCount++
        entries[entry.messageId] = entry
        return true
    }

    /** Takes the whole inbox's `unreadCount` from [data], told at [at]; false when it has none. */
    private fun tellCount(data: JsonObject, at: Long): Boolean {
        val count = (data.get("unreadCount") as? JsonPrimitive)?.takeIf { it.isNumber } ?: return false
        unreadCount = count.asInt
        countStamp = at
        return true
    }

    /** An `inboxState` event: messages read, unread or deleted, here or on another device. */
    fun state(data: JsonObject) {
        val at = ++lastStamp
        val ids = (data.get("messageIds") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.asString }
            .orEmpty()
        val deleted = (data.get("deleted") as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean == true
        val read = (data.get("read") as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean
        for (messageId in ids) {
            latestStamps[messageId] = at
            if (deleted) {
                entries.remove(messageId)
                removed.remove(messageId)
                incoming?.remove(messageId)
                noteDuring(messageId, DELETED)
            } else if (read != null) {
                heldOrRemoved(messageId)?.read = read
                noteDuring(messageId, read)
            }
        }
        tellCount(data, at)
        update()
    }

    /** The messages not yet expired, newest first. */
    fun list(at: Long? = now()): List<InboxEntry> =
        entries.values.filter { at == null || it.expiresAt > at }.sortedByDescending { it.sentAt }

    fun snapshot(): JsonObject = JsonObject().apply {
        add("entries", JsonArray().apply { entries.values.forEach { add(it.toJson()) } })
        addProperty("unreadCount", unreadCount)
        nextCursor?.let { addProperty("nextCursor", it) }
        settings?.let { add("settings", it) }
    }

    /** What was saved before. False, changing nothing, when [snapshot] can't be read. */
    fun restore(snapshot: JsonElement?): Boolean {
        val json = snapshot as? JsonObject ?: return false
        val list = json.get("entries") as? JsonArray ?: return false
        val restored = LinkedHashMap<String, InboxEntry>()
        for (item in list) {
            val entry = (item as? JsonObject)?.let(InboxEntry::of) ?: return false
            restored[entry.messageId] = entry
        }
        entries = restored
        unreadCount = (json.get("unreadCount") as? JsonPrimitive)?.takeIf { it.isNumber }?.asInt ?: 0
        settings = json.get("settings") as? JsonObject
        nextCursor = json.stringField("nextCursor")
        loaded = true
        update()
        return true
    }

    private fun noteDuring(messageId: String, change: Any) {
        if (incoming != null) changedWhileLoading[messageId] = change
        page?.changes?.put(messageId, change)
    }

    /**
     * Expired messages go, once Kirora's time is known, and never while a full Connect's arrive.
     * Saved and told only when something [changed] or expired.
     */
    private fun update(changed: Boolean = true) {
        var gone = false
        val at = now()
        if (at != null && incoming == null) {
            val iterator = entries.values.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.expiresAt <= at) {
                    iterator.remove()
                    gone = true
                    if (!entry.read) unreadCount = maxOf(0, unreadCount - 1)
                }
            }
        }
        if (changed || gone) this.changed()
    }

    // ---- Changes made here ---------------------------------------------------------------------
    // Each change shows at once and is then sent; Kirora's answer holds the count. A change
    // that fails is undone, unless Kirora, another device or a later change has set it since.

    /** Counts changes made here, so a late answer or undo never overrides a newer one. */
    private var lastStamp = 0L
    /** The change that last set each entry. */
    private val latestStamps = HashMap<String, Long>()
    /** When Kirora last set the count: the change it answered, or a `connected` or `inboxState`. */
    private var countStamp = 0L
    /**
     * The last change made here, and those Kirora hasn't answered. Only the last one's answer sets
     * the count, and only with no other unanswered: an answer may leave out what isn't in it yet.
     */
    private var lastChange = 0L
    private val unanswered = HashSet<Long>()
    /** The last "read all" made here, while it's being sent or a page asked for before it still loads. */
    private var allRead: AllRead? = null
    /** Entries read here before, so a first read is reported once (format 15.2). */
    private val reported = HashSet<String>()

    /**
     * A change to one entry, [read] or unread, made here or by a "read all". [before]: the change
     * that set the entry until this one, which now counts as the latest. [changed]: false when it
     * asked what the entry already was. [counted]: the count included the entry then, as it
     * doesn't one being deleted.
     */
    class ReadChange(
        val entry: InboxEntry,
        val stamp: Long,
        val read: Boolean,
        val changed: Boolean,
        internal val before: Long?,
        val firstRead: Boolean = false,
        internal val counted: Boolean = true
    )

    /** Changes that failed while a newer one waited, by message and stamp: undone if that fails too. */
    private val failedReads = HashMap<Pair<String, Long>, ReadChange>()

    fun entry(messageId: String): InboxEntry? = entries[messageId]

    private fun heldOrRemoved(messageId: String): InboxEntry? = entries[messageId] ?: removed[messageId]?.entry

    /** Marks [messageId] read or unread here; null when it isn't held. */
    fun setRead(messageId: String, read: Boolean): ReadChange? {
        val entry = entries[messageId] ?: return null
        val changed = entry.read != read
        val changeStamp = ++lastStamp
        lastChange = changeStamp
        unanswered.add(changeStamp)
        val before = latestStamps[messageId]
        // The latest, even asking what an earlier one did: that one failing leaves it as it is.
        latestStamps[messageId] = changeStamp
        if (changed) {
            entry.read = read
            noteDuring(messageId, read)
            unreadCount = maxOf(0, unreadCount + if (read) -1 else 1)
        }
        // Only the first read: one that arrived read, or was made unread, was read before.
        val first = read && changed && messageId !in reported
        if (read || changed) reported.add(messageId)
        if (changed) changed()
        return ReadChange(entry, changeStamp, read, changed, before, first)
    }

    /** A "read all": what it did to each entry, and the count [before] it, which includes older ones not held. */
    class AllRead(val changes: MutableList<ReadChange>, val before: Int, val stamp: Long) {
        var confirmed = false
    }

    /** Marks every entry read here, with those being deleted, as they may come back. */
    fun setAllRead(): AllRead {
        val changeStamp = ++lastStamp
        val changes = ArrayList<ReadChange>()
        fun mark(entry: InboxEntry, counted: Boolean) {
            val before = latestStamps[entry.messageId]
            // One already read matters only while the change that made it so may still fail.
            if (entry.read && before !in unanswered) return
            changes.add(ReadChange(entry, changeStamp, read = true, changed = !entry.read, before = before, counted = counted))
            latestStamps[entry.messageId] = changeStamp
            if (!entry.read) noteDuring(entry.messageId, true)
            entry.read = true
        }
        entries.values.forEach { mark(it, counted = true) }
        removed.values.forEach {
            mark(it.entry, counted = false)
            it.unread = false
        }
        lastChange = changeStamp
        unanswered.add(changeStamp)
        val all = AllRead(changes, unreadCount, changeStamp)
        allRead = all
        unreadCount = 0
        changed()
        return all
    }

    /** Kirora marked [all] read, leaving [count] unread. */
    fun allReadDone(all: AllRead, count: Int?) {
        all.confirmed = true
        if (page == null && allRead === all) allRead = null
        counted(count, all.stamp)
    }

    /**
     * Kirora didn't mark [all] read: each entry goes back unless set since, and so does the whole
     * count from before, as most of it may be older messages not held.
     */
    fun undoAllRead(all: AllRead) {
        if (allRead === all) allRead = null
        // Each entry that goes back adds itself again.
        if (ownCount(all.stamp)) unreadCount = maxOf(0, unreadCount + all.before - all.changes.count { it.changed && it.counted })
        all.changes.forEach(::undo)
        changed()
    }

    /** Kirora refused [change]: the entry goes back, unless set since. */
    fun readFailed(change: ReadChange) {
        if (undo(change)) changed()
    }

    /**
     * Undoes [change] if it's the entry's latest, then those before it that had failed already.
     * With a newer one still waiting, it's kept for if that fails. True when the entry changed.
     */
    private fun undo(change: ReadChange): Boolean {
        val id = change.entry.messageId
        if (latestStamps[id] != change.stamp) {
            failedReads[id to change.stamp] = change
            return false
        }
        var undone = false
        var at: ReadChange? = change
        while (at != null) {
            if (at.changed && putReadBack(at)) undone = true
            val before = at.before
            if (before == null) latestStamps.remove(id) else latestStamps[id] = before
            at = before?.let { failedReads.remove(id to it) }
        }
        return undone
    }

    /** The entry as it was before [change], and the count with it. False when it has been replaced since. */
    private fun putReadBack(change: ReadChange): Boolean {
        val entry = change.entry
        val id = entry.messageId
        if (entry.read != change.read || heldOrRemoved(id) !== entry) return false
        entry.read = !change.read
        noteDuring(id, !change.read)
        if (ownCount(change.stamp)) {
            // One being deleted is counted only if it comes back.
            val gone = removed[id]
            if (gone != null) gone.unread = change.read else unreadCount = maxOf(0, unreadCount + if (change.read) 1 else -1)
        }
        return true
    }

    /** Whether the count still includes the change [changeStamp], with none from Kirora since. */
    private fun ownCount(changeStamp: Long) = countStamp < changeStamp

    /** Takes [messageId] out here until Kirora answers. Answers the change's stamp. */
    fun remove(messageId: String): Long {
        val entry = entries[messageId]
        val changeStamp = ++lastStamp
        lastChange = changeStamp
        unanswered.add(changeStamp)
        if (entry != null) {
            entries.remove(messageId)
            removed[messageId] = Removed(entry, changeStamp, unread = !entry.read)
            if (!entry.read) unreadCount = maxOf(0, unreadCount - 1)
            changed()
        }
        return changeStamp
    }

    /** Kirora deleted [messageId], as the change [changeStamp] asked. */
    fun deleted(messageId: String, changeStamp: Long) {
        answered(changeStamp)
        removed.remove(messageId)
        noteDuring(messageId, DELETED)
    }

    /**
     * Kirora refused the change [changeStamp], to delete [messageId]: it's back, read or unread as it now
     * is, unless it was deleted elsewhere meanwhile.
     */
    fun putBack(messageId: String, changeStamp: Long) {
        answered(changeStamp)
        val gone = removed[messageId]?.takeIf { it.stamp == changeStamp } ?: return
        removed.remove(messageId)
        entries[messageId] = gone.entry
        if (gone.unread && ownCount(changeStamp)) unreadCount++
        update()
    }

    /** Whether a change made here still waits for Kirora's answer, so what's held may not be what Kirora holds. */
    val unsettled: Boolean get() = unanswered.isNotEmpty()

    /** Kirora answered or refused the change [changeStamp]. */
    fun answered(changeStamp: Long) {
        unanswered.remove(changeStamp)
    }

    /** Kirora's count after the change [changeStamp], unless a newer count or change came since, or another is unanswered. */
    fun counted(count: Int?, changeStamp: Long) {
        answered(changeStamp)
        if (count == null || countStamp > changeStamp || lastChange > changeStamp || unanswered.isNotEmpty()) return
        countStamp = changeStamp
        if (count != unreadCount) {
            unreadCount = count
            changed()
        }
    }

    /**
     * When the next entry expires. Nothing while a full list is arriving: entries aren't expired
     * until `ready`, so a time already past would wake the session again and again at once.
     */
    fun nextExpiry(): Long? = if (incoming != null) null else entries.values.minOfOrNull { it.expiresAt }

    /** Expires what is due now, for the session's timer. */
    fun expire() = update(changed = false)

    private companion object {
        val DELETED = Any()
    }
}
