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

    /** Kirora's count of the whole inbox, without the changes made here that it hasn't confirmed. */
    private var count = 0

    /** Unread in the whole inbox: Kirora's count, adjusted for each change made here that it hasn't confirmed. */
    val unreadCount: Int
        get() {
            // Those not held are read too, so what's left is what came since.
            if (readingAll > 0) return entries.values.count { !it.read }
            var shown = count
            for ((messageId, held) in confirmed) shown += (entries[messageId]?.unread ?: 0) - held.unread
            return maxOf(0, shown)
        }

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
            // Answered before this Connect, so what it sends has them in it.
            for ((messageId, answered) in answeredWhileLoading) {
                val (stamp, change) = answered
                if (change is Boolean) confirm(messageId, change, stamp)
            }
            answeredWhileLoading.clear()
            // The list is replaced, so a page still loading for the old one is left out.
            page = null
            connectedAt = ++lastStamp
            tellCount(data, connectedAt)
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

    /** A message deleted here, kept until Kirora answers. [tooOld]: a full Connect since didn't send it; its page will. */
    private class Removed(var entry: InboxEntry, val stamp: Long, var tooOld: Boolean = false)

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
            if (known != null || change == DELETED) continue
            val held = confirmed[entry.messageId]
            if (change != null) {
                entry.read = change as Boolean
            } else if (held != null) {
                // A change still unanswered shows over a copy made before it.
                held.copied(entry.read)
                held.unknown = false
                entry.read = held.lastWish()?.value ?: entry.read
            } else {
                readWithAll(entry)
            }
            // One being deleted stays out until Kirora answers.
            val gone = removed[entry.messageId]
            if (gone == null) {
                into[entry.messageId] = entry
            } else {
                gone.entry = entry
                gone.tooOld = false
            }
        }
        nextCursor = next
        update()
    }

    /** Marks [entry] read with all the rest, if they were before it was held. */
    private fun readWithAll(entry: InboxEntry) {
        val all = allRead ?: return
        if (entry.read) return
        if (!all.confirmed) {
            claim(entry, all.stamp, wish = true)
            all.messageIds.add(entry.messageId)
        }
        entry.read = true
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
        allRead?.takeIf { it.stamp > connectedAt }?.let {
            for ((messageId, entry) in arrived) {
                // Not one that came after it.
                if (messageId !in changedWhileLoading && (latestStamps[messageId] ?: 0) < it.stamp) readWithAll(entry)
            }
        }
        if (allRead?.confirmed == true && page == null) allRead = null
        // A change still unanswered shows over a copy made before it.
        for ((messageId, held) in confirmed) {
            if (messageId !in changedWhileLoading) arrived[messageId]?.let { it.read = held.lastWish()?.value ?: it.read }
        }
        changedWhileLoading.clear()
        answeredWhileLoading.clear()
        // One Kirora would have sent, had it still been there: its count leaves it out already. One
        // too old to be sent no longer adjusts the count: an `inboxState` follows if the count lacks it.
        val oldest = if (hasMore) arrived.values.minOfOrNull { it.sentAt } ?: Long.MAX_VALUE else Long.MIN_VALUE
        for ((messageId, held) in confirmed) {
            if (messageId in arrived) continue
            // Null once an earlier Connect left it out, as too old.
            val sentAt = heldOrRemoved(messageId)?.sentAt
            if (!hasMore || (sentAt != null && sentAt > oldest)) {
                held.gone = true
            } else {
                removed[messageId]?.tooOld = true
                if (held.at < connectedAt) held.unknown = true
            }
        }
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
        val messageId = entry.messageId
        incoming?.let {
            if (counted) {
                confirm(messageId, entry.read, lastStamp)
                latestStamps[messageId] = lastStamp
            } else {
                // One sent at Connect is as old as the Connect's count. A change still unanswered
                // may not be in either, so its answer still counts: `at` stays as it was.
                val held = confirmed[messageId]?.takeIf { held -> held.at < connectedAt }
                val answered = answeredWhileLoading.remove(messageId)
                held?.copied(entry.read)
                if (answered != null && answered.first > (held?.at ?: 0)) settle(entry, held, answered)
            }
            it[messageId] = entry
            return false
        }
        val known = heldOrRemoved(messageId)
        val before = confirmed[messageId]?.unread ?: known?.unread ?: 0
        confirm(messageId, entry.read, lastStamp)
        if (known != null && known.revision >= entry.revision) return false
        if (!counted) count += entry.unread - before
        latestStamps[messageId] = lastStamp
        removed[messageId]?.let {
            it.entry = entry
            return false
        }
        entries[messageId] = entry
        return true
    }

    /**
     * Kirora [answered] a change to [entry] before the full Connect's copy of it came. The copy shows
     * whether the Connect's count had the change in it already.
     */
    private fun settle(entry: InboxEntry, held: Confirmed?, answered: Pair<Long, Any>) {
        val (stamp, change) = answered
        val before = entry.unread
        if (change is Boolean) {
            entry.read = change
            held?.read = change
            // Changes made before it don't matter any more.
            held?.at = stamp
        }
        val after = if (change == DELETED) 0 else entry.unread
        if (countStamp == connectedAt) count += after - before
    }

    /** Takes the whole inbox's `unreadCount` from [data], told at [at]; false when it has none. */
    private fun tellCount(data: JsonObject, at: Long): Boolean {
        val told = (data.get("unreadCount") as? JsonPrimitive)?.takeIf { it.isNumber } ?: return false
        setCount(told.asInt, at)
        return true
    }

    /** Kirora's count, told at [at]. It leaves out what has expired, so that goes first. True when any did. */
    private fun setCount(told: Int, at: Long): Boolean {
        val gone = dropExpired()
        count = told
        countStamp = at
        return gone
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
                confirmed[messageId]?.gone = true
                noteDuring(messageId, DELETED)
            } else if (read != null) {
                heldOrRemoved(messageId)?.read = read
                confirm(messageId, read, at)
                confirmed[messageId]?.unknown = false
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
        count = (json.get("unreadCount") as? JsonPrimitive)?.takeIf { it.isNumber }?.asInt ?: 0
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
        val gone = dropExpired()
        if (changed || gone) this.changed()
    }

    /** Takes out the expired messages, and off the count. True when there were any. */
    private fun dropExpired(): Boolean {
        val at = now()
        if (at == null || incoming != null) return false
        // One being deleted doesn't come back, whatever Kirora answers.
        for ((messageId, deleting) in removed) {
            val held = confirmed[messageId] ?: continue
            if (deleting.entry.expiresAt > at || held.gone) continue
            count = maxOf(0, count - held.unread)
            held.gone = true
        }
        return entries.values.removeAll { entry ->
            val expired = entry.expiresAt <= at
            if (expired) {
                val held = confirmed[entry.messageId]
                count = maxOf(0, count - (held?.unread ?: entry.unread))
                held?.gone = true
            }
            expired
        }
    }

    // ---- Changes made here ---------------------------------------------------------------------
    // Each change shows at once and is then sent. Until Kirora confirms it, by its answer or by an
    // `inboxState` naming the message, it only adjusts Kirora's count. One that's refused is undone,
    // unless Kirora, another device or a later change has set the message since.

    /**
     * A message as Kirora is known to hold it, as of [at], while changes made here to it are
     * unanswered: [wishes], by stamp, read or unread, or null to delete it. [gone]: Kirora no longer has it.
     */
    private class Confirmed(var read: Boolean, var at: Long) {
        var gone = false
        /** Too old for the last full Connect to send, so its count may have the changes in it already. */
        var unknown = false
        val wishes = java.util.TreeMap<Long, Boolean?>()

        /** The last change to read or unread that Kirora hasn't been heard from since. */
        fun lastWish(): Map.Entry<Long, Boolean?>? = wishes.tailMap(at, false).entries.lastOrNull { it.value != null }

        /**
         * Kirora sent a copy of it, [read] or not. It's as the last change asking for that left it,
         * so answers still to come to that one and those before it change nothing, in whatever order.
         */
        fun copied(read: Boolean) {
            this.read = read
            wishes.tailMap(at, false).entries.lastOrNull { it.value == read }?.let { at = it.key }
        }

        /** What it adds to Kirora's count. */
        val unread: Int get() = if (read || gone || unknown) 0 else 1
    }

    private val confirmed = HashMap<String, Confirmed>()

    private val InboxEntry.unread: Int get() = if (read) 0 else 1

    /** Orders what is done here and what Kirora tells, so a late answer or undo never overrides a newer one. */
    private var lastStamp = 0L
    /** What last set each entry. */
    private val latestStamps = HashMap<String, Long>()
    /** When Kirora last gave the count. */
    private var countStamp = 0L
    /** When the last full Connect began. */
    private var connectedAt = 0L
    /** The last change to each message made before a full Connect and answered before its copy came: its stamp, and read, unread or deleted. */
    private val answeredWhileLoading = HashMap<String, Pair<Long, Any>>()
    /**
     * The last change made here, and those Kirora hasn't answered. Only the last one's answer sets
     * the count, and only with no other unanswered: an answer may leave out what isn't in it yet.
     */
    private var lastChange = 0L
    private val unanswered = HashSet<Long>()
    /** The last "read all" made here, while it's being sent or a list asked for before it still loads. */
    private var allRead: AllRead? = null
    /** How many "read all" are unanswered. */
    private var readingAll = 0
    /** Entries read here before, so a first read is reported once (format 15.2). */
    private val reported = HashSet<String>()

    /** [entry] marked [read] or unread here. [firstRead]: for the first time. */
    class ReadChange(val entry: InboxEntry, val read: Boolean, internal val stamp: Long, val firstRead: Boolean)

    /** Every message marked read here: those held, by [messageIds]. */
    class AllRead(internal val stamp: Long) {
        internal val messageIds = ArrayList<String>()
        internal var confirmed = false
    }

    fun entry(messageId: String): InboxEntry? = entries[messageId]

    private fun heldOrRemoved(messageId: String): InboxEntry? = entries[messageId] ?: removed[messageId]?.entry

    /** Every entry, with those being deleted, as they may come back. */
    private fun heldAndRemoved(): List<InboxEntry> = entries.values + removed.values.map { it.entry }

    private fun startChange(): Long = (++lastStamp).also {
        lastChange = it
        unanswered.add(it)
    }

    /** Notes the change [stamp] to [entry], which must still be as it was before it. [wish]: read or unread, or null to delete it. */
    private fun claim(entry: InboxEntry, stamp: Long, wish: Boolean?) {
        val messageId = entry.messageId
        // A full Connect's copy, once here, is newer than the one shown.
        val read = incoming?.get(messageId)?.read ?: entry.read
        confirmed.getOrPut(messageId) { Confirmed(read, latestStamps[messageId] ?: 0) }.wishes[stamp] = wish
        // The latest, even asking what an earlier one did: that one failing leaves it as it is.
        if (wish != null) latestStamps[messageId] = stamp
    }

    /** The change [stamp] to [messageId] is answered. */
    private fun release(messageId: String, stamp: Long) {
        val held = confirmed[messageId] ?: return
        held.wishes.remove(stamp)
        if (held.wishes.isEmpty()) confirmed.remove(messageId)
    }

    /** Kirora holds [messageId] as [read], as of [at], unless heard since. True when that changes its count. */
    private fun confirm(messageId: String, read: Boolean, at: Long): Boolean {
        val held = confirmed[messageId]?.takeIf { at > it.at } ?: return false
        val changes = held.read != read && !held.gone && !held.unknown
        held.read = read
        held.at = at
        return changes
    }

    /**
     * Whether a full Connect that began after the change [stamp] has still to send its copy of
     * [messageId]. If so, [change] is kept until it comes: only the copy tells if the count has it.
     */
    private fun waitsForCopy(messageId: String, stamp: Long, change: Any): Boolean {
        val loading = incoming ?: return false
        if (stamp > connectedAt || messageId in loading) return false
        // Named by an `inboxState` since: its count has it.
        if (messageId in changedWhileLoading) return true
        // Only the last one answered counts: the answer to one before it may come later.
        val known = maxOf(answeredWhileLoading[messageId]?.first ?: 0, confirmed[messageId]?.at ?: 0)
        if (stamp > known) answeredWhileLoading[messageId] = stamp to change
        return true
    }

    /** Marks [messageId] read or unread here; null when it isn't held. */
    fun setRead(messageId: String, read: Boolean): ReadChange? {
        val entry = entries[messageId] ?: return null
        val changed = entry.read != read
        val stamp = startChange()
        claim(entry, stamp, read)
        // Only the first read: one that arrived read, or was made unread, was read before.
        val first = read && changed && messageId !in reported
        if (read || changed) reported.add(messageId)
        if (changed) {
            entry.read = read
            noteDuring(messageId, read)
            changed()
        }
        return ReadChange(entry, read, stamp, first)
    }

    /** Kirora made [change], leaving [told] unread. */
    fun readDone(change: ReadChange, told: Int?) {
        val shown = unreadCount
        val messageId = change.entry.messageId
        if (!waitsForCopy(messageId, change.stamp, change.read) && confirm(messageId, change.read, change.stamp)) {
            count += if (change.read) -1 else 1
        }
        release(messageId, change.stamp)
        answered(change.stamp, told, shown)
    }

    /** Kirora refused [change]: the entry goes back, unless set since. */
    fun readFailed(change: ReadChange) {
        unanswered.remove(change.stamp)
        if (undo(change.entry.messageId, change.stamp)) changed()
    }

    /** Marks every entry read here. */
    fun setAllRead(): AllRead {
        val all = AllRead(startChange())
        for (entry in heldAndRemoved()) {
            // Those already read too: a change still unanswered may have made them so.
            claim(entry, all.stamp, wish = true)
            all.messageIds.add(entry.messageId)
            if (!entry.read) noteDuring(entry.messageId, true)
            entry.read = true
        }
        allRead = all
        readingAll++
        changed()
        return all
    }

    /** Kirora marked [all] read, leaving [told] unread. */
    fun allReadDone(all: AllRead, told: Int?) {
        val shown = unreadCount
        readingAll--
        all.confirmed = true
        if (page == null && incoming == null && allRead === all) allRead = null
        val changed = all.messageIds.count { !waitsForCopy(it, all.stamp, true) && confirm(it, true, all.stamp) }
        // What's left is what came since, even if a count told meanwhile was taken before this.
        // A full Connect's count since may be of more than is held: only those held come off it.
        if (connectedAt < all.stamp) {
            count = heldAndRemoved().sumOf { confirmed[it.messageId]?.unread ?: it.unread } +
                confirmed.entries.sumOf { (messageId, held) -> if (heldOrRemoved(messageId) == null) held.unread else 0 }
        } else {
            count -= changed
        }
        all.messageIds.forEach { release(it, all.stamp) }
        answered(all.stamp, told, shown)
    }

    /** Kirora didn't mark [all] read: each entry goes back unless set since, and the count with them. */
    fun undoAllRead(all: AllRead) {
        unanswered.remove(all.stamp)
        readingAll--
        if (allRead === all) allRead = null
        all.messageIds.forEach { undo(it, all.stamp) }
        changed()
    }

    /**
     * The change [stamp] to [messageId] was refused. If it's what last set the entry, that goes back
     * to the change before it still unanswered, or to what Kirora holds. True when the entry changed.
     */
    private fun undo(messageId: String, stamp: Long): Boolean {
        val held = confirmed[messageId] ?: return false
        release(messageId, stamp)
        val entry = heldOrRemoved(messageId) ?: return false
        if (latestStamps[messageId] != stamp) return false
        val read = latestRead(messageId, held)
        // Nothing to keep over a full Connect's copy but an earlier change, which `ready` puts back.
        changedWhileLoading.remove(messageId)
        if (entry.read == read) return false
        entry.read = read
        page?.changes?.put(messageId, read)
        return true
    }

    /** Read or unread as the last change still unanswered asks, or as Kirora holds it. */
    private fun latestRead(messageId: String, held: Confirmed): Boolean {
        val wish = held.lastWish()
        latestStamps[messageId] = wish?.key ?: held.at
        return wish?.value ?: held.read
    }

    /** Takes [messageId] out here until Kirora answers. Answers the change's stamp. */
    fun remove(messageId: String): Long {
        val stamp = startChange()
        val entry = entries[messageId] ?: return stamp
        claim(entry, stamp, wish = null)
        entries.remove(messageId)
        removed[messageId] = Removed(entry, stamp)
        changed()
        return stamp
    }

    /** Kirora deleted [messageId], as the change [stamp] asked. */
    fun deleted(messageId: String, stamp: Long) {
        val shown = unreadCount
        if (!waitsForCopy(messageId, stamp, DELETED)) {
            confirmed[messageId]?.let {
                count -= it.unread
                it.gone = true
            }
        }
        release(messageId, stamp)
        removed.remove(messageId)
        noteDuring(messageId, DELETED)
        answered(stamp, told = null, shown)
    }

    /**
     * Kirora refused the change [stamp], to delete [messageId]: it's back, read or unread as it now
     * is, unless it was deleted elsewhere meanwhile.
     */
    fun putBack(messageId: String, stamp: Long) {
        unanswered.remove(stamp)
        val held = confirmed[messageId]
        release(messageId, stamp)
        val back = removed[messageId]?.takeIf { it.stamp == stamp } ?: return
        removed.remove(messageId)
        if (held == null || held.gone || back.tooOld) return
        val entry = back.entry
        entry.read = latestRead(messageId, held)
        entries[messageId] = entry
        update()
    }

    /** Whether a change made here still waits for Kirora's answer, so what's held may not be what Kirora holds. */
    val unsettled: Boolean get() = unanswered.isNotEmpty()

    /**
     * Kirora answered the change [stamp] with its count, [told]. That holds unless a newer count or
     * change came since, or another is unanswered. [shown]: the count shown until now.
     */
    private fun answered(stamp: Long, told: Int?, shown: Int) {
        unanswered.remove(stamp)
        val latest = stamp == lastChange && countStamp < stamp && unanswered.isEmpty()
        val gone = told != null && latest && setCount(told, stamp)
        if (gone || unreadCount != shown) changed()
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
