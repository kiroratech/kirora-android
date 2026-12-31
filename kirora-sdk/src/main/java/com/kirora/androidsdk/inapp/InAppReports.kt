package com.kirora.androidsdk.inapp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.kirora.androidsdk.identity.Identity
import com.kirora.androidsdk.identity.SignedInUser
import com.kirora.androidsdk.model.AuthFailureReason
import com.kirora.androidsdk.model.UserTokenError
import com.kirora.androidsdk.model.isRetryableStatus
import com.kirora.androidsdk.net.KiroraApiService
import com.kirora.androidsdk.net.KiroraBatchManager
import com.kirora.androidsdk.utils.KiroraLogger
import com.kirora.androidsdk.utils.RetryAfter
import com.kirora.androidsdk.utils.booleanField
import com.kirora.androidsdk.utils.errorObject
import com.kirora.androidsdk.utils.stringField
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * In-app reports (format 15), kept on the device until Kirora answers for them, across restarts
 * (format 15.4): those the answer lists were recorded, and those it leaves out were malformed,
 * so neither is sent again. Each is sent with the token of the user it belongs to, never another's.
 * Its state is changed on [serial] only, in the order asked.
 */
internal class InAppReports(
    private val file: JsonFile,
    private val api: () -> KiroraApiService?,
    private val identity: Identity,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher,
    /** Whether tracking consent allows reports of what the customer saw or did now. */
    private val trackingAllowed: () -> Boolean,
    private val onAuthFailure: (AuthFailureReason, SignedInUser) -> Unit,
    private val clock: () -> Long,
    private val backoff: Backoff = Backoff(Backoff.RETRY_MS, Backoff.MAX_RETRY_MS)
) {
    /**
     * One report waiting, with the user it belongs to. [own]: a click that saves a choice to the
     * contact. [withdrawals]: how often tracking consent had been withdrawn when it was made.
     */
    private class WaitingReport(val owner: String, val report: JsonObject, val own: Boolean, val withdrawals: Int = 0)

    /** How often tracking consent was withdrawn in this run: reports from before the last are never sent. */
    private val withdrawals = AtomicInteger()

    /** Consent was withdrawn as a batch was about to go. */
    private class Withdrawn : Exception()

    /** Whether consent allows [waiting] to be sent: given now, and not withdrawn since it was made. */
    private fun maySend(waiting: WaitingReport): Boolean =
        !isTracking(waiting.report, waiting.own) || (trackingAllowed() && waiting.withdrawals == withdrawals.get())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val serial = io.limitedParallelism(1)
    /** Changes finish even when the client is destroyed: a sign-out just before must still delete. */
    private val changes = CoroutineScope(SupervisorJob() + serial)
    private var sending: Job? = null
    /** A send was asked for during one: run when it ends. */
    @Volatile private var sendAgain = false
    @Volatile private var stopped = false
    /** After a failure, no send before this; nor, when Kirora set a Retry-After, before [kiroraWaitUntil]. */
    @Volatile private var waitUntil = 0L
    @Volatile private var kiroraWaitUntil = 0L
    private var retry: Job? = null

    /** Keeps [report] for [user] and sends it. */
    fun add(user: SignedInUser, report: JsonObject, own: Boolean = false) {
        // Without consent, what the customer saw or did is neither kept nor sent, now or later.
        val made = withdrawals.get()
        if (isTracking(report, own) && !trackingAllowed()) return
        changes.launch {
            change { it + WaitingReport(user.subject, report, own, made) }
            send()
        }
    }

    /**
     * Sends what waits for the user signed in now, unless a send is under way or waiting after a
     * failure. [now]: without waiting out the backoff, as when the network returns, but still after
     * any wait Kirora asked for.
     */
    @Synchronized
    fun send(now: Boolean = false) {
        if (stopped || clock() < (if (now) kiroraWaitUntil else waitUntil)) return
        if (sending?.isActive == true) {
            sendAgain = true
            return
        }
        retry?.cancel()
        sending = scope.launch(serial) {
            try {
                sendAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KiroraLogger.e("In-app reports could not be sent", e)
            } finally {
                val again = synchronized(this@InAppReports) {
                    // This one is over, though its job isn't yet: the next must not wait for it.
                    sending = null
                    sendAgain.also { sendAgain = false }
                }
                if (again) send()
            }
        }
    }

    /** Forgets every report of [subject]: they're the outgoing user's (sign-out). */
    fun forget(subject: String) {
        changes.launch { drop { it.owner == subject } }
    }

    /** Forgets every report, whoever's: signed out. */
    fun forgetAll() {
        changes.launch { drop { true } }
    }

    /**
     * [subject] signed in: anyone else's reports go, as after a restart with no sign-out before it.
     * A file that can't be read now may hold [subject]'s, so it's sorted once it can be.
     */
    fun keepOnlyOf(subject: String) {
        changes.launch {
            onlyOwner = subject
            read()
            if (stored.any { it.owner != subject }) change { waiting -> waiting.filter { it.owner == subject } }
        }
    }

    /**
     * In-app is off: only what the customer entered waits for it to be on again. A file that can't
     * be read now is left for the next start, as it may hold answers.
     */
    fun keepOnlyAnswers() {
        changes.launch {
            read()
            if (!fileRead) return@launch
            stored = stored.filterNot { isTracking(it.report, it.own) }
            write()
        }
    }

    /**
     * Forgets what the customer saw or did, unsent: tracking consent was withdrawn. None of it is
     * sent once this returns, even if consent is given again before it's deleted.
     */
    fun forgetTracking() {
        val last = withdrawals.incrementAndGet()
        changes.launch { drop { isTracking(it.report, it.own) && it.withdrawals < last } }
    }

    /** Stops sending, keeping what waits (destroy). */
    fun stop() {
        stopped = true
        retry?.cancel()
        sending?.cancel()
    }

    /** The reports waiting, for tests. */
    internal suspend fun waiting(): List<JsonObject> = withContext(serial) { read().map { it.report } }

    private suspend fun sendAll() {
        val user = identity.user ?: return
        // Answered in this send: never sent twice, even if storage didn't drop them.
        val answered = HashSet<String>()
        // Halved until a report Kirora refuses stands alone, so the rest still go.
        var batchLimit = BATCH
        while (true) {
            if (stopped || identity.user !== user) return
            val batch = read()
                .filter { it.owner == user.subject && it.report.reportId !in answered && maySend(it) }
                .take(batchLimit)
            if (batch.isEmpty()) {
                backoff.succeeded()
                waitUntil = 0L
                kiroraWaitUntil = 0L
                return
            }
            val service = api() ?: return
            val body = JsonObject().apply { add("reports", JsonArray().apply { batch.forEach { add(it.report) } }) }
            val outcome = try {
                val response = identity.authorized(user) { auth ->
                    // Again just before it goes: a fresh token may have taken a while.
                    if (!batch.all(::maySend)) throw Withdrawn()
                    service.sendInAppReports(body, auth)
                }
                    // Waiting for identify() to replace a refused token.
                    ?: return
                when {
                    response.isSuccessful -> {
                        user.accepted()
                        Outcome.Answered
                    }
                    response.code() == 401 -> {
                        // identify() gave a new token meanwhile: sent again with it.
                        if (!identity.tokenStillRefused(user)) continue
                        onAuthFailure(AuthFailureReason.REFUSED, user)
                        return
                    }
                    isRetryableStatus(response.code()) ->
                        Outcome.Retry(RetryAfter.parse(response.headers(), clock()))
                    response.code() == 413 || KiroraBatchManager.aboutTheItems(response.errorObject(), "reports") ->
                        Outcome.Refused(response.code())
                    // Never about these reports: a proxy, a captive portal, or a wrong apiUrl. They're
                    // kept, as the customer's answers may be among them.
                    else -> Outcome.Retry(RetryAfter.parse(response.headers(), clock()))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Withdrawn) {
                continue
            } catch (e: UserTokenError) {
                onAuthFailure(AuthFailureReason.FETCH_FAILED, user)
                Outcome.Retry(null)
            } catch (e: IOException) {
                Outcome.Retry(null)
            }
            when (outcome) {
                is Outcome.Retry -> {
                    val delay = backoff.failed(outcome.retryAfterMs ?: 0L)
                    waitUntil = clock() + delay
                    kiroraWaitUntil = if (outcome.retryAfterMs != null) waitUntil else 0L
                    KiroraLogger.d("In-app reports not sent; trying again in ${delay / 1000} s")
                    retry = scope.launch {
                        delay(delay)
                        waitUntil = 0L
                        kiroraWaitUntil = 0L
                        send()
                    }
                    return
                }
                is Outcome.Refused -> {
                    if (batch.size > 1) {
                        batchLimit = batch.size / 2
                        continue
                    }
                    KiroraLogger.e("Kirora refused an in-app report (HTTP ${outcome.status}); it is dropped")
                }
                is Outcome.Answered -> batchLimit = minOf(batchLimit * 2, BATCH)
            }
            // Recorded, malformed or refused: either way, never sent again.
            batch.forEach { it.report.reportId?.let(answered::add) }
            change { waiting -> waiting.filter { it.report.reportId !in answered } }
        }
    }

    private sealed class Outcome {
        /** Kirora lists the reports it read; those it leaves out were malformed. Neither is sent again. */
        object Answered : Outcome()
        class Retry(val retryAfterMs: Long?) : Outcome()
        class Refused(val status: Int) : Outcome()
    }

    private fun change(update: (List<WaitingReport>) -> List<WaitingReport>) {
        stored = limited(update(read()))
        // While the file can't be read, what's new waits in memory rather than replace it.
        if (fileRead) write()
    }

    /** [waiting] without the oldest beyond [MAX_WAITING]. What the customer entered always stays, until Kirora has it. */
    private fun limited(waiting: List<WaitingReport>): List<WaitingReport> {
        var excess = waiting.size - MAX_WAITING
        if (excess <= 0) return waiting
        return waiting.filterNot { isTracking(it.report, it.own) && excess-- > 0 }
    }

    /** Forgets the reports [which] picks. When the file can't be read to pick them, it goes whole: it may hold them. */
    private fun drop(which: (WaitingReport) -> Boolean) {
        stored = read().filterNot(which)
        fileRead = true
        write()
    }

    /** The reports waiting: what the file holds, once it's read, as this class is its only writer. */
    private var stored: List<WaitingReport> = emptyList()
    private var fileRead = false
    /** Whose reports the file may hold, once someone signed in; null before. */
    private var onlyOwner: String? = null

    /** The reports waiting, with the file's before any added while it couldn't be read. */
    private fun read(): List<WaitingReport> {
        if (fileRead) return stored
        val saved = try {
            load()
        } catch (e: IOException) {
            KiroraLogger.w("Saved in-app reports can't be read now; trying again later", e)
            return stored
        }
        fileRead = true
        val added = stored
        // Kirora forgets a report's id after 30 days, and could count an older one twice.
        val oldest = clock() - MAX_AGE_MS
        val kept = saved.filter { waiting ->
            (onlyOwner == null || waiting.owner == onlyOwner) &&
                (IsoTime.parse(waiting.report.stringField("occurredAt")) ?: Long.MAX_VALUE) > oldest
        }
        stored = limited(kept + added)
        if (added.isNotEmpty() || kept.size < saved.size) write()
        return stored
    }

    private fun write() {
        file.write(if (stored.isEmpty()) null else JsonArray().apply { stored.forEach { add(it.toJson()) } })
    }

    /** The file's reports, skipping any unreadable one rather than losing them all. */
    private fun load(): List<WaitingReport> {
        val saved = file.load() as? JsonArray ?: return emptyList()
        return saved.mapNotNull { item ->
            val json = item as? JsonObject ?: return@mapNotNull null
            val owner = json.stringField("owner")
            val report = json.get("report") as? JsonObject
            if (owner == null || report?.reportId == null) null
            else WaitingReport(owner, report, json.booleanField("own"))
        }
    }

    private fun WaitingReport.toJson() = JsonObject().apply {
        addProperty("owner", owner)
        add("report", report)
        if (own) addProperty("own", true)
    }

    companion object {
        /** Most reports in one call (`POST /in-app/reports`). */
        const val BATCH = 100
        /** Most reports kept waiting: beyond this, the oldest of what the customer saw or did go first. */
        const val MAX_WAITING = 500
        private const val MAX_AGE_MS = 30L * 24 * 60 * 60_000

        /**
         * Sent with or without tracking consent: what the customer entered, as a form submission
         * would be, a click that saves a choice, and the close of a message its answers completed.
         * Nothing else, no other dismissal either: the device remembers a closed message itself
         * (in-app-messaging.md, decision 8).
         */
        private val ALWAYS = setOf("answered", "completed")

        /** A report of what the customer saw or did: kept and sent only with tracking consent. */
        fun isTracking(report: JsonObject, own: Boolean = false): Boolean {
            val type = (report.get("type") as? JsonPrimitive)?.asString
            val completes = type == "dismissed" && report.stringField("reason") == "completed"
            return type !in ALWAYS && !completes && !(type == "clicked" && own)
        }

        private val JsonObject.reportId: String?
            get() = stringField("reportId")
    }
}
