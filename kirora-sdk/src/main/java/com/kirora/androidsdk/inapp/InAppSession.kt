package com.kirora.androidsdk.inapp

import androidx.annotation.VisibleForTesting
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.kirora.androidsdk.identity.Identity
import com.kirora.androidsdk.identity.SignedInUser
import com.kirora.androidsdk.model.AuthFailureReason
import com.kirora.androidsdk.model.KiroraApiError
import com.kirora.androidsdk.model.KiroraError
import com.kirora.androidsdk.model.KiroraInboxState
import com.kirora.androidsdk.net.KiroraApiService
import com.kirora.androidsdk.utils.JsonSnapshot
import com.kirora.androidsdk.utils.KiroraLogger
import com.kirora.androidsdk.utils.RetryAfter
import com.kirora.androidsdk.utils.SdkInfo
import com.kirora.androidsdk.utils.data
import com.kirora.androidsdk.utils.errorObject
import com.kirora.androidsdk.utils.booleanField
import com.kirora.androidsdk.utils.longField
import com.kirora.androidsdk.utils.stringField
import com.kirora.androidsdk.utils.toApiError
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.Response

/**
 * Draws a delivery: the screens, timing and views, which come with the display modes. Until one
 * is set, deliveries are held and kept in step with Kirora but never confirmed, since Kirora
 * counts a message as displayed once it answers `show`.
 */
internal interface InAppPresenter {
    /**
     * When [delivery] may show: 0 for now, a wait in ms for its delay, or null while it doesn't
     * fit (another screen, or its trigger hasn't happened). [askedByCustomer]: the customer asked for it (on
     * demand, or a follow-on), so its screen rules, trigger and delay don't count.
     */
    fun readyIn(delivery: InAppDelivery, askedByCustomer: Boolean = false): Long?

    /**
     * Checked again just before drawing (format 14.3): the screen may have changed meanwhile.
     * [askedByCustomer]: the customer asked for it (on demand, or a follow-on), so its screen rules don't count.
     */
    fun fitsNow(delivery: InAppDelivery, askedByCustomer: Boolean): Boolean

    /** Draws [delivery] and returns once it's gone. Throws when it can't be drawn. */
    suspend fun show(delivery: InAppDelivery, session: InAppSession): Shown

    /** Takes [messageId] off the screen, if it's there: recalled, or closed by Kirora (format 14.5). */
    fun takeDown(messageId: String)

    /** Whether the placement or element [delivery] needs is on screen; false for one that needs neither. */
    fun placed(delivery: InAppDelivery): Boolean = false

    /** Whether [delivery] left the screen part way and goes on as the same display, so Kirora isn't asked again (correction 22). */
    fun canSkipConfirm(delivery: InAppDelivery): Boolean = false

    /** [messageId] closed for good, or expired, perhaps without being on screen: its place and answers are forgotten. */
    fun closed(messageId: String) = Unit

    /** The customer asked for [messageId] now: one that ended for the visit may show again. */
    fun askedAgain(messageId: String) = Unit

    /** Kirora's session ended as consent was withdrawn: the visit carries on in memory only. */
    fun sessionReset() = Unit

    /** Another user signed in: what this visit showed, triggered and counted starts again. */
    fun visitEnded() = Unit

    /** What happened to a message drawn. */
    class Shown(
        /** Closed for good: never shown again before it expires. */
        val closed: Boolean,
        /** Snoozed for this long: Confirm is asked again once it's over, and answers when it shows. */
        val snoozedForMs: Long? = null,
        /** It closed to show the message this component's `showMessage` action asks for (correction 16). */
        val followOn: String? = null,
        /** Not closed, and its step kept for the visit: it goes on from there when shown again (correction 17). */
        val keepForVisit: Boolean = false
    )
}

/** What the session needs from the client. */
internal class InAppDependencies(
    val api: () -> KiroraApiService?,
    val identity: Identity,
    /** For network and file work. */
    val io: CoroutineDispatcher,
    val clock: () -> Long,
    /** The held deliveries and inbox with their state version, saved for the user they belong to. */
    val stateFile: JsonFile,
    /** Closed deliveries' ids, until they expire (format 14.2). */
    val closedFile: JsonFile,
    val reports: InAppReports,
    /** The SDK details object (format 13.1). */
    val sdkDetails: () -> JsonObject,
    /** Kirora has these SDK details now. */
    val sdkDetailsSent: (JsonObject) -> Unit = {},
    val onAuthFailure: (AuthFailureReason, SignedInUser) -> Unit,
    /** The workspace has in-app off: no stream for the rest of the process. */
    val onDisabled: () -> Unit,
    val presenter: () -> InAppPresenter?,
    /** Whether new messages may be confirmed and shown now (`pauseInApp()`, format 14.9). */
    val paused: () -> Boolean,
    /** What the app lets a delivery use: custom HTML, and push permission (format 9.7, 17.4). */
    val allowed: () -> Allowed = { Allowed.NONE },
    /** Tells the app's in-app listeners what a report says happened (format 15.6). */
    val signal: (InAppSignal) -> Unit = {},
    /** The inbox changed: for its listeners, Kirora's button and panel. */
    val inboxChanged: (InboxView) -> Unit = {},
    val timing: Timing = Timing()
) {
    /** The waits, shortened in tests. */
    class Timing(
        /** Kirora pings every 15 seconds: a stream silent for this long has gone (three missed pings). */
        val quietMs: Long = 45_000L,
        val reconnectMs: Long = Backoff.RECONNECT_MS,
        val maxRetryMs: Long = Backoff.MAX_RETRY_MS,
        /** A Confirm still unanswered after this has failed (format 14.3). */
        val confirmTimeoutMs: Long = 3_000L,
        val confirmRetryMs: Long = Backoff.RETRY_MS,
        /** A stream connected this long was a good one: the next drop reconnects soon again. */
        val stableMs: Long = 30_000L
    )
}

/**
 * In-app messages for one signed-in user: the deliveries and inbox their [InAppStream] brings, a
 * Confirm before each message, and reports of what happened. As the web SDK's `Session`, without
 * its tabs. Its state is changed on [dispatcher] only.
 */
internal class InAppSession(
    val user: SignedInUser,
    private val deps: InAppDependencies,
    /** Files of whoever was signed in before being deleted: finished before any is read here. */
    private val cleanup: Job? = null
) {
    /** One thread at a time, in order: every change to what the session holds. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val dispatcher = deps.io.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e ->
        // A failing Kirora never breaks the app.
        KiroraLogger.e("In-app messages failed", e)
    })

    /** A delivery waiting to be shown. */
    private class Held(
        var delivery: InAppDelivery,
        /** Order received, for deliveries of equal priority (format 14.3). */
        var order: Long,
        /** Not confirmed again before this (epoch ms, this device's clock). */
        var notBefore: Long = 0L,
        /** Its placement or element was on screen: one that expires unseen then wasn't missing it (format 15.3). */
        var placed: Boolean = false,
        /** After a failed Confirm or draw, the wait before the next (format 14.4). */
        val backoff: Backoff,
        /** Kirora confirmed it already, shown on demand: it skips Confirm once. */
        var confirmed: Boolean = false,
        /** Drawn at least once: an expiry is then no failure to report (format 15.3). */
        var displayed: Boolean = false
    )

    private val held = LinkedHashMap<String, Held>()
    private var received = 0L
    private val closed = ClosedMessages(deps.closedFile, user.subject, ::kiroraNow, { ended })
    /**
     * Sendings Kirora recalled this session: never held again, even when Kirora's answer to a
     * show on demand or a follow-on was already on its way (format 14.5).
     */
    private val recalled = HashSet<String>()

    /**
     * Messages the customer asked for (on demand, or a follow-on): shown wherever their screen
     * rules point, as `showMessage()` promises. A step's own screens still count. Kept with the
     * saved state, so a relaunch keeps them.
     */
    private val onDemand: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Places with a Confirm under way or a message on screen (format 5.1). */
    private val busyPlaces = HashSet<String>()
    /** Messages on screen, by id. */
    private val shown = HashSet<String>()

    /** The stream connected now, by its id; null while none is. */
    private val openStream = MutableStateFlow<String?>(null)
    val connected: StateFlow<String?> get() = openStream
    val streamId: String? get() = openStream.value
    /** Kirora's time has been heard, so [offset] can be trusted. */
    private var clockKnown = false
    /** Kirora's clock less this device's, from its latest answer (format 3.2). */
    private var offset = 0L
    @Volatile var stateVersion: Long? = null
        private set

    /** The customer's inbox (format 5.6). */
    val inbox = InAppInbox(now = { if (clockKnown) kiroraNow() else null }, changed = {
        save()
        publishInbox()
        // Evaluated again, after this change: that sets the timer for the inbox's next expiry.
        scope.launch { evaluate() }
    })

    private val stream = InAppStream(user, deps, scope, object : InAppStream.Listener {
        override suspend fun ready() = restoring.join()
        override val stateVersion: Long? get() = this@InAppSession.stateVersion
        override fun onEvent(event: StreamEvent) = onStreamEvent(event)

        /** The inbox says it is offline, or that it didn't load, until a stream connects. */
        override fun onFailed() {
            if (streamFailed) return
            streamFailed = true
            publishInbox()
        }

        /** Nothing is confirmed with its id until the next one connects. */
        override fun onClosed() {
            openStream.value = null
        }
    })

    /** The stream stopped for good: a token failed, or Kirora refused this SDK. Until [resume]. */
    val stopped: Boolean get() = stream.stopped
    /** Over: nothing more is confirmed, saved or reported. */
    @Volatile var ended = false
        private set

    private var wakeJob: Job? = null
    private var saveJob: Job? = null
    /** Set until [restore] is done: a save before then would lose what it hasn't read yet. */
    private var restoringState = true
    /** The latest attempt to open the stream failed, and none has connected since. */
    private var streamFailed = false
    private val restoring: Job

    // Last, so its work on another thread never meets a property not set yet.
    init {
        restoring = scope.launch {
            cleanup?.join()
            try {
                restore()
            } finally {
                restoringState = false
            }
        }
    }

    // ---- What the client drives ------------------------------------------------------------

    /** The app came to the foreground (true) or went to the background: the stream opens or closes. */
    fun foreground(on: Boolean) {
        scope.launch {
            if (on) {
                stream.open()
            } else {
                stream.close()
                // The process may end from here on.
                if (saveJob?.isActive == true) saveNow()
            }
        }
    }

    /** The same user signed in again, with a new token: a stream stopped by the old one may open. */
    fun resume() {
        scope.launch { stream.resume() }
    }

    /** Back online: reconnects without waiting out a backoff, and confirms what waits. */
    fun networkAvailable() {
        stream.networkAvailable()
        changed()
    }

    /** Something a message waits for changed: the screen, a placement, a resume (format 14.3). */
    fun changed() {
        scope.launch { evaluate() }
    }

    /** Runs [block] on the session's thread with the deliveries waiting: an event may be what one waits for. */
    fun waiting(block: (Collection<InAppDelivery>) -> Unit) {
        scope.launch {
            if (!ended) block(held.values.filter { it.delivery.messageId !in shown }.map { it.delivery })
        }
    }

    /**
     * Ends the session: the stream closes and nothing more is confirmed or saved. Never waits for
     * the disk, so it's safe on the main thread: the manager deletes what was saved.
     */
    fun end() {
        ended = true
        openStream.value = null
        scope.cancel()
    }

    // ---- The stream --------------------------------------------------------------------------

    /** One event from the stream. Answers the wait Kirora asked for, if it asked. */
    private fun onStreamEvent(event: StreamEvent): Long? {
        if (ended) return null
        val data by lazy { parseObject(event.data) }
        when (event.name) {
            "connected" -> {
                stream.connected()
                openStream.value = data.stringField("streamId")
                if (streamFailed) {
                    streamFailed = false
                    publishInbox()
                }
                syncClock(IsoTime.parse(data.stringField("serverTime")))
                inbox.connected(data)
                evaluate()
            }
            // After the initial messages: the version that describes them, kept only now, so a
            // stream cut short leaves no version for messages never received.
            "ready" -> {
                inbox.ready()
                // The inbox's next expiry, held back while its list arrived, is timed now.
                evaluate()
                val version = data.longField("stateVersion")
                if (version != null && version != stateVersion) {
                    stateVersion = version
                    saveNow()
                }
            }
            "delivery" -> if (receive(event.data)) {
                save()
                evaluate()
            }
            "recall" -> data.stringField("dispatchId")?.let { dispatchId ->
                recall(dispatchId)
            }
            "inbox" -> inbox.receive(data)
            "inboxState" -> inbox.state(data)
            "reconnect" -> return data.longField("delayMs")?.coerceIn(0L, RetryAfter.MAX_MS)
        }
        return null
    }

    /** Kirora's time (epoch ms), from its latest answer: sets the clock offset (format 3.2). */
    private fun syncClock(serverTime: Long?) {
        if (serverTime == null) return
        offset = serverTime - deps.clock()
        clockKnown = true
    }

    /** Epoch ms by Kirora's clock, as best known. */
    internal fun kiroraNow(): Long = deps.clock() + offset

    // ---- Deliveries ------------------------------------------------------------------------

    /** A delivery from the stream (format 14.2). Answers whether it's held now. */
    private fun receive(raw: String): Boolean {
        val checked = DeliveryCheck.check(raw, deps.allowed())
        if (checked is Checked.Ok) return hold(checked.delivery)
        reportRejected(raw, checked)
        return false
    }

    /** Holds [delivery] as the latest of its message. Answers whether it's held now. */
    private fun hold(delivery: InAppDelivery, askedByCustomer: Boolean = false): Boolean {
        val known = held[delivery.messageId]
        if (known != null && known.delivery.revision >= delivery.revision) return false
        if (delivery.dispatchId in recalled) return false
        readClosed()
        if (delivery.messageId in closed) {
            // The customer asked for it (on demand, or a follow-on): Kirora sends a message it
            // still thinks is open, its close not yet reported, or never reported without
            // tracking consent. Shown again; for anything else a close holds until it expires.
            if (!askedByCustomer) return false
            closed.remove(delivery.messageId)
        }
        if (known != null) {
            known.delivery = delivery
            known.notBefore = 0L
            // Only the revision before was confirmed.
            known.confirmed = false
        } else {
            held[delivery.messageId] = Held(
                delivery = delivery,
                order = received++,
                backoff = Backoff(deps.timing.confirmRetryMs, deps.timing.maxRetryMs)
            )
        }
        return true
    }

    /** Reports a delivery that can't be shown, if its identifiers can be read (format 15.6). */
    private fun reportRejected(raw: String, checked: Checked) {
        val json = parseObject(raw)
        val messageId = json.stringField("messageId")
        val revision = json.longField("revision")
        if (messageId == null || revision == null || !DeliveryCheck.ID.matches(messageId) || revision < 1) {
            KiroraLogger.d("An in-app message could not be read")
            return
        }
        val report = when (checked) {
            is Checked.Unsupported -> newReport(messageId, revision, "unsupported").apply { addProperty("feature", checked.feature) }
            else -> newReport(messageId, revision, "failed").apply { addProperty("reason", "invalid") }
        }
        KiroraLogger.d("In-app message $messageId can't be shown here: ${(checked as? Checked.Unsupported)?.feature ?: "invalid"}")
        if (ended) return
        deps.reports.add(user, report)
        signalRejected(json, report)
    }

    /** Kirora recalled a sending: every copy closes, on screen or not (format 14.5). */
    private fun recall(dispatchId: String) {
        recalled.add(dispatchId)
        val recalled = held.values.filter { it.delivery.dispatchId == dispatchId }
        recalled.forEach {
            if (it.delivery.messageId in shown) runCatching { deps.presenter()?.takeDown(it.delivery.messageId) }
            closeNow(it.delivery)
        }
    }

    /** Whether the customer asked for [messageId]; read on the main thread too. */
    fun askedFor(messageId: String): Boolean = messageId in onDemand

    private fun closeNow(delivery: InAppDelivery) {
        held.remove(delivery.messageId)
        onDemand.remove(delivery.messageId)
        deps.presenter()?.closed(delivery.messageId)
        readClosed()
        closed.add(delivery.messageId, delivery.expiresAt)
        save()
    }

    /** A message closed before is no longer held, unless it's on screen or the customer asked for it. */
    private fun readClosed() {
        closed.load(skip = { it in onDemand }).forEach { if (it !in shown) held.remove(it) }
    }

    /**
     * Tracking consent was withdrawn: what was saved and still can't be read goes whole, rather
     * than wait to be merged (sdk-interface.md, "Device cleanup after sign-out"). What this
     * session holds is saved again.
     */
    fun forgetUnreadable() {
        scope.launch {
            restoring.join()
            readClosed()
            closed.forgetUnreadable()
            if (deps.stateFile.unreadable()) {
                deps.stateFile.write(null)
                saveNow()
            }
        }
    }

    // ---- Showing ---------------------------------------------------------------------------

    /**
     * Confirms the waiting delivery that comes first for each free place, if the presenter can
     * draw it now (format 14.3). Expired deliveries go first, reported when never displayed.
     */
    private fun evaluate() {
        if (ended) return
        readClosed()
        wakeJob?.cancel()
        wakeJob = null
        val now = deps.clock()
        var wakeAt = Long.MAX_VALUE
        var changed = false
        val presenter = deps.presenter()
        val ready = ArrayList<Held>()
        val iterator = held.values.iterator()
        while (iterator.hasNext()) {
            val waiting = iterator.next()
            val delivery = waiting.delivery
            // One on screen stays past its expiry while it holds answers (format 14.6): the display decides.
            if (delivery.messageId in shown) continue
            if (!waiting.placed && presenter?.placed(delivery) == true) {
                waiting.placed = true
                changed = true
            }
            // Only once Kirora's clock is known: this device's may be ahead.
            if (clockKnown && delivery.expiresAt <= kiroraNow()) {
                iterator.remove()
                onDemand.remove(delivery.messageId)
                presenter?.closed(delivery.messageId)
                changed = true
                if (!waiting.displayed) {
                    val reason = when {
                        waiting.placed -> "expired"
                        delivery.placementId != null -> "placementMissing"
                        delivery.mode == "tooltip" -> "elementMissing"
                        else -> "expired"
                    }
                    report(newReport(delivery.messageId, delivery.revision, "failed").apply { addProperty("reason", reason) })
                }
                continue
            }
            if (clockKnown) wakeAt = minOf(wakeAt, delivery.expiresAt - offset)
            if (presenter == null || delivery.messageId in closed) continue
            // Snoozed, or waiting to be confirmed again: not asked whether it fits until then.
            if (waiting.notBefore > now) {
                wakeAt = minOf(wakeAt, waiting.notBefore)
                continue
            }
            // An error in one delivery never affects another (format 14.7).
            val readyIn = if (waiting.confirmed) 0L else try {
                presenter.readyIn(delivery, askedFor(delivery.messageId))
            } catch (e: Exception) {
                KiroraLogger.e("In-app message ${delivery.messageId} could not be timed", e)
                null
            } ?: continue
            if (readyIn > 0) wakeAt = minOf(wakeAt, now + readyIn) else ready.add(waiting)
        }
        inbox.nextExpiry()?.takeIf { clockKnown }?.let { wakeAt = minOf(wakeAt, it - offset) }
        if (changed) save()
        if (wakeAt != Long.MAX_VALUE) {
            wakeJob = scope.launch {
                delay((wakeAt - now).coerceIn(0L, MAX_TIMER_MS))
                inbox.expire()
                evaluate()
            }
        }
        if (presenter == null || deps.paused()) return
        // Offline, only what needs no Confirm.
        if (streamId == null) ready.retainAll { presenter.canSkipConfirm(it.delivery) }
        // What the customer asked for first, whatever its priority, the latest of them before the others.
        ready.sortWith(
            compareBy<Held> { !askedFor(it.delivery.messageId) }
                .thenBy { if (askedFor(it.delivery.messageId)) 0 else it.delivery.priority }
                .thenBy { it.order }
        )
        for (waiting in ready) {
            val place = waiting.delivery.place
            if (place !in busyPlaces) {
                busyPlaces.add(place)
                scope.launch {
                    try {
                        confirmAndShow(waiting, place, presenter)
                    } finally {
                        busyPlaces.remove(place)
                        evaluate()
                    }
                }
            }
        }
    }

    /** The answer to Confirm, follow-on and show on demand. */
    internal class ConfirmAnswer(val decision: String, val delivery: JsonElement?, val retryAt: Long?, val serverTime: Long?)

    /** Confirms [waiting] and does what Kirora answers. Returns once it's settled or closed. */
    private suspend fun confirmAndShow(waiting: Held, place: String, presenter: InAppPresenter) {
        val delivery = waiting.delivery
        val answer: ConfirmAnswer? = if (waiting.confirmed || presenter.canSkipConfirm(delivery)) {
            waiting.confirmed = false
            ConfirmAnswer("show", null, null, null)
        } else {
            val streamId = streamId ?: return
            KiroraLogger.d("Confirming in-app message ${delivery.messageId}")
            try {
                call(CONFIRM) { api, auth ->
                    // Kirora's answer only: a new token from the app's server may take longer.
                    withTimeoutOrNull(deps.timing.confirmTimeoutMs) {
                        api.confirmInApp(delivery.messageId, JsonObject().apply {
                            addProperty("revision", delivery.revision)
                            addProperty("streamId", streamId)
                        }, auth)
                    } ?: throw IOException("no answer to Confirm")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KiroraLogger.d("In-app message not confirmed; trying again later (${e.message})")
                waiting.notBefore = deps.clock() + waiting.backoff.failed((e as? KiroraApiError)?.retryAfterMs ?: 0L)
                return
            }
        }
        // Ended, or a newer revision arrived meanwhile: that one is confirmed next instead.
        if (ended || held[delivery.messageId] !== waiting || waiting.delivery !== delivery) return
        // Waiting for a token.
        if (answer == null) {
            waiting.notBefore = deps.clock() + waiting.backoff.failed()
            return
        }
        syncClock(answer.serverTime)
        var toShow = delivery
        when (answer.decision) {
            "show" -> Unit
            "showRevised" -> {
                when (val checked = DeliveryCheck.check(answer.delivery, deps.allowed())) {
                    is Checked.Ok -> {
                        toShow = checked.delivery
                        waiting.delivery = toShow
                        save()
                    }
                    else -> {
                        reportRejected(answer.delivery.toString(), checked)
                        closeNow(delivery)
                        return
                    }
                }
            }
            "notYet" -> {
                // Kirora's time, read against Kirora's clock. One that has passed mustn't ask again at once, over and over.
                waiting.notBefore = maxOf(answer.retryAt?.let { it - offset } ?: 0L, deps.clock() + deps.timing.confirmRetryMs)
                return
            }
            else -> {
                closeNow(delivery)
                return
            }
        }
        // Paused meanwhile: shown once resumed (format 14.9).
        if (deps.paused()) return
        // Checked again just before drawing: the screen may have changed (format 14.3).
        if (!runCatching { presenter.fitsNow(toShow, askedFor(toShow.messageId)) }.getOrDefault(false)) {
            waiting.notBefore = deps.clock() + deps.timing.confirmRetryMs
            return
        }
        // A revision in another place waits for that place, and is confirmed again then.
        val revisedPlace = toShow.place
        if (revisedPlace != place) {
            if (revisedPlace in busyPlaces) return
            busyPlaces.add(revisedPlace)
        }
        shown.add(toShow.messageId)
        var followOnFrom: String? = null
        try {
            val outcome = presenter.show(toShow, this)
            waiting.displayed = true
            waiting.backoff.succeeded()
            outcome.snoozedForMs?.let { waiting.notBefore = deps.clock() + it }
            if (outcome.closed) closeNow(toShow) else save()
            followOnFrom = outcome.followOn
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not drawn: tried again later, and later each time, so a screen that breaks drawing doesn't keep confirming.
            KiroraLogger.e("In-app message could not be drawn", e)
            waiting.notBefore = deps.clock() + waiting.backoff.failed()
        } finally {
            shown.remove(toShow.messageId)
            if (revisedPlace != place) busyPlaces.remove(revisedPlace)
        }
        // The place is kept for it a moment, so nothing else waiting shows in between.
        followOnFrom?.let { componentId -> withTimeoutOrNull(deps.timing.confirmTimeoutMs) { followOn(toShow, componentId).join() } }
    }

    /**
     * Shows what Kirora picks now: a campaign on demand (`POST /in-app/show`, correction 16) or
     * what a message's `showMessage` button opens (`POST /in-app/messages/:id/follow-on`). Kirora
     * answers as Confirm does, with the delivery already confirmed. Throws Kirora's error. Nothing
     * is asked without a stream, as Kirora needs its id.
     */
    internal suspend fun showNow(request: suspend (KiroraApiService, streamId: String, auth: String) -> Response<JsonElement>) {
        val streamId = streamId ?: return
        if (ended || deps.paused()) return
        val answer = call(SHOW_NOW) { api, auth -> request(api, streamId, auth) } ?: return
        withContext(dispatcher) {
            if (ended || answer.decision != "show") return@withContext
            syncClock(answer.serverTime)
            when (val checked = DeliveryCheck.check(answer.delivery, deps.allowed())) {
                is Checked.Ok -> if (
                    hold(checked.delivery, askedByCustomer = true) ||
                    // Already waiting here (its placement gone, say): asked for again, it goes ahead
                    // of its usual rules. Only one on screen now is left as it is.
                    (checked.delivery.messageId in held && checked.delivery.messageId !in shown)
                ) {
                    held[checked.delivery.messageId]?.apply {
                        notBefore = 0L
                        // Not a newer revision that arrived meanwhile.
                        confirmed = delivery.revision == checked.delivery.revision
                        // The latest asked for goes first.
                        order = -(received++)
                    }
                    onDemand.add(checked.delivery.messageId)
                    deps.presenter()?.askedAgain(checked.delivery.messageId)
                    save()
                    evaluate()
                }
                else -> reportRejected(answer.delivery.toString(), checked)
            }
        }
    }

    // ---- The inbox -----------------------------------------------------------------------------

    /** Tells the app what the inbox holds, from the session's thread. */
    fun publishInboxLater() {
        scope.launch { publishInbox() }
    }

    /** Tells the app what the inbox holds now, newest first (sdk-interface.md, `addInboxListener`). */
    private fun publishInbox() {
        if (ended) return
        val messages = inbox.list().mapNotNull { InboxView.message(it) }
        runCatching { deps.inboxChanged(InboxView(KiroraInboxState(inbox.unreadCount, messages, inbox.hasMore), inbox.settings, inbox.loaded, offline = streamFailed)) }
    }

    /** One older page at a time, so two asking at once load it once. */
    private val paging = Mutex()
    /** Held while an inbox change is on its way to Kirora. */
    private val inboxChanges = Mutex()
    @Volatile private var changesStopped = false
    /** For a change nobody waits for. Not [scope], as a sign-out lets the changes made before it be sent. */
    private val changeScope = CoroutineScope(SupervisorJob() + dispatcher)

    /**
     * Loads the next older page of the inbox (`GET /inbox`) and adds it to what's held. Nothing
     * happens when there's none. Throws Kirora's error, or why it couldn't be asked.
     */
    suspend fun fetchNextInboxPage() {
        val cursor = withContext(dispatcher) { inbox.nextCursor }
        paging.withLock {
            // Another list on screen may have loaded it while this waited.
            val page = withContext(dispatcher) { if (inbox.nextCursor == cursor) inbox.startPage() else null } ?: return
            try {
                val body = inboxAuthorized { api, auth -> api.listInbox(page.cursor, INBOX_PAGE, auth) }.body() as? JsonObject
                val items = body?.get("data") as? JsonArray ?: throw KiroraError("Kirora's inbox page couldn't be read")
                val next = ((body.get("meta") as? JsonObject)?.get("pagination") as? JsonObject)?.stringField("nextCursor")
                withContext(dispatcher) { inbox.addPage(page, items, next) }
            } catch (e: Exception) {
                withContext(NonCancellable + dispatcher) { inbox.endPage(page) }
                throw e
            }
        }
    }

    /**
     * Marks an inbox message read or unread on every device (format 5.6): here at once, then with
     * Kirora, whose answer holds the count. The first read is the message's `displayed` (format
     * 15.2). Throws when Kirora refuses, after undoing it here.
     */
    suspend fun markInboxRead(messageId: String, read: Boolean, placed: () -> Unit = {}) {
        val found = changeInOrder(
            placed,
            change = {
                inbox.setRead(messageId, read)?.also { change ->
                    if (change.firstRead) report(inboxReport(change.entry, "displayed"))
                }
            },
            send = { inboxCall { api, auth -> api.setInboxRead(messageId, JsonObject().apply { addProperty("read", read) }, auth) } },
            done = inbox::readDone,
            undo = inbox::readFailed
        )
        if (!found) throw KiroraError("there is no inbox message $messageId")
    }

    /** Marks every inbox message read, on every device. Throws when Kirora refuses, after undoing it here. */
    suspend fun markAllInboxRead(placed: () -> Unit = {}) {
        changeInOrder(
            placed,
            change = inbox::setAllRead,
            send = { inboxCall { api, auth -> api.readAllInbox(auth) } },
            done = inbox::allReadDone,
            undo = inbox::undoAllRead
        )
    }

    /**
     * Makes [change] here at once and sends it to Kirora after those made before it, as the last to
     * arrive is the one Kirora keeps (sdk-interface.md, "The order of inbox changes"). [undo] when
     * it fails. [placed] is called as it takes its turn: a change asked for from then on comes after it.
     * False when there is nothing to change.
     */
    private suspend fun <C : Any, A> changeInOrder(
        placed: () -> Unit,
        change: () -> C?,
        send: suspend () -> A,
        done: (C, A) -> Unit,
        undo: (C) -> Unit
    ): Boolean {
        var made: C? = null
        var sending = false
        try {
            withContext(dispatcher) {
                made = change()
                // Its turn is taken here, so turns follow the order the changes were made in. Whatever
                // [placed] lets go on needs this thread first.
                placed()
                if (made != null) {
                    inboxChanges.lock()
                    sending = true
                }
            }
            val sent = made ?: return false
            if (changesStopped) throw KiroraError("the user signed out")
            val answer = send()
            withContext(dispatcher) {
                done(sent, answer)
                save()
            }
            return true
        } catch (e: Exception) {
            made?.let {
                withContext(NonCancellable + dispatcher) {
                    undo(it)
                    save()
                }
            }
            throw e
        } finally {
            if (sending) inboxChanges.unlock()
        }
    }

    /** Waits until the inbox changes made before this are sent, or failed: at a sign-out. */
    suspend fun inboxChangesSent() = withContext(dispatcher) { inboxChanges.withLock { } }

    /** The sign-out waits no longer: inbox changes still waiting their turn aren't sent. */
    fun stopInboxChanges() {
        changesStopped = true
    }

    /**
     * Deletes an inbox message on every device: gone here at once, and back if Kirora refuses
     * (the workspace doesn't allow it, or it is transactional). One Kirora no longer has was
     * deleted already, on another device say, so it stays gone.
     */
    suspend fun deleteInboxMessage(messageId: String, placed: () -> Unit = {}) {
        changeInOrder(
            placed,
            change = { inbox.remove(messageId) },
            send = {
                try {
                    inboxAuthorized { api, auth -> api.deleteInboxMessage(messageId, auth) }
                } catch (e: KiroraApiError) {
                    if (e.status != 404) throw e
                }
            },
            done = { stamp, _ -> inbox.deleted(messageId, stamp) },
            undo = { stamp -> inbox.putBack(messageId, stamp) }
        )
    }

    /**
     * The customer opened an inbox message, or one of its buttons (format 5.6): it's read, the
     * click is reported, and the link to open is returned, if it has one.
     */
    suspend fun openInboxMessage(messageId: String, button: Int?, placed: () -> Unit = {}): String? {
        return withContext(dispatcher) {
            val entry = inbox.entry(messageId) ?: return@withContext null
            val display = entry.delivery.getAsJsonObject("display")
            val url = if (button == null) {
                display.stringField("actionUrl")
            } else {
                ((display.get("buttons") as? JsonArray)?.takeIf { button in 0 until it.size() }?.get(button) as? JsonObject)?.stringField("url")
                    ?: return@withContext null
            }
            // Begun here, so it takes its turn before any change made after this call.
            changeScope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    markInboxRead(messageId, true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    KiroraLogger.d("Could not mark an inbox message read (${e.message})")
                }
            }
            placed()
            if (url != null) {
                report(inboxReport(entry, "clicked").apply {
                    if (button != null) addProperty("componentId", if (button == 0) "primary" else "secondary")
                })
            }
            url
        }
    }

    /** An inbox message's report. It has no displayId: an inbox entry is never one display (correction 18). */
    private fun inboxReport(entry: InboxEntry, type: String): JsonObject =
        newReport(entry.messageId, entry.revision, type)

    /** An inbox call as this user, answering Kirora's new unread count. Throws Kirora's error. */
    private suspend fun inboxCall(request: suspend (KiroraApiService, auth: String) -> Response<JsonElement>): Int? {
        val data = inboxAuthorized(request).body().data() as? JsonObject
        return data?.longField("unreadCount")?.toInt()
    }

    /** An inbox call as this user, answered. Throws Kirora's error, or why it couldn't be made. */
    private suspend fun <T> inboxAuthorized(request: suspend (KiroraApiService, auth: String) -> Response<T>): Response<T> {
        if (deps.api() == null) throw KiroraError("Kirora is not set up")
        return authorized(request) ?: throw KiroraError("nobody is signed in")
    }

    /** A call as this user, answered; null when Kirora isn't set up or a token is awaited. Throws Kirora's error. */
    private suspend fun <T> authorized(request: suspend (KiroraApiService, auth: String) -> Response<T>): Response<T>? {
        val api = deps.api() ?: return null
        val response = withContext(deps.io) { deps.identity.authorized(user) { auth -> request(api, auth) } } ?: return null
        if (!response.isSuccessful) throw refusal(response)
        user.accepted()
        return response
    }

    private fun refusal(response: Response<*>): Exception {
        val error = response.errorObject()
        if (response.code() == 401 && deps.identity.tokenStillRefused(user)) {
            deps.onAuthFailure(AuthFailureReason.REFUSED, user)
        }
        return response.toApiError(error)
    }

    /** Shows what [delivery]'s `showMessage` button on [componentId] opens (correction 16). */
    private fun followOn(delivery: InAppDelivery, componentId: String): Job =
        scope.launch {
            try {
                // Kirora needs the stream's id: one that's reconnecting gets a moment, as for showMessage().
                withTimeoutOrNull(InAppManager.SHOW_WAIT_MS) { connected.first { it != null } }
                showNow { api, streamId, auth ->
                    api.followOnInApp(delivery.messageId, JsonObject().apply {
                        addProperty("componentId", componentId)
                        addProperty("streamId", streamId)
                    }, auth)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KiroraLogger.d("The follow-on in-app message could not be shown (${e.message})")
            }
        }

    /** A Confirm-shaped call as this user; null when waiting for a token. Throws [KiroraApiError] for an error answer. */
    private suspend fun call(
        what: String,
        request: suspend (KiroraApiService, auth: String) -> Response<JsonElement>
    ): ConfirmAnswer? {
        val response = authorized(request) ?: return null
        val data = response.body().data() as? JsonObject ?: throw IOException("$what: no answer")
        return ConfirmAnswer(
            decision = data.stringField("decision") ?: throw IOException("$what: no decision"),
            delivery = data.get("delivery"),
            retryAt = IsoTime.parse(data.stringField("retryAt")),
            serverTime = IsoTime.parse(data.stringField("serverTime"))
        )
    }

    // ---- Reports -----------------------------------------------------------------------------

    /** A report with its id and time (format 15.1). */
    internal fun newReport(messageId: String, revision: Long, type: String): JsonObject = JsonObject().apply {
        addProperty("reportId", UUID.randomUUID().toString())
        addProperty("messageId", messageId)
        addProperty("revision", revision)
        addProperty("type", type)
        addProperty("occurredAt", JsonSnapshot.formatIso8601(deps.clock()))
    }

    /**
     * Keeps [report] for this user and sends it, and tells the app's listeners (format 15.6), with
     * consent or without, since a signal stays on the device. [own]: a click that saves a choice.
     * [about]: the delivery it's about, when it isn't held.
     */
    internal fun report(report: JsonObject, own: Boolean = false, about: InAppDelivery? = null) {
        if (ended) return
        deps.reports.add(user, report, own)
        val messageId = report.stringField("messageId") ?: return
        // Known, and saved, while it's still on screen: the process may end there.
        if (report.stringField("type") == "displayed") scope.launch { held[messageId]?.takeIf { !it.displayed }?.let { it.displayed = true; save() } }
        val delivery = about ?: held[messageId]?.delivery
        signalOf(report, delivery?.dispatchId ?: return, delivery.extras)?.let { signal ->
            runCatching { deps.signal(signal) }
        }
    }

    /** A rejected delivery's signal, from what can be read of it (format 15.6). */
    private fun signalRejected(json: JsonObject, report: JsonObject) {
        val dispatchId = json.stringField("dispatchId")?.takeIf { DeliveryCheck.ID.matches(it) } ?: return
        signalOf(report, dispatchId, null)?.let { runCatching { deps.signal(it) } }
    }

    // ---- Saved state -----------------------------------------------------------------------

    /**
     * What was held for this user before, with its state version, so an unchanged reconnect needs
     * nothing sent again. The version is kept only with every delivery and the inbox it describes,
     * and only for a build that accepts the same messages: Kirora leaves out, and this SDK
     * discards, those a build can't draw, so another one needs them all again.
     */
    private fun restore() {
        readClosed()
        val saved = deps.stateFile.read() as? JsonObject ?: return
        if (saved.stringField("subject") != user.subject) return
        val deliveries = saved.get("deliveries") as? JsonArray ?: return
        var allRestored = true
        for (item in deliveries) {
            val raw = (item as? JsonPrimitive)?.takeIf { it.isString }?.asString
            val checked = raw?.let { DeliveryCheck.check(it, deps.allowed()) }
            if (checked is Checked.Ok) hold(checked.delivery) else allRestored = false
        }
        (saved.get("waits") as? JsonObject)?.entrySet()?.forEach { (messageId, value) ->
            val waiting = held[messageId] ?: return@forEach
            val wait = value as? JsonObject ?: return@forEach
            wait.longField("notBefore")?.let { waiting.notBefore = it }
            waiting.displayed = wait.booleanField("displayed")
            waiting.placed = wait.booleanField("placed")
        }
        if (!inbox.restore(saved.get("inbox"))) allRestored = false
        (saved.get("onDemand") as? JsonArray)?.forEach { id ->
            (id as? JsonPrimitive)?.takeIf { it.isString }?.asString?.takeIf { it in held }?.let { onDemand.add(it) }
        }
        stateVersion = if (allRestored && saved.stringField("build") == build()) saved.longField("stateVersion") else null
    }

    /** What decides which messages this build of the app accepts. */
    private fun build(): String = deps.allowed().let { "${SdkInfo.version} html=${it.html} push=${it.push}" }

    /** Saves soon: once for a burst of changes, as a Connect with many messages is. */
    private fun save() {
        if (restoringState || saveJob?.isActive == true) return
        saveJob = scope.launch {
            delay(SAVE_MS)
            write()
        }
    }

    private fun saveNow() {
        if (restoringState) return
        saveJob?.cancel()
        saveJob = null
        write()
    }

    /** What is known here of the messages held, by id: shown already, or waiting, as one snoozed does. */
    private fun waits() = JsonObject().apply {
        val now = deps.clock()
        for ((messageId, waiting) in held) {
            if (!waiting.displayed && !waiting.placed && waiting.notBefore <= now) continue
            add(messageId, JsonObject().apply {
                if (waiting.displayed) addProperty("displayed", true)
                if (waiting.placed) addProperty("placed", true)
                if (waiting.notBefore > now) addProperty("notBefore", waiting.notBefore)
            })
        }
    }

    /** Writes the held deliveries and inbox with their state version, together. */
    private fun write() {
        val state = JsonObject().apply {
            addProperty("subject", user.subject)
            // Without it, everything is sent again: what a change that never reached Kirora hid comes back.
            if (!inbox.unsettled) stateVersion?.let { addProperty("stateVersion", it) }
            addProperty("build", build())
            add("deliveries", JsonArray().apply { held.values.forEach { add(it.delivery.raw) } })
            add("waits", waits())
            add("inbox", inbox.snapshot())
            add("onDemand", JsonArray().apply { onDemand.forEach { add(it) } })
        }
        synchronized(deps.stateFile) {
            // Deleted under the same lock after [end], so a signed-out user's messages are never saved again.
            if (!ended) deps.stateFile.write(state)
        }
    }

    // ---- For tests ---------------------------------------------------------------------------

    @VisibleForTesting
    internal suspend fun heldForTesting(): List<InAppDelivery> = withContext(dispatcher) { held.values.map { it.delivery } }

    @VisibleForTesting
    internal suspend fun <T> onSessionThread(block: () -> T): T = withContext(dispatcher) { block() }

    companion object {
        /** A burst of changes is saved this long after its first. */
        private const val SAVE_MS = 100L
        private const val CONFIRM = "Confirm"
        private const val SHOW_NOW = "Show"

        /** Entries in each older page of the inbox: as many as Connect sends. */
        private const val INBOX_PAGE = 100

        /** The longest a timer waits before looking again. */
        private const val MAX_TIMER_MS = 24 * 60 * 60_000L

        private fun parseObject(text: String): JsonObject = try {
            JsonParser.parseString(text) as? JsonObject ?: JsonObject()
        } catch (_: Exception) {
            JsonObject()
        }
    }
}
