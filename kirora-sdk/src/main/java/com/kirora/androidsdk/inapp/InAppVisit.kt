package com.kirora.androidsdk.inapp

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** A visit's timing (format 4.5): the triggers that fired and the delays counted, kept with it. */
internal interface VisitTiming {
    /** Null when there is nothing. */
    fun snapshot(): JsonObject?
    fun restore(saved: JsonObject)
    fun clear()

    /** Messages part way through, with what was entered, and tours ended for the visit; null when there are none. */
    fun tours(): JsonObject? = null
    fun restoreTours(saved: JsonObject) = Unit
}

/**
 * The visit (sdk-interface.md, "In-app messages" → "Visits"): a banner or inline message is reported
 * displayed once a visit. A visit is one Kirora session, and outlives a relaunch inside it, so what
 * it has shown, the triggers that fired, the delays counted and the tours part way through are
 * saved with its sessionId. With sessions off, or before consent, one run of the app is the visit. A change of consent, either way, carries the visit on: only a change from one
 * session to another (the inactivity timeout) or a sign-out starts a new one.
 */
internal class InAppVisit(
    /** Where the visit is kept between runs; null keeps it in memory. */
    private val store: JsonFile?,
    /** The Kirora session now; null with sessions off or without consent. Reading it never starts one. */
    private val sessionId: () -> String?,
    /** Runs a write off the caller's thread, in order. */
    private val write: (() -> Unit) -> Unit = { it() },
    private val timing: VisitTiming? = null
) {
    private val shown = HashSet<String>()

    /** The session this visit is known by; null while there is none, as before consent. */
    private var session: String? = null

    /** The saved visit was read, or there's none to read. */
    @Volatile
    private var loaded = false

    /**
     * What an earlier run saved, until this run's first session says whether it's the same one:
     * just after a relaunch the session may not be restored yet.
     */
    private class Saved(val session: String, val shown: Set<String>, val timing: JsonObject?, val tours: JsonObject?)

    private var saved: Saved? = null

    /** Reads what an earlier run saved; at most once, and off the main thread if it can be. */
    @Synchronized
    fun load() {
        if (loaded) return
        try {
            readSaved()
        } finally {
            loaded = true
        }
    }

    private fun readSaved() {
        val json = store?.read() as? JsonObject ?: return
        val savedSession = (json.get("sessionId")?.takeIf { it.isJsonPrimitive })?.asString ?: return
        val ids = (json.get("shown") as? JsonArray)?.mapNotNull { id -> id.takeIf { it.isJsonPrimitive }?.asString }.orEmpty()
        saved = Saved(savedSession, ids.toSet(), json.get("timing") as? JsonObject, json.get("tours") as? JsonObject)
    }

    /**
     * Brings the visit up to date with the session: true when a new visit started, and so the
     * triggers and delays of the last one start again.
     */
    @Synchronized
    fun check(): Boolean {
        load()
        val now = sessionId()
        if (now == null) {
            // Consent withdrawn, or sessions off: the visit carries on for the rest of the run.
            if (session != null) sessionReset()
            return false
        }
        saved?.let { before ->
            saved = null
            // The same session as before the relaunch: the same visit.
            if (before.session == now && session == null) {
                shown.addAll(before.shown)
                before.timing?.let { timing?.restore(it) }
                before.tours?.let { timing?.restoreTours(it) }
                session = now
                save()
                return false
            }
        }
        if (now == session) return false
        val ended = session != null
        if (ended) {
            shown.clear()
            timing?.clear()
        }
        // A session that starts partway through the run carries the run's visit on.
        session = now
        save()
        return ended
    }

    /** With no session, as once consent is withdrawn, nothing of the visit, answers included, stays on the device. */
    @Synchronized
    fun sessionReset() {
        if (sessionId() != null) return
        session = null
        store?.let { file -> write { file.write(null) } }
    }

    /**
     * [check], for the main thread: nothing while the saved visit is still being read, as nothing
     * has shown yet in this run. The next check does it.
     */
    fun checkIfLoaded() {
        if (loaded) check()
    }

    @Synchronized
    fun hasShown(messageId: String): Boolean {
        check()
        return messageId in shown
    }

    @Synchronized
    fun noteShown(messageId: String) {
        check()
        if (shown.add(messageId)) save()
    }

    /** The timing changed: kept for a relaunch inside this session. Never waits for the disk, as [checkIfLoaded]. */
    fun timingChanged() {
        if (loaded) saveTiming()
    }

    @Synchronized
    private fun saveTiming() {
        check()
        save()
    }

    /** A sign-out, or another user: the next visit starts with nothing shown and no timing. */
    @Synchronized
    fun ended() {
        loaded = true
        saved = null
        timing?.clear()
        shown.clear()
        session = null
        store?.let { file -> write { file.write(null) } }
    }

    private fun save() {
        val file = store ?: return
        val owner = session ?: return
        val value = JsonObject().apply {
            addProperty("sessionId", owner)
            add("shown", JsonArray().also { list -> shown.forEach(list::add) })
            timing?.snapshot()?.let { add("timing", it) }
            timing?.tours()?.let { add("tours", it) }
        }
        write { file.write(value) }
    }
}
