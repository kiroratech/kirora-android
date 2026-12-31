package com.kirora.androidsdk.inapp

import com.kirora.androidsdk.Kirora.Companion.appCallback
import com.kirora.androidsdk.identity.Identity
import com.kirora.androidsdk.inapp.ui.InAppScreens
import com.kirora.androidsdk.inapp.ui.InboxActions
import com.kirora.androidsdk.inapp.ui.activeColorScheme
import com.kirora.androidsdk.model.KiroraColorScheme
import com.kirora.androidsdk.model.KiroraError
import com.kirora.androidsdk.model.KiroraInAppEvent
import com.kirora.androidsdk.model.KiroraInboxState
import com.kirora.androidsdk.model.KiroraInboxTheme
import com.kirora.androidsdk.ui.InAppInboxUi
import com.kirora.androidsdk.utils.KiroraLogger
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the public in-app and inbox methods do, for one client: its listeners, the inbox panel, and
 * the calls an app's own list or the SDK's makes. [InAppManager] does the work behind them.
 */
internal class InAppCalls(
    private val identity: Identity,
    /** The client's work: cancelled with it. */
    private val scope: CoroutineScope,
    /** Outlives the client, so the app hears of what it asked. */
    private val callbackScope: CoroutineScope,
    /** Why the client is disabled, if it is. */
    private val setupError: () -> String?
) {
    /** Null when the app turned in-app off (`inApp`). */
    @Volatile var manager: InAppManager? = null
        private set
    @Volatile private var ended = false

    private val inAppListeners = CopyOnWriteArrayList<(KiroraInAppEvent) -> Unit>()
    private val inboxListeners = CopyOnWriteArrayList<(KiroraInboxState) -> Unit>()

    /** [openInbox] waiting for a sign-in, until it opens. */
    @Volatile private var openingInbox: Job? = null

    private val screens: InAppScreens? get() = manager?.presenter as? InAppScreens

    /** This client's [openInbox], by which it knows whether Kirora's inbox parts are still its own. */
    private val ownOpenInbox: () -> Unit = ::openInbox

    /** In-app is on, and no other client has taken Kirora's parts over since. */
    private val isActive: Boolean get() = !ended && InAppInboxUi.open === ownOpenInbox

    // ---- The client's life ---------------------------------------------------------------------

    /**
     * In-app is on, drawn as [colorScheme] says, with [theme] over the workspace's and the inbox's
     * own words in [language].
     * [keepsUser]: the client it replaces hands over its user.
     */
    fun start(manager: InAppManager, theme: KiroraInboxTheme?, colorScheme: KiroraColorScheme, language: String?, keepsUser: Boolean) {
        this.manager = manager
        val inboxTheme = theme?.let(::checked)
        val inboxLanguage = language?.validLanguageTagOrNull()
        synchronized(InAppInboxUi) {
            InAppInboxUi.open = ownOpenInbox
            InAppInboxUi.actions = { inboxActions }
            // Before anything draws, so nothing shows first without them.
            InAppInboxUi.theme.value = inboxTheme
            InAppInboxUi.language.value = inboxLanguage
            activeColorScheme.value = colorScheme
        }
        // The last client's user isn't this one's: their inbox leaves the screen now, not at the next sign-in.
        if (!keepsUser) mainThread { if (InAppInboxUi.open === ownOpenInbox) InAppInboxUi.view.value = InboxView.EMPTY }
    }

    /** The client is destroyed. */
    fun end() {
        ended = true
        manager?.destroy()
        synchronized(InAppInboxUi) {
            if (InAppInboxUi.open !== ownOpenInbox) return
            InAppInboxUi.open = null
            InAppInboxUi.actions = null
        }
        mainThread {
            // Locked, as a client that replaces this one may be setting its own on another thread.
            synchronized(InAppInboxUi) {
                if (InAppInboxUi.open == null) {
                    InAppInboxUi.view.value = InboxView.EMPTY
                    InAppInboxUi.theme.value = null
                    InAppInboxUi.language.value = null
                    activeColorScheme.value = KiroraColorScheme.SYSTEM
                }
            }
        }
    }

    fun setColorScheme(scheme: KiroraColorScheme) {
        synchronized(InAppInboxUi) { if (isActive) activeColorScheme.value = scheme }
    }

    // ---- Messages ------------------------------------------------------------------------------

    suspend fun showMessage(campaignId: String) {
        val manager = manager ?: return
        withKiroraErrors("the message could not be shown") { manager.showMessage(campaignId) }
    }

    fun addInAppListener(listener: (KiroraInAppEvent) -> Unit) {
        inAppListeners.addIfAbsent(listener)
    }

    fun removeInAppListener(listener: (KiroraInAppEvent) -> Unit) {
        inAppListeners.remove(listener)
    }

    /** Something happened to a message. */
    fun signal(event: KiroraInAppEvent) {
        if (inAppListeners.isEmpty()) return
        mainThread { inAppListeners.forEach { listener -> appCallback("in-app listener") { listener(event) } } }
    }

    // ---- The inbox -----------------------------------------------------------------------------

    val inbox: KiroraInboxState get() = manager?.inbox?.state ?: KiroraInboxState.EMPTY

    fun inboxChanged(view: InboxView) = mainThread {
        if (ended) return@mainThread
        InAppInboxUi.view.value = view
        inboxListeners.forEach { listener -> appCallback("inbox listener") { listener(view.state) } }
    }

    fun addInboxListener(listener: (KiroraInboxState) -> Unit) {
        if (!inboxListeners.addIfAbsent(listener)) return
        mainThread {
            // Read here, so it never follows a newer one; nor is a listener removed meanwhile called.
            if (listener in inboxListeners) appCallback("inbox listener") { listener(inbox) }
        }
    }

    fun removeInboxListener(listener: (KiroraInboxState) -> Unit) {
        inboxListeners.remove(listener)
    }

    fun openInbox() {
        val manager = manager ?: return
        if (ended) return
        openingInbox?.cancel()
        // At once, unless a sign-in is under way: the inbox is then that user's.
        openingInbox = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Not after a long wait, when the customer has moved on: 10 seconds, as on iOS.
            if (identity.isApplying && withTimeoutOrNull(InAppManager.SHOW_WAIT_MS) { identity.applied() } == null) return@launch
            if (ended || identity.user == null || manager.disabled) return@launch
            screens?.openInbox(inboxActions)
        }
    }

    fun closeInbox() {
        openingInbox?.cancel()
        screens?.closeInbox()
    }

    fun setInboxTheme(theme: KiroraInboxTheme?) {
        val inboxTheme = theme?.let(::checked)
        synchronized(InAppInboxUi) { if (isActive) InAppInboxUi.theme.value = inboxTheme }
    }

    fun setLanguage(language: String?) {
        val inboxLanguage = language?.validLanguageTagOrNull()
        synchronized(InAppInboxUi) { if (isActive) InAppInboxUi.language.value = inboxLanguage }
    }

    private fun checked(theme: KiroraInboxTheme) = CheckedInboxTheme(theme) { KiroraLogger.w(it) }

    suspend fun markInboxMessageRead(messageId: String, read: Boolean) =
        inboxCall("the inbox message was not updated") { session, placed -> session.markInboxRead(messageId, read, placed) }

    suspend fun markAllInboxMessagesRead() = inboxCall("the inbox was not updated") { session, placed -> session.markAllInboxRead(placed) }

    suspend fun deleteInboxMessage(messageId: String) =
        inboxCall("the inbox message was not deleted") { session, placed -> session.deleteInboxMessage(messageId, placed) }

    suspend fun fetchNextInboxPage() {
        // With in-app off there is no older page, as `hasMore` says.
        if (manager == null && setupError() == null) return
        inboxCall("the inbox's older messages were not loaded") { session, placed ->
            // Not a change, so nothing waits for it.
            placed()
            session.fetchNextInboxPage()
        }
    }

    /** [onInApp] runs on the main thread when the app takes its link, or opens it in a screen of its own. */
    fun openInboxMessage(messageId: String, button: Int?, onInApp: () -> Unit = {}) {
        val manager = manager ?: return
        // Begun by the caller, as in [runAsync].
        callbackScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val url = inTurn(manager) { session, placed -> session?.openInboxMessage(messageId, button, placed) } ?: return@launch
                withContext(Dispatchers.Main) { screens?.openLink(url, onInApp) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KiroraLogger.e("Could not open the inbox message", e)
            }
        }
    }

    /** What Kirora's own panel and list do: the same calls an app's own list makes. */
    private val inboxActions = object : InboxActions {
        override fun open(messageId: String, button: Int?, onInApp: () -> Unit) = openInboxMessage(messageId, button, onInApp)

        override fun setRead(messageId: String, read: Boolean, failed: () -> Unit) =
            runAsync("markInboxMessageRead", { if (it != null) failed() }) { markInboxMessageRead(messageId, read) }

        override fun readAll(failed: () -> Unit) =
            runAsync("markAllInboxMessagesRead", { if (it != null) failed() }) { markAllInboxMessagesRead() }

        override fun delete(messageId: String, failed: () -> Unit) =
            runAsync("deleteInboxMessage", { if (it != null) failed() }) { deleteInboxMessage(messageId) }

        override fun close() = closeInbox()

        override fun retry() {
            manager?.retryInbox()
        }

        // A failure is tried again on the next scroll, as on the web.
        override fun loadMore(done: (loaded: Boolean) -> Unit) = runAsync("fetchNextInboxPage", { done(it == null) }) { fetchNextInboxPage() }
    }

    // ---- Calls ---------------------------------------------------------------------------------

    /** Held by a call until its change has its place among its session's, so those waiting for a sign-in keep their order. */
    private val placing = Mutex()

    /**
     * Runs [call] after the changes called before it have their places. It's given the session of the
     * user it was called for (null: nobody), and calls `placed` once its own change has its place.
     */
    private suspend fun <T> inTurn(manager: InAppManager, call: suspend (InAppSession?, placed: () -> Unit) -> T): T {
        val session = manager.sessionForThisCall()
        placing.lock()
        var held = true
        val placed = {
            if (held) {
                held = false
                placing.unlock()
            }
        }
        try {
            return call(session(), placed)
        } finally {
            placed()
        }
    }

    /** Waits until the changes made before this in [session]'s inbox are sent, or failed: at a sign-out. */
    suspend fun inboxChangesSent(session: InAppSession) {
        placing.withLock { }
        session.inboxChangesSent()
    }

    private suspend fun inboxCall(failure: String, call: suspend (InAppSession, placed: () -> Unit) -> Unit) {
        setupError()?.let { throw KiroraError(it) }
        val manager = manager ?: throw KiroraError("in-app messages are off in this app")
        withKiroraErrors(failure) {
            inTurn(manager) { session, placed -> call(session ?: throw KiroraError("nobody is signed in"), placed) }
        }
    }

    /** Runs [call], whose only error is a [KiroraError]: any other becomes one saying [failure]. */
    private inline fun withKiroraErrors(failure: String, call: () -> Unit) {
        try {
            call()
        } catch (e: CancellationException) {
            throw e
        } catch (e: KiroraError) {
            throw e
        } catch (e: Exception) {
            throw KiroraError(failure, e)
        }
    }

    /** Runs [call] for a caller outside coroutines; [onResult] gets null once done, or the error, on the main thread. */
    fun runAsync(what: String, onResult: ((KiroraError?) -> Unit)?, call: suspend () -> Unit) {
        // Begun by the caller, so calls made one after the other begin in that order.
        callbackScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val error = try {
                call()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: KiroraError) {
                e
            }
            if (error != null) KiroraLogger.e("$what failed", error)
            if (onResult != null) mainThread { appCallback("$what's callback") { onResult(error) } }
        }
    }

    private fun mainThread(block: () -> Unit) {
        callbackScope.launch(Dispatchers.Main) { block() }
    }
}
