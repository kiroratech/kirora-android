package com.kirora.androidsdk.inapp.ui

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentDialog
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.kirora.androidsdk.push.KiroraPushTrampolineActivity
import com.kirora.androidsdk.identity.SignedInUser
import com.kirora.androidsdk.inapp.DisplayHooks
import com.kirora.androidsdk.inapp.InAppDelivery
import com.kirora.androidsdk.inapp.InAppPresenter
import com.kirora.androidsdk.inapp.InAppSession
import com.kirora.androidsdk.inapp.InAppVisit
import com.kirora.androidsdk.inapp.JsonFile
import com.kirora.androidsdk.inapp.MessageDisplay
import com.kirora.androidsdk.inapp.PageRule
import com.kirora.androidsdk.inapp.PageRules
import com.kirora.androidsdk.inapp.Trigger
import com.kirora.androidsdk.inapp.VisitTiming
import com.kirora.androidsdk.model.KiroraInAppAction
import com.kirora.androidsdk.model.PushPermission
import com.kirora.androidsdk.ui.InAppElements
import com.kirora.androidsdk.ui.InAppInboxUi
import com.kirora.androidsdk.ui.InAppPlacements
import com.kirora.androidsdk.utils.KiroraLogger
import com.kirora.androidsdk.utils.askWrapper
import com.kirora.androidsdk.utils.booleanField
import com.kirora.androidsdk.utils.longField
import io.kirora.sdk.R
import java.io.File
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** What the presenter needs from the client. */
internal interface ScreensClient {
    /** Links in messages may open these schemes besides `https` (format 17.3). */
    val linkSchemes: Set<String>
    val handleDeepLink: ((String) -> Boolean)?
    /** The React Native or Flutter plugin's link handler, which answers later. */
    val wrapperDeepLink: (suspend (String) -> Boolean)? get() = null
    /** The Flutter plugin's, which scrolls its own screen to an element. */
    val wrapperElementScroller: (suspend (String) -> Boolean)? get() = null
    val handleInAppAction: ((KiroraInAppAction) -> Unit)?
    /** An event a message's `track` action records: it never counts for a trigger (format 4.5). */
    fun trackFromMessage(name: String, properties: Map<String, Any?>?)
    fun requestPushPermission(activity: Activity, callback: (PushPermission) -> Unit)
    /** Records [user]'s marketing consent with their own token, whoever is signed in by then. */
    suspend fun setPushConsent(user: SignedInUser, granted: Boolean)
    /** Something changed that may make a delivery ready. */
    fun changed()
    fun placementAdded(placementId: String)
    /** The signed-in user's session. */
    val session: InAppSession? get() = null
    /** The Kirora session now, the visit's id; null with sessions off or before consent. */
    val visitId: String? get() = null
    /** Where the visit is kept between runs; null keeps it in memory. */
    val visitFile: File? get() = null
}

/**
 * Draws in-app messages on the app's screens (format 5): modal and fullscreen in a window of
 * their own, banners and tooltips over the screen, inline messages in the app's placements. Times
 * each one (format 4.5): its screen rules against the latest `trackScreenView`, its trigger, its
 * delay counted while the app is visible. Everything here runs on the main thread except what the
 * session asks: [readyIn] and [fitsNow] read only what's kept for it.
 */
internal class InAppScreens(
    private val app: Application,
    private val client: ScreensClient,
    private val processLifecycle: () -> Lifecycle,
    initial: Activity?
) : InAppPresenter, Application.ActivityLifecycleCallbacks, DefaultLifecycleObserver {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** The screen in front, while one is. */
    @Volatile private var resumed: WeakReference<Activity>? = initial?.takeUnless { it.isFinishing }?.let { WeakReference(it) }

    /** The name from the latest `trackScreenView` (sdk-interface.md, "Screens"). */
    @Volatile private var screen: String? = null

    @Volatile private var visible = false

    private val timing = DeliveryTiming()

    /** Writes the visit's file one at a time, in order, off the main thread. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val disk = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Banner and inline messages are reported displayed once a visit (format 15.2). */
    private val visit = InAppVisit(
        store = client.visitFile?.let { JsonFile(it) },
        sessionId = { client.visitId },
        write = { block -> disk.launch { block() } },
        timing = object : VisitTiming {
            override fun snapshot() = timing.snapshot(elapsed())
            override fun restore(saved: JsonObject) = timing.restore(saved)
            override fun clear() {
                timing.clear()
                kept.clear()
                reached.clear()
                endedThisVisit.clear()
            }
            override fun tours() = savedTours()
            override fun restoreTours(saved: JsonObject) = this@InAppScreens.restoreTours(saved)
        }
    )

    /** A new visit (the inactivity timeout) starts its triggers, delays and tours again. */
    private fun checkVisit() {
        visit.check()
    }

    private val links = MessageLinks(app, client, main) { resumed?.get() }

    fun openLink(url: String, onInApp: () -> Unit): Boolean = links.open(url, onInApp)

    /**
     * A display waiting for its step's screen or element, its place, or a snooze, by messageId: it
     * goes on there for the rest of the visit (corrections 17 and 22). [elementSince]: when its step's screen
     * first fitted without the step's element.
     */
    private class Kept(
        val revision: Long,
        val resume: MessageDisplay.Resume,
        /** Outlives a relaunch inside the visit, answers included: only a message with [ownScreens] (correction 22). */
        val saved: Boolean,
        /** An inline message or a banner that left the screen part way, not snoozed: it goes on without another Confirm (correction 22). */
        val canSkipConfirm: Boolean = false
    ) {
        @Volatile var elementSince: Long? = null
        /** The revision whose element that is: a new one may name another. */
        var elementRevision = revision
    }

    private val kept = java.util.concurrent.ConcurrentHashMap<String, Kept>()

    /** Where the messages on screen with [ownScreens] are, past their first step: saved in case the app ends there. */
    private val reached = java.util.concurrent.ConcurrentHashMap<String, Kept>()

    /** Tours whose step's element didn't appear: not shown again this visit (correction 17). */
    private val endedThisVisit: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** A message with a step on screens of its own, so it's meant to go on from one screen to another. */
    private fun ownScreens(delivery: InAppDelivery): Boolean = delivery.message.steps.any { it.screens != null }

    /**
     * What [delivery] goes on from, while it still has every step taken. A new revision does so only
     * where its steps have their own screens (correction 17); any other message starts again (correction 22).
     */
    private fun keptFor(delivery: InAppDelivery): Kept? = kept[delivery.messageId]?.takeIf { place ->
        (place.revision == delivery.revision || (place.saved && ownScreens(delivery))) && place.resume.path.all { delivery.message.step(it) != null }
    }

    private fun resumeFor(delivery: InAppDelivery): MessageDisplay.Resume? = keptFor(delivery)?.let {
        if (it.revision == delivery.revision) it.resume else it.resume.forRevision(delivery.message)
    }

    /** Messages part way through, waiting or on screen, and tours ended, for a relaunch inside this visit. */
    private fun savedTours(): JsonObject? {
        val places = (kept + reached).filterValues { it.saved }
        if (places.isEmpty() && endedThisVisit.isEmpty()) return null
        return JsonObject().apply {
            places.forEach { (id, tour) -> add(id, tour.resume.toJson().apply { addProperty("revision", tour.revision) }) }
            endedThisVisit.forEach { id -> add(id, JsonObject().apply { addProperty("ended", true) }) }
        }
    }

    private fun restoreTours(saved: JsonObject) {
        for ((id, value) in saved.entrySet()) {
            val tour = value as? JsonObject ?: continue
            if (tour.booleanField("ended")) {
                endedThisVisit.add(id)
            } else {
                val resume = MessageDisplay.Resume.of(tour) ?: continue
                kept.putIfAbsent(id, Kept(tour.longField("revision") ?: continue, resume, saved = true))
            }
        }
    }

    /** Where [delivery] opens: where it stopped this visit, otherwise its first step. */
    private fun openingStep(delivery: InAppDelivery): String = keptFor(delivery)?.resume?.stepId ?: delivery.message.steps.first().id

    /**
     * A kept tour step whose screen is in front waits [ELEMENT_WAIT_MS] for its element, then
     * reports `elementMissing` and ends the tour for the visit; the first step waits for as long
     * as the message lasts (correction 17).
     */
    private fun keptReadyIn(delivery: InAppDelivery, kept: Kept, askedByCustomer: Boolean): Long? {
        val stepId = kept.resume.stepId
        if (kept.elementRevision != delivery.revision) {
            kept.elementRevision = delivery.revision
            kept.elementSince = null
        }
        if (!placeAvailable(delivery, stepId, element = false) || !primerFits(delivery) || !screenFits(delivery, stepId, askedByCustomer)) {
            kept.elementSince = null
            return null
        }
        if (delivery.mode != "tooltip" || elementOf(delivery, stepId) in InAppElements.present) {
            kept.elementSince = null
            return 0L
        }
        if (stepId == delivery.message.steps.first().id) return null
        val since = kept.elementSince ?: elapsed().also {
            kept.elementSince = it
            scrollToElement(delivery, stepId, kept, since = it)
        }
        val left = ELEMENT_WAIT_MS - (elapsed() - since)
        if (left > 0) return left
        // Ended first, so at no moment does it look like one that never started.
        endedThisVisit.add(delivery.messageId)
        this.kept.remove(delivery.messageId, kept)
        visit.timingChanged()
        client.session?.let { session ->
            session.report(session.newReport(delivery.messageId, delivery.revision, "failed").apply {
                addProperty("displayId", kept.resume.displayId)
                addProperty("reason", "elementMissing")
                addProperty("stepId", stepId)
            }, about = delivery)
        }
        return null
    }

    /**
     * During the wait for its element that [kept] began at [since]: scrolls to it as soon as it's
     * there, as it may be further down (format 5.5).
     */
    private fun scrollToElement(delivery: InAppDelivery, stepId: String, kept: Kept, since: Long) {
        val element = elementOf(delivery, stepId) ?: return
        main.launch { scrollTo(element) { kept.elementSince == since && this@InAppScreens.kept[delivery.messageId] === kept } }
    }

    /** Scrolls to [element] once it's marked, while it's still [awaited]. */
    private suspend fun scrollTo(element: String, awaited: () -> Boolean) {
        while (awaited() && !InAppElements.isMarked(element)) delay(200)
        if (!awaited()) return
        val scrolled = client.wrapperElementScroller?.let { askWrapper(it, element) } ?: false
        // The user may have moved on while the wrapper answered.
        if (!scrolled && awaited()) InAppElements.scrollTo(element)
        InAppElements.refreshSoon()
    }

    /** The messages on screen, by messageId. */
    private val onScreen = LinkedHashMap<String, OnScreen>()

    // What the app's elements and placements tell this client, until another replaces it.
    private val changed: () -> Unit = { client.changed() }
    private val placementAdded: (String) -> Unit = { client.placementAdded(it) }
    private val placementInView: (MessageDisplay, Boolean) -> Unit = { display, inView -> onScreen[display.delivery.messageId]?.inView(inView) }

    /** Screens whose layout is followed; before `init`, which may follow the first at once. */
    private val watched = java.util.WeakHashMap<Activity, Unit>()

    init {
        // Ready before the first message, without reading the disk on the main thread.
        disk.launch { visit.load() }
        fontContext = app
        InAppImages.directory = { File(app.cacheDir, "kirora_images") }
        app.registerActivityLifecycleCallbacks(this)
        InAppElements.onChange = changed
        InAppPlacements.onChange = changed
        InAppPlacements.onAdded = placementAdded
        InAppPlacements.onInView = placementInView
        main.launch {
            processLifecycle().addObserver(this@InAppScreens)
            // On screen before this client was made.
            InAppPlacements.present.forEach(client::placementAdded)
            // Already on a screen when created: follow it as if it had just resumed.
            resumed?.get()?.let { activity ->
                watchLayout(activity)
                InAppElements.screen = activity.window?.peekDecorView()?.let { WeakReference(it) }
                client.changed()
            }
        }
    }

    /** Nothing more is drawn. */
    @Volatile private var destroyed = false

    fun destroy() {
        destroyed = true
        app.unregisterActivityLifecycleCallbacks(this)
        closeInbox()
        main.launch {
            processLifecycle().removeObserver(this@InAppScreens)
            // Not closed by the customer: the next client may show them again.
            onScreen.values.toList().forEach { it.display.leave() }
            // What is still closing goes at once.
            main.cancel()
        }
        // Unless a client that replaced this one has set its own by now.
        if (InAppElements.onChange === changed) InAppElements.onChange = null
        if (InAppPlacements.onChange === changed) InAppPlacements.onChange = null
        if (InAppPlacements.onAdded === placementAdded) InAppPlacements.onAdded = null
        if (InAppPlacements.onInView === placementInView) InAppPlacements.onInView = null
    }

    // ---- What the client tells it ------------------------------------------------------------

    /** `trackScreenView(name)`: screen rules match this name now (sdk-interface.md, "Screens"). */
    fun screenViewed(name: String) {
        visit.checkIfLoaded()
        screen = name
        main.launch {
            onScreen.values.toList().forEach { it.display.screenChanged() }
            client.changed()
        }
    }

    /**
     * The app recorded an event, not one from a message (format 4.5): each of [waiting] whose
     * trigger it meets is ready, after any delay, for the rest of the visit.
     */
    fun eventTracked(name: String, properties: Map<String, Any?>?, waiting: Collection<InAppDelivery>) {
        checkVisit()
        val values = properties.orEmpty()
        var met = false
        for (delivery in waiting) {
            val trigger = delivery.message.trigger ?: continue
            if (trigger.event == name && matches(trigger, values) && timing.trigger(delivery.messageId, elapsed(), visible)) met = true
        }
        if (met) {
            visit.timingChanged()
            client.changed()
        }
    }

    override fun placed(delivery: InAppDelivery): Boolean = when (delivery.mode) {
        "inline" -> delivery.placementId in InAppPlacements.present
        "tooltip" -> elementOf(delivery, openingStep(delivery)) in InAppElements.present
        else -> false
    }

    override fun canSkipConfirm(delivery: InAppDelivery): Boolean =
        keptFor(delivery)?.let { it.canSkipConfirm && it.revision == delivery.revision } == true

    override fun closed(messageId: String) {
        // Once on screen, its display forgets it as it goes.
        val was = kept.remove(messageId) != null
        if (endedThisVisit.remove(messageId) || was) visit.timingChanged()
    }

    override fun askedAgain(messageId: String) {
        if (endedThisVisit.remove(messageId)) visit.timingChanged()
    }

    override fun sessionReset() = visit.sessionReset()

    /** Another user signed in, or this one out: events and counts start again. */
    override fun visitEnded() {
        visit.ended()
    }

    // ---- InAppPresenter -----------------------------------------------------------------------

    override fun readyIn(delivery: InAppDelivery, askedByCustomer: Boolean): Long? {
        if (destroyed) return null
        checkVisit()
        if (delivery.messageId in endedThisVisit) return null
        keptFor(delivery)?.let { return keptReadyIn(delivery, it, askedByCustomer) }
        if (!placeAvailable(delivery) || !primerFits(delivery)) return null
        val onPage = screenFits(delivery, delivery.message.steps.first().id, askedByCustomer)
        if (askedByCustomer) return if (onPage) 0L else null
        val left = timing.readyIn(delivery, onPage, elapsed(), visible)
        return if (left == Long.MAX_VALUE) null else left
    }

    override fun fitsNow(delivery: InAppDelivery, askedByCustomer: Boolean): Boolean {
        if (delivery.messageId in endedThisVisit) return false
        val stepId = openingStep(delivery)
        return placeAvailable(delivery, stepId) && primerFits(delivery) && screenFits(delivery, stepId, askedByCustomer)
    }

    /**
     * Whether the screen in front suits [delivery] on [stepId]: one of the step's own screens where
     * it has them, for a tour (correction 17); otherwise the message's screen rules, unless the
     * customer [askedByCustomer] for it (on demand, or a follow-on).
     */
    private fun screenFits(delivery: InAppDelivery, stepId: String, askedByCustomer: Boolean): Boolean {
        val own = delivery.message.step(stepId)?.screens ?: return askedByCustomer || rulesMatch(delivery.message.pageRules)
        return rulesMatch(PageRules(include = own, exclude = null))
    }

    override suspend fun show(delivery: InAppDelivery, session: InAppSession): InAppPresenter.Shown = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { continuation ->
            if (destroyed) error("The client is gone")
            val entry = OnScreen(delivery, session, resumeFor(delivery)) { outcome ->
                if (continuation.isActive) continuation.resume(outcome)
            }
            // Expired before it could open: it's settled already.
            if (entry.display.isGone) return@suspendCancellableCoroutine
            onScreen[delivery.messageId] = entry
            try {
                entry.start()
                // On screen again: its step is the display's to keep now.
                kept.remove(delivery.messageId)
            } catch (e: Exception) {
                onScreen.remove(delivery.messageId)
                entry.end(animated = false)
                throw e
            }
            continuation.invokeOnCancellation {
                // Signed out, or the session ended: off the screen at once.
                main.launch {
                    if (onScreen[delivery.messageId] === entry) entry.display.takeDown()
                }
            }
        }
    }

    /** The display of [messageId] on screen, for tests. */
    @VisibleForTesting
    internal fun displayForTesting(messageId: String): MessageDisplay? = onScreen[messageId]?.display

    override fun takeDown(messageId: String) {
        main.launch { onScreen[messageId]?.display?.takeDown() }
    }

    // ---- When a delivery fits -----------------------------------------------------------------

    private fun elapsed() = SystemClock.elapsedRealtime()

    /** Where it would go is there: a screen for most, the placement or the element for the others. */
    private fun placeAvailable(delivery: InAppDelivery, stepId: String = delivery.message.steps.first().id, element: Boolean = true): Boolean = when (delivery.mode) {
        "inline" -> delivery.placementId in InAppPlacements.present
        "tooltip" -> resumed?.get() != null && (!element || elementOf(delivery, stepId) in InAppElements.present)
        else -> resumed?.get() != null
    }

    private fun elementOf(delivery: InAppDelivery, stepId: String): String? =
        delivery.message.step(stepId)?.target?.elementId ?: delivery.message.display.elementId

    /** A push primer only while notifications are off for the app, and push is set up (format 4.6). */
    private fun primerFits(delivery: InAppDelivery): Boolean =
        !delivery.message.pushPrimer || !NotificationManagerCompat.from(app).areNotificationsEnabled()

    /**
     * Whether the latest screen qualifies (format 4.4): no exclude rule matches, and include is
     * absent or one of its rules does. Only rules for Android or any platform count. One too slow
     * to tell holds the message back: it's never shown where it may not belong.
     */
    private fun rulesMatch(rules: PageRules?): Boolean {
        rules ?: return true
        val name = screen.orEmpty()
        if (rules.exclude?.any { matches(it, name) != false } == true) return false
        return rules.include == null || rules.include.any { matches(it, name) == true }
    }

    private fun matches(rule: PageRule, name: String): Boolean? {
        if (rule.platform != "android" && rule.platform != "any") return false
        return rule.matches(name, later = changed)
    }

    /** Every rule matches the event's properties (format 4.5). */
    private fun matches(trigger: Trigger, properties: Map<String, Any?>): Boolean = trigger.where.all { rule ->
        val actual = properties[rule.property]
        when (rule.operator) {
            "equals" -> when (val expected = rule.value) {
                is Double -> actual is Number && actual.toDouble() == expected
                else -> actual == expected
            }
            "lte" -> actual is Number && rule.value is Double && actual.toDouble() <= rule.value
            "gte" -> actual is Number && rule.value is Double && actual.toDouble() >= rule.value
            else -> false
        }
    }

    // ---- The app's screens --------------------------------------------------------------------

    override fun onStart(owner: LifecycleOwner) {
        visible = true
        timing.visible(true, elapsed())
        // A copy: one may close as it comes back in view.
        onScreen.values.toList().forEach { it.visibilityChanged() }
        client.changed()
    }

    override fun onStop(owner: LifecycleOwner) {
        visible = false
        timing.visible(false, elapsed())
        // The app may be ended in the background: what the delays counted is kept.
        visit.timingChanged()
        onScreen.values.toList().forEach { it.visibilityChanged() }
    }

    override fun onActivityResumed(activity: Activity) {
        // The SDK's own, which nobody sees: nothing is drawn over it.
        if (activity is KiroraPushTrampolineActivity) return
        resumed = WeakReference(activity)
        watchLayout(activity)
        // A message on screen follows the app to the screen in front, keeping its step and answers.
        onScreen.values.toList().forEach { it.rehost(activity) }
        // Only this screen's elements count from now on.
        InAppElements.screen = activity.window?.peekDecorView()?.let { WeakReference(it) }
        inboxToReopen?.let {
            inboxToReopen = null
            openInbox(it)
        }
        client.changed()
    }

    override fun onActivityPaused(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
        val root = activity.window?.peekDecorView()
        if (root != null && InAppElements.screen?.get() === root) InAppElements.screen = null
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
        onScreen.values.toList().forEach { it.activityGone(activity) }
        inboxGone(activity)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    /** Elements marked on views move with layout and scrolling: where they are is read again. */
    private fun watchLayout(activity: Activity) {
        if (watched.containsKey(activity)) return
        watched[activity] = Unit
        val observer = activity.window?.decorView?.viewTreeObserver ?: return
        observer.addOnGlobalLayoutListener { if (InAppElements.viewIds().isNotEmpty()) InAppElements.refreshSoon() }
        observer.addOnScrollChangedListener { if (InAppElements.viewIds().isNotEmpty()) InAppElements.refreshSoon() }
    }

    // ---- A message on screen ------------------------------------------------------------------

    private inner class OnScreen(
        val delivery: InAppDelivery,
        val session: InAppSession,
        resume: MessageDisplay.Resume?,
        private val settle: (InAppPresenter.Shown) -> Unit
    ) : DisplayHooks, HostedMessage {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        override val display = MessageDisplay(delivery, this, scope, now = ::elapsed, resume = resume)
        private var host: MessageHost? = null
        private var swiped = false
        private var inView = false
        private var hostInView = false

        fun start() {
            if (delivery.mode == "inline") {
                val placementId = delivery.placementId ?: error("No placement")
                if (InAppPlacements.shown.containsKey(placementId)) error("The placement is in use")
                InAppPlacements.shown[placementId] = display
            } else {
                open(resumed?.get() ?: error("No screen to draw on"))
            }
            display.opened()
        }

        /** Throws when it can't be drawn on [activity]. */
        private fun open(activity: Activity) {
            // Known first: a message that closes as it opens must find its window to close.
            val next = hostFor(activity).also { host = it }
            next.open()
            if (display.isGone) next.close(animated = false)
        }

        private fun hostFor(activity: Activity): MessageHost = when (delivery.mode) {
            "modal", "fullscreen" -> DialogHost(activity, this, main)
            else -> OverlayHost(activity, this, main)
        }

        /** The app moved to [activity]: a modal, banner or tooltip goes with it. */
        fun rehost(activity: Activity) {
            if (delivery.mode == "inline" || display.isGone) return
            if (host?.activity === activity) return
            host?.close(animated = false)
            host = null
            // One that finishes as it resumes: it goes to the next screen.
            if (activity.isFinishing || activity.isDestroyed) return
            try {
                open(activity)
            } catch (e: Exception) {
                // The app's own callback is running: nothing may be thrown into it.
                KiroraLogger.w("An in-app message could not follow the app to its new screen", e)
                host?.close(animated = false)
                host = null
            }
        }

        fun activityGone(activity: Activity) {
            if (host?.activity === activity) {
                host?.close(animated = false)
                host = null
                inViewNow(false)
            }
        }

        /** The host's own view of whether it can be seen; counted only while the app is visible. */
        override fun inView(isInView: Boolean) {
            hostInView = isInView
            inViewNow(isInView && visible)
        }

        fun visibilityChanged() = inViewNow(hostInView && visible)

        private fun inViewNow(isInView: Boolean) {
            if (isInView == inView) return
            inView = isInView
            display.inView(isInView)
        }

        override fun swiped() {
            swiped = true
        }

        override fun whileLoading(change: (Boolean) -> Unit) {
            if (!display.loading) return
            change(true)
            scope.launch {
                snapshotFlow { display.loading }.first { !it }
                change(false)
            }
        }

        /** Gone: its host goes, after its closing transition unless it was swiped away. */
        fun end(animated: Boolean) {
            if (delivery.mode == "inline") {
                delivery.placementId?.let { if (InAppPlacements.shown[it] === display) InAppPlacements.shown.remove(it) }
            }
            host?.close(animated = animated && !swiped)
            host = null
            scope.cancel()
        }

        // DisplayHooks

        override fun newReport(type: String): JsonObject = session.newReport(delivery.messageId, delivery.revision, type)

        override fun report(report: JsonObject, own: Boolean) = session.report(report, own, about = delivery)

        override fun stepReached() {
            if (!ownScreens(delivery)) return
            reached[delivery.messageId] = Kept(delivery.revision, display.resume(), saved = true)
            visit.timingChanged()
        }

        override fun openLink(url: String): Boolean = links.open(url)

        override fun track(name: String, properties: JsonObject?) {
            @Suppress("UNCHECKED_CAST")
            val values = properties?.let { Gson().fromJson(it, Map::class.java) as Map<String, Any?> }
            client.trackFromMessage(name, values)
        }

        override fun copyText(text: String) {
            try {
                val clipboard = app.getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText(null, text))
            } catch (e: Exception) {
                KiroraLogger.w("Could not copy a message's text", e)
            }
        }

        override fun requestReview() {
            val activity = resumed?.get() ?: return
            requestPlayReview(activity)
        }

        override suspend fun requestPush(marketingConsent: Boolean) {
            val activity = resumed?.get() ?: return
            // Whoever tapped it: another may sign in while the system asks.
            val user = session.user
            suspendCancellableCoroutine { continuation ->
                client.requestPushPermission(activity) { result ->
                    // Marketing consent only with the permission, and only when the button says so (format 9.7).
                    // Recorded even if the message closes meanwhile, and its next actions don't wait for it.
                    if (result == PushPermission.GRANTED && marketingConsent) recordPushConsent(user)
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
        }

        override fun runAction(action: KiroraInAppAction): Boolean {
            val handler = client.handleInAppAction ?: run {
                KiroraLogger.d("A message ran the app action \"${action.action}\", but handleInAppAction is not set")
                return false
            }
            return try {
                handler(action)
                true
            } catch (e: Exception) {
                KiroraLogger.e("Error in handleInAppAction", e)
                false
            }
        }

        override fun fits(stepId: String): Boolean = screenFits(delivery, stepId, session.askedFor(delivery.messageId))

        override fun elementPresent(stepId: String): Boolean {
            if (delivery.mode != "tooltip") return true
            val element = elementOf(delivery, stepId) ?: return false
            InAppElements.refresh()
            return InAppElements.bounds(element) != null
        }

        override suspend fun awaitElement(stepId: String): Boolean = coroutineScope {
            val element = elementOf(delivery, stepId) ?: return@coroutineScope false
            // Counted only while a screen is in front.
            var since: Long? = null
            var scrolling: Job? = null
            while (!elementPresent(stepId)) {
                if (resumed?.get() == null) {
                    since = null
                    scrolling?.cancel()
                } else {
                    val began = since ?: elapsed().also {
                        since = it
                        scrolling = launch { scrollTo(element) { true } }
                    }
                    if (elapsed() - began >= ELEMENT_WAIT_MS) {
                        // Known before it goes, so it's not taken for one that may show again this visit.
                        endedThisVisit.add(delivery.messageId)
                        scrolling?.cancel()
                        return@coroutineScope false
                    }
                }
                delay(100)
            }
            scrolling?.cancel()
            true
        }

        override val displayedBefore: Boolean
            get() {
                checkVisit()
                return visit.hasShown(delivery.messageId)
            }

        override fun noteDisplayed() {
            checkVisit()
            timing.displayed(delivery.messageId)
            if (delivery.isInlineOrBanner) visit.noteShown(delivery.messageId)
            visit.timingChanged()
        }

        override fun kiroraNow(): Long = session.kiroraNow()

        override fun announce(text: String) {
            resumed?.get()?.window?.decorView?.let { view ->
                @Suppress("DEPRECATION")
                view.announceForAccessibility(text)
            }
        }

        override fun gone(outcome: InAppPresenter.Shown) {
            if (onScreen[delivery.messageId] === this) onScreen.remove(delivery.messageId)
            reached.remove(delivery.messageId)
            if (outcome.keepForVisit && !outcome.closed) {
                val isSnoozed = outcome.snoozedForMs != null
                val resume = if (isSnoozed) display.resume() else display.resumeWithAutoDismissLeft()
                kept[delivery.messageId] = Kept(
                    delivery.revision, resume, saved = ownScreens(delivery),
                    canSkipConfirm = delivery.isInlineOrBanner && resume.isPartWay && !isSnoozed
                )
            } else {
                kept.remove(delivery.messageId)
            }
            visit.timingChanged()
            end(animated = true)
            settle(outcome)
        }
    }

    private fun recordPushConsent(user: SignedInUser) {
        main.launch {
            try {
                client.setPushConsent(user, true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KiroraLogger.w("Could not record push consent from a message", e)
            }
        }
    }

    // ---- The inbox panel ----------------------------------------------------------------------

    private var inboxWindow: ComponentDialog? = null
    /** The screen [inboxWindow] is over, and what the panel does. */
    private var inboxOver: Pair<WeakReference<Activity>, InboxActions>? = null
    /** To open on the next screen in front: asked for before there was one, or open as its screen was recreated (a rotation, say). */
    private var inboxToReopen: InboxActions? = null

    /** Opens Kirora's inbox panel over the screen in front, or the next one while there is none (sdk-interface.md, `openInbox()`). */
    fun openInbox(actions: InboxActions) {
        main.launch {
            val activity = resumed?.get()?.takeUnless { it.isFinishing || it.isDestroyed }
            if (inboxWindow?.isShowing == true) {
                if (activity == null || inboxOver?.first?.get() === activity) return@launch
                // Left open on a screen behind this one.
                dismissInbox()
            }
            if (activity == null) {
                inboxToReopen = actions
                return@launch
            }
            try {
                // Where a link leads in the app, the panel would cover it; over a browser's page it can stay.
                val closing = actions.closingOnLinks(::closeInbox)
                inboxOver = WeakReference(activity) to actions
                inboxWindow = inAppWindow(activity, "inbox", ::closeInbox, ::closeInbox) { InboxPanel(InAppInboxUi.view.value, closing) }.also { dialog ->
                    dialog.setOnDismissListener { if (inboxWindow === dialog) inboxWindow = null }
                    dialog.window?.setWindowAnimations(R.style.Kirora_InboxFade)
                    dialog.show()
                }
            } catch (e: Exception) {
                KiroraLogger.w("Could not open the inbox", e)
            }
        }
    }

    /** [activity] is destroyed, and the panel's window with it. */
    private fun inboxGone(activity: Activity) {
        val (over, actions) = inboxOver ?: return
        if (over.get() !== activity) return
        if (inboxWindow != null && activity.isChangingConfigurations) inboxToReopen = actions
        dismissInbox()
    }

    fun closeInbox() {
        main.launch {
            inboxToReopen = null
            dismissInbox()
        }
    }

    private fun dismissInbox() {
        val dialog = inboxWindow ?: return
        inboxOver = null
        inboxWindow = null
        try {
            dialog.dismiss()
        } catch (_: Exception) {
            // Already gone with its screen.
        }
    }

    private companion object {
        /** How long a tour's later step waits for its element on its screen (correction 17). */
        const val ELEMENT_WAIT_MS = 5_000L
    }
}

