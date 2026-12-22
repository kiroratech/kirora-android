package com.kirora.androidsdk.inapp

import com.google.gson.JsonObject
import com.kirora.androidsdk.identity.SignedInUser
import com.kirora.androidsdk.model.AuthFailureReason
import com.kirora.androidsdk.model.KiroraApiError
import com.kirora.androidsdk.model.UserTokenError
import com.kirora.androidsdk.utils.KiroraLogger
import com.kirora.androidsdk.utils.errorObject
import com.kirora.androidsdk.utils.toApiError
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ResponseBody
import retrofit2.Response

/**
 * One user's in-app stream (`POST /in-app/connect`): opened, read, and opened again after a drop
 * as Kirora asks. What its events mean is the [listener]'s. Used on the session's thread only, but
 * for [networkAvailable].
 */
internal class InAppStream(
    private val user: SignedInUser,
    private val deps: InAppDependencies,
    /** The session's, on its one thread. */
    private val scope: CoroutineScope,
    private val listener: Listener
) {
    interface Listener {
        /** Returns once the stream may open: what was saved is restored. */
        suspend fun ready()

        /** The state version Connect sends, or null for everything. */
        val stateVersion: Long?

        /** One event, in order. Answers the wait Kirora asked for, if it asked. */
        fun onEvent(event: StreamEvent): Long?

        /** An attempt failed; it's tried again unless the stream has stopped. */
        fun onFailed()

        /** No stream is connected now. */
        fun onClosed()
    }

    /** Stopped for good: a token failed, or Kirora refused this SDK. Until [resume]. */
    @Volatile var stopped = false
        private set

    private var job: Job? = null
    private val nudges = Channel<Unit>(Channel.CONFLATED)
    /** A wait Kirora asked for (`Retry-After`, `reconnect`): not cut short by the network returning (epoch ms). */
    private var kiroraWaitUntil = 0L
    private var kiroraAsked = 0L
    private val backoff = Backoff(deps.timing.reconnectMs, deps.timing.maxRetryMs)
    /** When this stream connected, in elapsed time; null before `connected`. */
    private var connectedAt: Long? = null

    fun open() {
        if (job?.isActive != true && !stopped) job = scope.launch { run() }
    }

    fun close() {
        job?.cancel()
        job = null
        listener.onClosed()
    }

    /** The user signed in again: a stream stopped by their old token may open, and one backing off tries now. */
    fun resume() {
        stopped = false
        nudges.trySend(Unit)
    }

    /** `connected` arrived. */
    fun connected() {
        connectedAt = System.nanoTime()
    }

    /** Back online: reconnects without waiting out a backoff. */
    fun networkAvailable() {
        nudges.trySend(Unit)
    }

    /** Holds the stream until it's closed, reconnecting as Kirora asks. */
    private suspend fun run() {
        listener.ready()
        while (true) {
            // Never longer than it asked, should the device's clock have gone back.
            val kiroraWait = (kiroraWaitUntil - deps.clock()).coerceAtMost(kiroraAsked)
            if (kiroraWait > 0) delay(kiroraWait)
            var asked: Long? = null
            try {
                asked = connectAndRead()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                listener.onFailed()
                val next = afterFailure(e)
                if (next == null) {
                    stopped = true
                    listener.onClosed()
                    return
                }
                asked = next.takeIf { it > 0 }
            } finally {
                // Not at `connected`: one that drops at once each time must still wait longer.
                connectedAt?.let { if (System.nanoTime() - it >= deps.timing.stableMs * 1_000_000) backoff.succeeded() }
                connectedAt = null
            }
            listener.onClosed()
            // Drained first: a return before this drop is no reason to skip its wait.
            nudges.tryReceive()
            if (asked != null) {
                kiroraAsked = asked
                kiroraWaitUntil = deps.clock() + asked
                delay(asked)
            } else {
                withTimeoutOrNull(backoff.failed()) { nudges.receive() }
            }
        }
    }

    /**
     * Opens the stream and reads it until it ends or goes quiet. Answers the wait Kirora asked for
     * with `reconnect`, if it did. Throws when it can't connect.
     */
    private suspend fun connectAndRead(): Long? {
        val api = deps.api() ?: throw IOException("no client")
        val sdk = deps.sdkDetails()
        val body = JsonObject().apply {
            add("sdk", sdk)
            listener.stateVersion?.let { addProperty("stateVersion", it) }
        }
        // Closed whatever happens: cancelled just as Kirora answers, nothing below would get to it.
        val answer = AtomicReference<ResponseBody?>()
        try {
            val response: Response<ResponseBody> = withContext(deps.io) {
                deps.identity.authorized(user) { auth ->
                    // The stream has no read timeout, so a connection that died with its network would
                    // hold this for minutes. An IOException, as a timeout's own would end the loop.
                    withTimeoutOrNull(deps.timing.quietMs) { api.connectInApp(body, auth).also { answer.set(it.body()) } }
                        ?: throw IOException("no answer to Connect")
                }
            } ?: throw Stop("waiting for identify() to replace a refused token")
            if (!response.isSuccessful) throw response.toApiError(response.errorObject())
            user.accepted()
            deps.sdkDetailsSent(sdk)
            return read(response.body() ?: throw IOException("an empty stream"))
        } finally {
            answer.get()?.close()
        }
    }

    /** Ms that never go back, as the device's clock can. */
    private fun elapsed() = System.nanoTime() / 1_000_000

    private suspend fun read(stream: ResponseBody): Long? {
        var asked: Long? = null
        coroutineScope {
            val heard = AtomicLong(elapsed())
            val wentQuiet = AtomicBoolean(false)
            val events = Channel<StreamEvent>(Channel.UNLIMITED)
            // In order, on the session's thread.
            val handler = launch {
                for (event in events) listener.onEvent(event)?.let { asked = it }
            }
            // Closing the body ends a read blocked on it: when the stream goes quiet, or this attempt is cancelled.
            val watchdog = launch(deps.io) {
                try {
                    while (true) {
                        val quietFor = elapsed() - heard.get()
                        if (quietFor >= deps.timing.quietMs) {
                            KiroraLogger.d("In-app stream quiet for ${quietFor / 1000} s; reconnecting")
                            wentQuiet.set(true)
                            break
                        }
                        delay(deps.timing.quietMs - quietFor)
                    }
                } finally {
                    stream.close()
                }
            }
            try {
                withContext(deps.io) {
                    stream.use { body ->
                        readEvents(body.source(), onActivity = { heard.set(elapsed()) }) { events.trySend(it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Closed by the watchdog or the server, or the connection dropped: reconnect.
                if (!wentQuiet.get()) KiroraLogger.d("In-app stream dropped: ${e.message}")
            } finally {
                events.close()
                handler.join()
                watchdog.cancel()
            }
        }
        return asked
    }

    /** A failure that ends the stream until the next sign-in. */
    private class Stop(message: String) : Exception(message)

    /**
     * After [error]: the wait Kirora asked for (0 for none, so the backoff decides), or null to
     * stop for good. Tells the app of a failed token.
     */
    private fun afterFailure(error: Exception): Long? {
        return when {
            // identify() replaced it meanwhile: tried again.
            error is Stop -> if (user.waitingForToken) null else 0L
            error is UserTokenError -> {
                // The app's server may only be down for now: asked again after a wait.
                deps.onAuthFailure(AuthFailureReason.FETCH_FAILED, user)
                0L
            }
            error is KiroraApiError && error.status == 401 -> {
                // identify() gave a new token meanwhile: tried again with it.
                if (!deps.identity.tokenStillRefused(user)) return 0L
                deps.onAuthFailure(AuthFailureReason.REFUSED, user)
                null
            }
            error is KiroraApiError && error.code == IN_APP_DISABLED -> {
                // Turned off for the workspace: not asked again until the app starts again.
                KiroraLogger.d("In-app messages are turned off for this workspace")
                deps.onDisabled()
                null
            }
            // Refused by Kirora, for this SDK's version say: asking again won't help. Without Kirora's
            // code it's from a proxy or a captive portal, and passes.
            error is KiroraApiError && error.code != null && !error.retryable && error.status != 404 -> {
                KiroraLogger.e("Kirora refused the in-app connection: ${error.message}")
                null
            }
            else -> {
                KiroraLogger.d("In-app stream closed; reconnecting (${error.message})")
                (error as? KiroraApiError)?.retryAfterMs ?: 0L
            }
        }
    }

    companion object {
        const val IN_APP_DISABLED = "IN_APP_DISABLED"
    }
}
