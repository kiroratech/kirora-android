package com.kirora.androidsdk.inapp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The unread count while changes made here wait for Kirora's answer: Kirora's last count, adjusted
 * for each of them until Kirora confirms it, by its answer or by an `inboxState` naming the message.
 */
internal class InboxCountTest {

    private var now: Long? = null

    private fun json(text: String) = JsonParser.parseString(text) as JsonObject

    private fun id(n: Int) = "10000000-0000-4000-8000-00000000000$n"

    private fun entry(n: Int, count: Int? = null, read: Boolean = false, expiresAt: String = "2099-01-01T00:00:00.000Z") = json(
        """{"delivery":{"format":"1.0","messageId":"${id(n)}","dispatchId":"88888888-8888-4888-8888-888888888888","revision":1,
        "priority":0,"expiresAt":"$expiresAt","language":"en","direction":"ltr",
        "display":{"mode":"inbox","title":"Hello","sentAt":"2026-12-20T09:00:0$n.000Z"}},"read":$read,"deletable":true}"""
    ).apply { count?.let { addProperty("unreadCount", it) } }

    /** Kirora's answer to three unread messages, 1 to 3, all held. */
    private fun threeUnread() = InAppInbox({ now }, {}).apply {
        connected(json("""{"unreadCount":3}"""))
        (1..3).forEach { receive(entry(it)) }
        ready()
    }

    private fun InAppInbox.told(n: Int, change: String, count: Int) =
        state(json("""{"messageIds":["${id(n)}"],$change,"unreadCount":$count}"""))

    @Test
    fun aCountTakenBeforeAReadWasSavedStillLeavesTheReadOut() {
        val inbox = threeUnread()
        inbox.setRead(id(1), true)
        assertEquals(2, inbox.unreadCount)
        inbox.receive(entry(4, count = 4))
        assertEquals(3, inbox.unreadCount)
    }

    @Test
    fun aReadAnsweredAndNamedInEitherOrderIsTakenOffOnce() {
        for (answerFirst in listOf(true, false)) {
            val inbox = threeUnread()
            val read = inbox.setRead(id(1), true)!!
            inbox.receive(entry(4, count = 4))
            val steps = listOf({ inbox.readDone(read, 3) }, { inbox.told(1, """"read":true,"deleted":false""", 3) })
            for (step in if (answerFirst) steps else steps.reversed()) {
                step()
                assertEquals("answer first: $answerFirst", 3, inbox.unreadCount)
            }
        }
    }

    @Test
    fun aMarkAsUnreadAndADeleteHoldAgainstAnOlderCountToo() {
        val inbox = threeUnread()
        inbox.told(1, """"read":true,"deleted":false""", 2)
        val unread = inbox.setRead(id(1), false)!!
        inbox.receive(entry(4, count = 3))
        assertEquals("marked unread", 4, inbox.unreadCount)
        inbox.readDone(unread, 4)
        assertEquals("and answered", 4, inbox.unreadCount)

        val stamp = inbox.remove(id(2))
        inbox.receive(entry(5, count = 5))
        assertEquals("deleted", 4, inbox.unreadCount)
        inbox.deleted(id(2), stamp)
        assertEquals("and answered", 4, inbox.unreadCount)
        inbox.told(2, """"deleted":true""", 4)
        assertEquals("and named", 4, inbox.unreadCount)
    }

    @Test
    fun markAllAsReadLeavesOnlyWhatCameSince() {
        val inbox = threeUnread()
        val all = inbox.setAllRead()
        assertEquals(0, inbox.unreadCount)
        inbox.receive(entry(4, count = 4))
        assertEquals("before the answer", 1, inbox.unreadCount)
        inbox.allReadDone(all, 0)
        assertEquals("answered, with no inboxState yet", 1, inbox.unreadCount)
        inbox.state(json("""{"messageIds":["${id(1)}","${id(2)}","${id(3)}"],"read":true,"deleted":false,"unreadCount":1}"""))
        assertEquals("named", 1, inbox.unreadCount)
    }

    @Test
    fun aRefusedChangeGoesBackOnTheCount() {
        val inbox = threeUnread()
        val read = inbox.setRead(id(1), true)!!
        inbox.receive(entry(4, count = 4))
        inbox.readFailed(read)
        assertEquals("read", 4, inbox.unreadCount)

        val stamp = inbox.remove(id(1))
        assertEquals(3, inbox.unreadCount)
        inbox.putBack(id(1), stamp)
        assertEquals("delete", 4, inbox.unreadCount)

        val all = inbox.setAllRead()
        inbox.undoAllRead(all)
        assertEquals("mark all as read", 4, inbox.unreadCount)
    }

    @Test
    fun aReconnectTakesAnUnansweredReadOffOnce() {
        for (counted in listOf(true, false)) for (answerFirst in listOf(true, false)) {
            val inbox = threeUnread()
            val read = inbox.setRead(id(1), true)!!
            inbox.connected(json("""{"unreadCount":${if (counted) 2 else 3}}"""))
            if (answerFirst) inbox.readDone(read, 2)
            if (answerFirst && counted) assertEquals("before the message's entry", 2, inbox.unreadCount)
            (1..3).forEach { inbox.receive(entry(it, read = counted && it == 1)) }
            inbox.ready()
            val case = "counted: $counted, answer first: $answerFirst"
            assertEquals(case, 2, inbox.unreadCount)
            if (!answerFirst) inbox.readDone(read, 2)
            assertEquals(case, 2, inbox.unreadCount)
            assertEquals(case, true, inbox.entry(id(1))!!.read)
        }
    }

    @Test
    fun aReconnectTakesAnyUnansweredChangeOffOnce() {
        // Each done by Kirora before a Connect that sends only the newest message, 3.
        val changes: Map<String, (InAppInbox) -> Pair<Int, () -> Unit>> = mapOf(
            "a delete" to { inbox -> inbox.remove(id(3)).let { stamp -> 2 to { inbox.deleted(id(3), stamp) } } },
            "mark all as read" to { inbox -> inbox.setAllRead().let { all -> 0 to { inbox.allReadDone(all, 0) } } },
            "a read too old to be sent" to { inbox -> inbox.setRead(id(1), true)!!.let { read -> 2 to { inbox.readDone(read, 2) } } },
            "a delete too old to be sent" to { inbox -> inbox.remove(id(1)).let { stamp -> 2 to { inbox.deleted(id(1), stamp) } } }
        )
        for ((name, change) in changes) for (answerFirst in listOf(true, false)) {
            val inbox = threeUnread()
            val (left, answer) = change(inbox)
            inbox.connected(json("""{"unreadCount":$left,"inboxNextCursor":"c1"}"""))
            if (answerFirst) answer()
            val newest = if (name == "a delete") 2 else 3
            inbox.receive(entry(newest, read = name == "mark all as read"))
            inbox.ready()
            assertEquals("$name, answer first: $answerFirst, connected", left, inbox.unreadCount)
            if (!answerFirst) answer()
            assertEquals("$name, answer first: $answerFirst, answered", left, inbox.unreadCount)
        }
    }

    @Test
    fun markAllAsReadDuringAReconnectCoversItsMessagesButNoneThatCameSince() {
        val inbox = threeUnread()
        inbox.connected(json("""{"unreadCount":4}"""))
        val all = inbox.setAllRead()
        (1..4).forEach { inbox.receive(entry(it)) }
        inbox.receive(entry(5, count = 5))
        inbox.ready()
        assertEquals(listOf(id(5)), inbox.list().filter { !it.read }.map { it.messageId })
        assertEquals(1, inbox.unreadCount)
        inbox.allReadDone(all, 0)
        assertEquals("answered", 1, inbox.unreadCount)
    }

    @Test
    fun aLateMarkAllAsReadLeavesAMessageMarkedUnreadSince() {
        for (reconnects in listOf(true, false)) {
            val inbox = threeUnread()
            val all = inbox.setAllRead()
            val unread = inbox.setRead(id(1), false)!!
            inbox.readDone(unread, 1)
            if (reconnects) {
                inbox.connected(json("""{"unreadCount":1}"""))
                (1..3).forEach { inbox.receive(entry(it, read = it != 1)) }
                inbox.ready()
            }
            inbox.allReadDone(all, 0)
            assertEquals("reconnects: $reconnects", false, inbox.entry(id(1))!!.read)
            assertEquals("reconnects: $reconnects", 1, inbox.unreadCount)
        }
    }

    @Test
    fun anExpiredMessageIsTakenOffOnce() {
        val expiry = "2030-01-01T00:00:00.000Z"
        val after = java.time.Instant.parse("2030-01-02T00:00:00Z").toEpochMilli()
        fun InAppInbox.withExpiring() = apply { receive(entry(4, count = 4, expiresAt = expiry)) }

        now = 0
        val listed = threeUnread().withExpiring()
        now = after
        // Still in the list as Kirora's count comes, which leaves it out already.
        listed.receive(entry(5, count = 4))
        assertEquals("expired before the count came", 4, listed.unreadCount)

        for (refused in listOf(true, false)) {
            now = 0
            val inbox = threeUnread().withExpiring()
            val read = inbox.setRead(id(4), true)!!
            assertEquals(3, inbox.unreadCount)
            now = after
            inbox.expire()
            assertEquals("expired with its read unanswered", 3, inbox.unreadCount)
            if (refused) inbox.readFailed(read) else inbox.readDone(read, null)
            assertEquals("refused: $refused", 3, inbox.unreadCount)
        }

        now = 0
        val inbox = threeUnread().withExpiring()
        val deleting = inbox.remove(id(4))
        now = after
        inbox.receive(entry(5, count = 4))
        assertEquals("expired with its delete unanswered", 4, inbox.unreadCount)
        inbox.putBack(id(4), deleting)
        assertEquals("and refused", 4, inbox.unreadCount)
    }

    @Test
    fun theCountNeverGoesBelowZero() {
        val inbox = threeUnread()
        (1..3).forEach { inbox.setRead(id(it), true) }
        inbox.state(json("""{"messageIds":[],"unreadCount":1}"""))
        assertEquals(0, inbox.unreadCount)
    }

    /**
     * Kirora, with its stream and answers each taking their own time. [simple]: no other device, and
     * no message changed again while its last change is on its way, so what's shown is known at each step.
     * [sentAtConnect]: only the newest are.
     */
    private inner class Server(seed: Int, val simple: Boolean, val sentAtConnect: Int = 100) {
        val random = kotlin.random.Random(seed)
        val inbox = InAppInbox({ null }, {})
        /** Read or not, by message. */
        val held = sortedMapOf<Int, Boolean>()
        val stream = ArrayDeque<() -> Unit>()
        /** The messages named by each `inboxState` still on its way. */
        val naming = ArrayDeque<List<Int>>()
        var next = 1
        private var connecting = false

        /** A change made on the device: [wish] is read, unread, or null for deleted, of each of [on]. */
        inner class Call(val on: Set<Int>, val all: Boolean, val wish: Boolean?, val done: (Int) -> Unit, val refuse: () -> Unit) {
            var refused: Boolean? = null
            var count = 0
        }
        val calls = ArrayList<Call>()

        fun unread() = held.values.count { !it }

        fun apply(on: Collection<Int>, wish: Boolean?) {
            val hit = on.filter { it in held }
            hit.forEach { if (wish == null) held.remove(it) else held[it] = wish }
            val names = hit.joinToString(",") { "\"${id(it)}\"" }
            val told = json("""{"messageIds":[$names],"read":${wish ?: true},"deleted":${wish == null},"unreadCount":${unread()}}""")
            naming.add(hit)
            stream.add {
                naming.removeFirst()
                inbox.state(told)
            }
        }

        fun connect() {
            stream.clear()
            naming.clear()
            val cursor = if (held.size > sentAtConnect) ""","inboxNextCursor":"c1"""" else ""
            val told = json("""{"unreadCount":${unread()}$cursor}""")
            connecting = true
            stream.add { inbox.connected(told) }
            held.entries.toList().takeLast(sentAtConnect).forEach { (n, read) -> stream.add { inbox.receive(entry(n, read = read)) } }
            stream.add {
                connecting = false
                inbox.ready()
            }
        }

        fun change() {
            val free = inbox.list().map { it.messageId.takeLast(1).toInt() }.filter { n -> !simple || (calls.none { n in it.on } && naming.none { n in it }) }
            if (simple && calls.any { it.all }) return
            if (random.nextInt(5) == 0 && (!simple || (calls.isEmpty() && naming.isEmpty() && !connecting))) {
                val on = inbox.list().map { it.messageId.takeLast(1).toInt() }.toSet()
                val all = inbox.setAllRead()
                calls.add(Call(on, true, true, { inbox.allReadDone(all, it) }, { inbox.undoAllRead(all) }))
                return
            }
            val n = free.randomOrNull(random) ?: return
            if (random.nextInt(4) == 0) {
                val stamp = inbox.remove(id(n))
                calls.add(Call(setOf(n), false, null, { inbox.deleted(id(n), stamp) }, { inbox.putBack(id(n), stamp) }))
            } else {
                val wish = if (simple) !inbox.entry(id(n))!!.read else random.nextBoolean()
                val change = inbox.setRead(id(n), wish)!!
                calls.add(Call(setOf(n), false, wish, { inbox.readDone(change, it) }, { inbox.readFailed(change) }))
            }
        }

        fun reach() {
            val call = calls.firstOrNull { it.refused == null } ?: return
            // One Kirora no longer has: 404, which refuses a read or unread, and is as good as done for a delete.
            val missing = !call.all && call.on.none { it in held }
            call.refused = if (missing) call.wish != null else random.nextInt(4) == 0
            if (call.refused == false) apply(if (call.all) held.keys.toList() else call.on, call.wish)
            call.count = unread()
        }

        fun answer() {
            val call = calls.filter { it.refused != null }.randomOrNull(random) ?: return
            calls.remove(call)
            if (call.refused == true) call.refuse() else call.done(call.count)
        }

        fun step() {
            when (random.nextInt(if (simple) 9 else 10)) {
                0 -> if (next <= 9) {
                    val n = next++
                    held[n] = false
                    val told = entry(n, count = unread())
                    stream.add { inbox.receive(told) }
                }
                1 -> if (random.nextInt(3) == 0) connect()
                2, 3 -> change()
                4, 5 -> reach()
                6 -> answer()
                7, 8 -> stream.removeFirstOrNull()?.invoke()
                // Another device. Not to a message being changed here: a Connect can't show which came last.
                9 -> held.keys.filter { n -> calls.none { it.all || n in it.on } }.randomOrNull(random)?.let { apply(listOf(it), listOf(true, false, null).random(random)) }
            }
        }

        /** What Kirora holds, with each change that hasn't taken effect there. */
        fun expected(): Int {
            val shown = held.toMutableMap()
            for (call in calls) if (call.refused != false) call.on.forEach { if (it in shown) if (call.wish == null) shown.remove(it) else shown[it] = call.wish }
            return shown.values.count { !it }
        }
    }

    @Test
    fun whateverTheOrderTheCountIsKirorasWithWhatItHasntDone() {
        for (simple in listOf(true, false)) for (sentAtConnect in listOf(100, 2)) for (seed in 1..1000) Server(seed, simple, sentAtConnect).run {
            val case = "simple: $simple, sent at Connect: $sentAtConnect, seed: $seed"
            val all = sentAtConnect == 100
            repeat(3) { held[next++] = false }
            connect()
            while (stream.isNotEmpty()) stream.removeFirst()()
            repeat(40) {
                step()
                assertEquals("$case, below 0", true, inbox.unreadCount >= 0)
                if (simple && all && stream.isEmpty()) assertEquals("$case, step $it", expected(), inbox.unreadCount)
            }
            while (calls.isNotEmpty() || stream.isNotEmpty()) when (random.nextInt(3)) {
                0 -> reach()
                1 -> answer()
                else -> stream.removeFirstOrNull()?.invoke()
            }
            assertEquals("$case, at the end", unread(), inbox.unreadCount)
            val shown = inbox.list().associate { it.messageId to it.read }
            assertEquals("$case, the messages", held.map { id(it.key) to it.value }.filter { all || it.first in shown }.toMap(), shown)
        }
    }
}
