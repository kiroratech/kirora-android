package com.kirora.androidsdk.inapp.ui

import com.google.gson.JsonObject
import com.kirora.androidsdk.inapp.InAppDelivery

/**
 * Each delivery's delay: the time counted (ms) and since when, whether its event came, and
 * whether it was displayed, after which it's ready wherever its rules match (format 4.5).
 * Counted only while the app is visible, as elapsed time, never by the device clock.
 */
internal class DeliveryTiming {
    private class Clock(var counted: Long = 0L, var since: Long? = null, var triggered: Boolean = false, var displayed: Boolean = false)

    private val clocks = HashMap<String, Clock>()

    /** Wait in ms until ready: 0 now, [Long.MAX_VALUE] until something happens. */
    @Synchronized
    fun readyIn(delivery: InAppDelivery, onPage: Boolean, now: Long, visible: Boolean): Long {
        val delay = delivery.message.display.delayMs
        val trigger = delivery.message.trigger
        var clock = clocks[delivery.messageId]
        if (clock?.displayed == true) return if (onPage) 0L else Long.MAX_VALUE
        if (trigger == null && delay == null) return if (onPage) 0L else Long.MAX_VALUE
        if (trigger != null) {
            // Its delay counts on any screen once triggered, but it shows only where its rules match.
            if (clock?.triggered != true) return Long.MAX_VALUE
        } else if (!onPage) {
            // Without a trigger, a screen that doesn't match starts the count again.
            clocks.remove(delivery.messageId)
            return Long.MAX_VALUE
        }
        if (clock == null) {
            clock = Clock()
            clocks[delivery.messageId] = clock
        }
        if (clock.since == null && visible) clock.since = now
        val counted = clock.counted + (clock.since?.let { now - it } ?: 0L)
        val left = maxOf((delay ?: 0L) - counted, 0L)
        return if (left == 0L && !onPage) Long.MAX_VALUE else if (!visible && left > 0) Long.MAX_VALUE else left
    }

    /** Its event came: true when that's news. */
    @Synchronized
    fun trigger(messageId: String, now: Long, visible: Boolean): Boolean {
        if (clocks[messageId]?.triggered == true) return false
        clocks[messageId] = Clock(triggered = true, since = if (visible) now else null)
        return true
    }

    @Synchronized
    fun displayed(messageId: String) {
        clocks.getOrPut(messageId) { Clock() }.displayed = true
    }

    @Synchronized
    fun visible(visible: Boolean, now: Long) {
        for (clock in clocks.values) {
            if (visible) {
                if (clock.since == null) clock.since = now
            } else {
                clock.since?.let { clock.counted += now - it }
                clock.since = null
            }
        }
    }

    @Synchronized
    fun clear() = clocks.clear()

    /** Ids and counts only, as the web keeps them (format 4.5): a clock's start means nothing after a relaunch. */
    @Synchronized
    fun snapshot(now: Long): JsonObject? {
        if (clocks.isEmpty()) return null
        return JsonObject().apply {
            for ((id, clock) in clocks) {
                add(id, JsonObject().apply {
                    addProperty("counted", clock.counted + (clock.since?.let { now - it } ?: 0L))
                    if (clock.triggered) addProperty("triggered", true)
                    if (clock.displayed) addProperty("displayed", true)
                })
            }
        }
    }

    /** What an earlier run of the same visit counted; a clock this run already has wins. */
    @Synchronized
    fun restore(saved: JsonObject) {
        for ((id, value) in saved.entrySet()) {
            val clock = value as? JsonObject ?: continue
            val counted = clock.get("counted")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong ?: continue
            if (counted < 0 || id in clocks) continue
            clocks[id] = Clock(
                counted = counted,
                triggered = clock.get("triggered")?.takeIf { it.isJsonPrimitive }?.asBoolean == true,
                displayed = clock.get("displayed")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
            )
        }
    }
}
