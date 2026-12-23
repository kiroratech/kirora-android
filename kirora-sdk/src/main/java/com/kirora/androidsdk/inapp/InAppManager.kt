package com.kirora.androidsdk.inapp

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.kirora.androidsdk.identity.Identity
import com.kirora.androidsdk.identity.SignedInUser
import com.kirora.androidsdk.inapp.ui.InAppScreens
import com.kirora.androidsdk.model.AuthFailureReason
import com.kirora.androidsdk.model.KiroraError
import com.kirora.androidsdk.net.KiroraApiService
import com.kirora.androidsdk.utils.KiroraLogger
import com.kirora.androidsdk.utils.SdkInfo
import com.kirora.androidsdk.utils.runOnMain
import com.kirora.androidsdk.utils.stringField
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * In-app messages for this client (sdk-interface.md, "In-app messages"): one [InAppSession] for
 * the user signed in, its stream open only while the app is in the foreground, and the reports
 * that outlive it. Not created when the app sets `inApp` off.
 */
internal class InAppManager(
    directory: File,
    private val api: () -> KiroraApiService?,
    private val identity: Identity,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long,
    trackingAllowed: () -> Boolean,
    private val onAuthFailure: (AuthFailureReason, SignedInUser) -> Unit,
    private val processLifecycle: () -> Lifecycle,
    startPaused: Boolean = false,
    /** The app's version, as push registration sends it; null when it has none. */
    private val appVersion: () -> String? = { null },
    private val timing: InAppDependencies.Timing = InAppDependencies.Timing(),
    /** What the app lets a delivery use (format 9.7, 17.4). */
    private val allowed: () -> Allowed = { Allowed.NONE },
    /** Tells the app's in-app listeners (format 15.6). */
    private val signal: (InAppSignal) -> Unit = {},
    /** The inbox changed, or went with its user. */
    private val inboxChanged: (InboxView) -> Unit = {}
) : DefaultLifecycleObserver {
    /** What the inbox holds now; empty with nobody signed in. */
    @Volatile var inbox: InboxView = InboxView.EMPTY
        private set

    /** Synchronized, so a list from before a sign-out never follows the empty one. */
    @Synchronized
    internal fun inboxNow(view: InboxView) {
        inbox = view
        runCatching { inboxChanged(view) }
    }

    /**
     * Deletes saved files, one after another, off the caller's thread, which is often the main one.
     * Never cancelled: a client destroyed just after a sign-out must still delete.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val files = CoroutineScope(SupervisorJob() + io.limitedParallelism(1))
    /** The last deletion asked for: the next session reads its files after it. */
    private var cleanup: Job? = null
    private val stateFile = JsonFile(File(directory, "state.json"))
    private val closedFile = JsonFile(File(directory, "closed.json"))

    val reports = InAppReports(
        file = JsonFile(File(directory, REPORTS_FILE)),
        api = api,
        identity = identity,
        scope = scope,
        io = io,
        trackingAllowed = trackingAllowed,
        onAuthFailure = onAuthFailure,
        clock = clock
    )

    private val sessions = MutableStateFlow<InAppSession?>(null)

    /** The signed-in user's; null with nobody signed in. */
    var session: InAppSession?
        get() = sessions.value
        private set(value) { sessions.value = value }

    /** The app is in the foreground: the stream is open only then. Changed, and told to [session], under [streamLock]. */
    private var foreground = false
    private val streamLock = Any()
    /** The workspace has in-app off (`IN_APP_DISABLED`): no stream until the app starts again. */
    @Volatile var disabled = false
        private set
    @Volatile private var destroyed = false
    /** `pauseInApp()`: nothing new is confirmed or shown until `resumeInApp()` (format 14.9). */
    @Volatile var paused = startPaused
        private set

    /** Draws messages; set by the display modes. */
    @Volatile var presenter: InAppPresenter? = null
        set(value) {
            field = value
            session?.changed()
        }

    /** Placements the app has added, for the editor's list (format 13.1). */
    private val placements = LinkedHashSet<String>()
    /** Those Kirora has. With [placements] and [placementsSending], under [placements]' lock. */
    private val placementsSent = HashSet<String>()
    private var placementsSending = false

    /** Watches the app's lifecycle, from the main thread. */
    fun start() {
        runOnMain {
            if (!destroyed) processLifecycle().addObserver(this)
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        synchronized(streamLock) {
            foreground = true
            session?.let(::openStream)
        }
        // Reports made while the app was away go now.
        reports.send(now = true)
    }

    override fun onStop(owner: LifecycleOwner) {
        synchronized(streamLock) {
            foreground = false
            session?.foreground(false)
        }
    }

    /** Under [streamLock]. */
    private fun openStream(session: InAppSession) {
        if (foreground && !disabled) session.foreground(true)
    }

    /**
     * [user] signed in: their stream opens. Another user's session ends first, with what is
     * saved for them (sdk-interface.md, "Signing out"). The same user keeps theirs.
     */
    @Synchronized
    fun signedIn(user: SignedInUser) {
        // They may have signed out, or been replaced, since this sign-in began.
        if (destroyed || identity.user !== user) return
        val current = session
        if (current != null && current.user === user && !current.ended) {
            // Theirs still, with what's on screen: only a stream stopped by the old token opens again.
            // Told even if it isn't stopped yet: the old token's refusal may be being handled now.
            current.resume()
            synchronized(streamLock) { openStream(current) }
            reports.send(now = true)
            return
        }
        if (current != null) {
            current.end()
            if (current.user.subject != user.subject) deleteSaved()
        }
        reports.keepOnlyOf(user.subject)
        if (current?.user?.subject != user.subject) {
            // Only when another user is replaced: the first sign-in after a restart keeps the visit
            // it restored (what was shown, triggers, delays). That visit is tied to the analytics
            // session, which starts again for anyone else, so it's never another user's.
            if (current != null) presenter?.visitEnded()
            inboxNow(InboxView.EMPTY)
        }
        val next = newSession(user)
        // Together, so the app coming to the front meanwhile opens its stream too.
        synchronized(streamLock) {
            session = next
            openStream(next)
        }
        // What it restored, now that it's this client's session.
        next.publishInboxLater()
        reports.send()
    }

    /** [user] signed out: the stream closes, and their held messages, state version and unsent reports are forgotten. */
    @Synchronized
    fun signedOut(user: SignedInUser) {
        val current = session
        // Theirs, or an earlier user's whom their own sign-in, still under way, was to replace.
        if (current != null && current.user !== identity.user) {
            current.end()
            if (current.user.subject != user.subject) reports.forget(current.user.subject)
            deleteSaved()
            session = null
            presenter?.visitEnded()
            (presenter as? InAppScreens)?.closeInbox()
            inboxNow(InboxView.EMPTY)
        } else {
            if (current == null) presenter?.visitEnded()
            // Saved for them by an earlier process, before this one signed anyone in.
            forgetSavedFor(user.subject)
        }
        reports.forget(user.subject)
    }

    /** The customer asked to load the inbox again: a stream that had stopped is tried once more too. */
    fun retryInbox() {
        session?.let {
            it.resume()
            synchronized(streamLock) { openStream(it) }
        }
        reports.send(now = true)
    }

    /** Back online: reconnects and sends without waiting out a backoff, but never a wait Kirora asked for. */
    fun networkAvailable() {
        session?.networkAvailable()
        reports.send(now = true)
    }

    /** Tracking consent changed: withdrawn, unsent displays and clicks are forgotten; granted, what waits goes. */
    fun trackingChanged(allowed: Boolean) {
        if (allowed) {
            reports.send(now = true)
            return
        }
        reports.forgetTracking()
        val current = session
        if (current != null) {
            current.forgetUnreadable()
        } else {
            files.launch { for (file in listOf(stateFile, closedFile)) synchronized(file) { if (file.unreadable()) file.write(null) } }
        }
    }

    /** Consent withdrawn ended Kirora's session: nothing saved with it stays on the device. */
    fun sessionReset() {
        presenter?.sessionReset()
    }

    fun setPaused(paused: Boolean) {
        this.paused = paused
        session?.changed()
    }

    /**
     * The app added a placement: Kirora hears of a new one at once while connected (`PUT
     * /in-app/sdk-details`), or at the next Connect otherwise (format 13.1).
     */
    fun placementAdded(placementId: String) {
        if (!DeliveryCheck.ID.matches(placementId) || !synchronized(placements) { placements.add(placementId) }) return
        session?.changed()
        sendPlacements()
    }

    /** Kirora has the placements in [details], from Connect or a later update. */
    private fun placementsSent(details: JsonObject) {
        synchronized(placements) { (details.get("placements") as? JsonArray)?.forEach { placementsSent.add(it.asString) } }
    }

    /** Whether some placement is still to be sent; when none is, or on giving up, the next one starts again. */
    private fun placementsLeft(giveUp: Boolean = false): Boolean = synchronized(placements) {
        (!giveUp && !placementsSent.containsAll(placements)).also { placementsSending = it }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun sendPlacements() {
        synchronized(placements) {
            if (placementsSending) return
            placementsSending = true
        }
        scope.launch {
            // Whoever is signed in when a stream connects.
            val current = sessions.flatMapLatest { session -> session?.connected?.map { if (it != null) session else null } ?: flowOf(null) }.filterNotNull().first()
            var failed = false
            // Again for any added while the last was on its way. That Connect may have sent them all.
            while (placementsLeft(giveUp = failed)) {
                failed = try {
                    val details = sdkDetails()
                    val response = api()?.let { service -> identity.authorized(current.user) { auth -> service.putInAppSdkDetails(details, auth) } }
                    if (response?.isSuccessful == true) placementsSent(details)
                    if (response != null && !response.isSuccessful) {
                        KiroraLogger.d("In-app placements not sent (HTTP ${response.code()}); sent at the next connect")
                    }
                    response?.isSuccessful != true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    KiroraLogger.d("In-app placements not sent; sent at the next connect (${e.message})")
                    true
                }
            }
        }
    }

    /** The app recorded an event, not one from a message: a waiting delivery may be triggered by it (format 4.5). */
    fun eventTracked(name: String, properties: Map<String, Any?>?) {
        val screens = presenter as? InAppScreens ?: return
        val copy = properties?.toMap()
        session?.waiting { screens.eventTracked(name, copy, it) }
    }

    /** `trackScreenView(name)`: screen rules match this name now. */
    fun screenViewed(name: String) {
        (presenter as? InAppScreens)?.screenViewed(name)
    }

    /**
     * `showMessage(campaignId)`: Kirora shows that campaign's message now (correction 16). Throws
     * Kirora's error. It waits up to 10 seconds for a sign-in called before it and the stream; with nobody signed in, it's for
     * whoever signs in next in that time. Nothing is asked, and nothing thrown, when no stream
     * connects in time, when one signed-in user changes to another meanwhile, or while paused.
     */
    suspend fun showMessage(campaignId: String) {
        val current = withTimeoutOrNull(SHOW_WAIT_MS) {
            // So the message is asked for as that user.
            identity.settled()
            connectedSession()
        } ?: return
        current.showNow { api, streamId, auth ->
            api.showInAppOnDemand(JsonObject().apply {
                addProperty("campaignId", campaignId)
                addProperty("streamId", streamId)
            }, auth)
        }
    }

    /**
     * The signed-in user's session once its stream is connected; null when another user takes
     * their place first. Signing in again as the same user, with a new token, keeps waiting.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun connectedSession(): InAppSession? {
        var subject = identity.user?.subject
        var changed = false
        val found = sessions
            .flatMapLatest { session -> session?.connected?.map { session to it } ?: flowOf(null to null) }
            .first { (session, streamId) ->
                val user = identity.user
                if (subject == null) subject = user?.subject
                changed = user != null && user.subject != subject
                // One still ending after a sign-out or a switch is no one's now.
                changed || (streamId != null && user != null && session?.user === user)
            }
        return if (changed) null else found.first
    }

    private fun signedInSession(): InAppSession = session ?: throw KiroraError("nobody is signed in")

    suspend fun markInboxRead(messageId: String, read: Boolean) = signedInSession().markInboxRead(messageId, read)

    suspend fun markAllInboxRead() = signedInSession().markAllInboxRead()

    suspend fun deleteInboxMessage(messageId: String) = signedInSession().deleteInboxMessage(messageId)

    suspend fun fetchNextInboxPage() = signedInSession().fetchNextInboxPage()

    /** Marks it read and reports the click; the link to open, if any. */
    suspend fun openInboxMessage(messageId: String, button: Int?): String? = session?.openInboxMessage(messageId, button)

    /** `destroy()`: the stream closes and nothing more is sent; what is saved stays for the next client. */
    @Synchronized
    fun destroy() {
        destroyed = true
        (presenter as? InAppScreens)?.destroy()
        session?.end()
        session = null
        reports.stop()
        runOnMain { processLifecycle().removeObserver(this) }
    }

    /** The SDK details object (format 13.1). */
    fun sdkDetails(): JsonObject = JsonObject().apply {
        addProperty("platform", PLATFORMS[SdkInfo.name] ?: "android")
        // Three numbers only: a pre-release (`0.2.0-rc.1`) counts as its release, as Kirora reads the header.
        addProperty("sdkVersion", SdkInfo.version.split('-', '+').first())
        addProperty("format", DeliveryCheck.FORMAT)
        add("placements", JsonArray().apply { synchronized(placements) { placements.forEach { add(it) } } })
        appVersion()?.let { version ->
            add("app", JsonObject().apply {
                // What the app runs on, under a wrapper too: the platform above names the wrapper.
                addProperty("platform", "android")
                addProperty("version", version)
            })
        }
    }

    private fun newSession(user: SignedInUser): InAppSession = InAppSession(
        user,
        InAppDependencies(
            api = api,
            identity = identity,
            io = io,
            clock = clock,
            stateFile = stateFile,
            closedFile = closedFile,
            reports = reports,
            sdkDetails = ::sdkDetails,
            sdkDetailsSent = ::placementsSent,
            onAuthFailure = onAuthFailure,
            onDisabled = {
                disabled = true
                turnedOff(user)
            },
            presenter = { presenter },
            paused = { paused },
            allowed = allowed,
            signal = signal,
            inboxChanged = { view -> synchronized(this) { if (session?.user === user && !disabled) inboxNow(view) } },
            timing = timing
        ),
        cleanup
    )

    /**
     * Off for the workspace: nothing of the inbox is shown, and nothing saved for in-app stays but
     * the customer's answers still to send, as with in-app off in the app.
     */
    @Synchronized
    private fun turnedOff(user: SignedInUser) {
        (presenter as? InAppScreens)?.closeInbox()
        inboxNow(InboxView.EMPTY)
        presenter?.visitEnded()
        reports.keepOnlyAnswers()
        session?.takeIf { it.user === user }?.end()
        deleteSaved()
    }

    /** Signed out with nobody signed in, as after a relaunch: whoever's was saved goes. */
    @Synchronized
    fun signedOutWithNobody() {
        if (session != null) return
        presenter?.visitEnded()
        deleteSaved()
        reports.forgetAll()
    }

    /** Deletes what the session just ended saved: its own writes stopped with it. */
    private fun deleteSaved() {
        cleanup = files.launch {
            for (file in listOf(stateFile, closedFile)) synchronized(file) { file.write(null) }
        }
    }

    /** What an earlier process saved for [subject], who has now signed out. */
    private fun forgetSavedFor(subject: String) {
        cleanup = files.launch {
            for (file in listOf(stateFile, closedFile)) {
                synchronized(file) {
                    val isTheirs = try {
                        (file.load() as? JsonObject)?.stringField("subject") == subject
                    } catch (_: IOException) {
                        // It may be theirs, so it goes whole rather than stay on the device.
                        true
                    }
                    if (isTheirs) file.write(null)
                }
            }
        }
    }

    private fun runOnMain(block: () -> Unit) = runOnMain("Could not update the in-app lifecycle observer", block)

    companion object {
        /** The longest a message asked for waits for a sign-in and the stream. */
        const val SHOW_WAIT_MS = 10_000L

        /** The details object's platform for each `Kirora-SDK` name; Kirora goes by the header. */
        private val PLATFORMS = mapOf(
            "kirora-android" to "android",
            "kirora-react-native" to "reactNative",
            "kirora-expo" to "expo",
            "kirora-flutter" to "flutter"
        )

        const val REPORTS_FILE = "reports.json"

        /**
         * Where in-app state is kept for a client's namespace: no-backup files, like its database.
         * The client's folder, inside the no-backup folder. Worked out from the app's data folder
         * without asking `noBackupFilesDir`, which checks and makes the folder on the disk: this
         * runs on the main thread. Writing a file makes the folders it needs.
         */
        fun directory(app: android.content.Context, namespace: String) =
            File(File(app.applicationInfo.dataDir, "no_backup"), "kirora_in_app_$namespace")
    }
}
