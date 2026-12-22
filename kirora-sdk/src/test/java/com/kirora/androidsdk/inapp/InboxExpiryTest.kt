package com.kirora.androidsdk.inapp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The inbox's expiry while a full list arrives at Connect. */
internal class InboxExpiryTest {

    private var now: Long? = null
    private val inbox = InAppInbox({ now }, {})

    private fun entry(messageId: String, expiresAt: String): JsonObject = JsonParser.parseString(
        """{"delivery":{"format":"1.0","messageId":"$messageId","dispatchId":"88888888-8888-4888-8888-888888888888","revision":1,
        "priority":0,"expiresAt":"$expiresAt","language":"en","direction":"ltr",
        "display":{"mode":"inbox","title":"Hello","sentAt":"2026-12-20T09:00:00.000Z"}},"read":false,"deletable":true}"""
    ) as JsonObject

    private fun connect() = inbox.connected(JsonParser.parseString("""{"unreadCount":1}""") as JsonObject)

    @Test
    fun nothingIsTimedWhileAFullListArrives() {
        connect()
        inbox.receive(entry("a", "2026-12-20T10:00:00.000Z"))
        inbox.ready()
        // Past the entry's expiry, a new Connect begins: the entry stays until ready, and no
        // expiry is timed meanwhile, so the session isn't woken again and again at once.
        now = IsoTime.parse("2026-12-20T11:00:00Z")
        connect()
        assertNull(inbox.nextExpiry())
        inbox.receive(entry("b", "2026-12-20T12:00:00.000Z"))
        inbox.ready()
        assertEquals(IsoTime.parse("2026-12-20T12:00:00Z"), inbox.nextExpiry())
    }

    private fun ready(vararg ids: String) {
        connect()
        ids.forEach { inbox.receive(entry(it, "2099-01-01T00:00:00.000Z")) }
        inbox.ready()
    }

    @Test
    fun aPageLoadingDuringReadAllArrivesRead() {
        connect()
        inbox.connected(JsonParser.parseString("""{"unreadCount":5,"inboxNextCursor":"c1"}""") as JsonObject)
        inbox.ready()
        val page = inbox.startPage()!!
        val all = inbox.setAllRead()
        inbox.allReadDone(all, 0)
        inbox.addPage(page, com.google.gson.JsonArray().apply { add(entry("33333333-3333-4333-8333-333333333333", "2099-01-01T00:00:00.000Z")) }, null)
        assertTrue(inbox.list(null).single().read)
        assertEquals(0, inbox.unreadCount)
    }

    @Test
    fun anOlderReadThatFailsLeavesTheNewerOneAskingTheSame() {
        ready("11111111-1111-4111-8111-111111111111")
        val id = "11111111-1111-4111-8111-111111111111"
        val older = inbox.setRead(id, true)!!
        val newer = inbox.setRead(id, true)!!
        inbox.readFailed(older)
        assertTrue("the newer one may still save it", inbox.entry(id)!!.read)
        inbox.counted(0, newer.stamp)
        assertTrue(inbox.entry(id)!!.read)
        // Both failing puts it back.
        val a = inbox.setRead(id, false)!!
        val b = inbox.setRead(id, false)!!
        inbox.readFailed(a)
        inbox.readFailed(b)
        assertTrue(inbox.entry(id)!!.read)
    }

    @Test
    fun aRefusedReadAllPutsBackAPagesMessagesAndLeavesTheRestOfThePageUnread() {
        connect()
        inbox.connected(JsonParser.parseString("""{"unreadCount":5,"inboxNextCursor":"c1"}""") as JsonObject)
        inbox.ready()
        val page = inbox.startPage()!!
        val all = inbox.setAllRead()
        inbox.addPage(page, com.google.gson.JsonArray().apply { add(entry("33333333-3333-4333-8333-333333333333", "2099-01-01T00:00:00.000Z")) }, "c2")
        assertTrue(inbox.list(null).single().read)
        inbox.undoAllRead(all)
        assertTrue(!inbox.list(null).single().read)
        assertEquals(5, inbox.unreadCount)
        val next = inbox.startPage()!!
        inbox.addPage(next, com.google.gson.JsonArray().apply { add(entry("44444444-4444-4444-8444-444444444444", "2099-01-01T00:00:00.000Z")) }, null)
        assertTrue(inbox.list(null).none { it.read })
    }
}
