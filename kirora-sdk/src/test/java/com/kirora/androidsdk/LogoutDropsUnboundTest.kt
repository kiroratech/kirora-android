package com.kirora.androidsdk

import com.kirora.androidsdk.model.KiroraOptions
import com.kirora.androidsdk.net.FakeKiroraApiService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `logout()` drops events waiting from before sign-in (gap 27, narrowed 22 Nov): with someone
 * signed in, all of them; with nobody, only those that continued a signed-in user's visit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class LogoutDropsUnboundTest : KiroraTestBase() {
    // Lifecycle events off: an app event the process lifecycle adds (Application Opened, say) isn't this test's.
    private val sessions = KiroraOptions(clientKey = "kirora_pk_test", trackSessions = true, trackAppLifecycle = false)

    @Test
    fun aRestoredSessionSignedOutBeforeIdentifyDropsWhatItsUserTracked() = runBlocking {
        // The app restored its own session after a relaunch, without identify(), then signs out.
        val kirora = relaunchedAfterAVisit(sessions)
        kirora.track("A's, before identify")
        kirora.waitQueued(1)
        kirora.logout()
        assertEquals(emptyList<String>(), kirora.waiting())

        kirora.track("After the sign-out")
        kirora.identify(jwt("user-b"))
        kirora.flush()
        val sent = fake.sentEventNames
        assertFalse(sent.contains("A's, before identify"))
        assertEquals("what's tracked after the sign-out is the next user's", "After the sign-out", sent.last())
    }

    @Test
    fun aVisitorWhoNeverSignedInKeepsTheirEvents() = runBlocking {
        val kirora = start(sessions)
        kirora.track("Viewed pricing")
        kirora.waitWaiting("Viewed pricing")
        kirora.logout() // an app calling it on an anonymous screen
        assertTrue("a sign-up funnel survives", "Viewed pricing" in kirora.waiting())
    }

    @Test
    fun withoutSessionsNothingTellsThemApartSoNothingIsDropped() = runBlocking {
        val kirora = start()
        kirora.track("Before sign-in")
        kirora.waitQueued(1)
        kirora.logout()
        assertEquals(1, kirora.queued())
    }

    @Test
    fun aSignedInUsersSignOutDropsEveryWaitingEvent() = runBlocking {
        val kirora = start()
        kirora.track("Before sign-in")
        kirora.waitQueued(1)
        // Kirora refuses the sign-in's token: what it adopted waits unbound again, though the user is signed in.
        fake.batchResponder = { _, _ -> FakeKiroraApiService.error(401, "UNAUTHORIZED") }
        kirora.identify(jwt("user-a"))
        kirora.flush()
        kirora.waitWaiting("Before sign-in") // given back
        kirora.logout()
        assertEquals(0, kirora.queued())
    }

    @Test
    fun aSignInStillFetchingItsTokenCountsAsSignedIn() = runBlocking {
        withSignInUnderWay { kirora ->
            kirora.track("Before sign-in") // a first-time user: no earlier visit marks it
            kirora.waitWaiting("Before sign-in")
            kirora.logout()
            assertEquals("adopted and signed out with it, not left for the next user", emptyList<String>(), kirora.waiting())
        }
    }

    @Test
    fun aSignOutTheProcessDidNotFinishIsFinishedAtTheNextStart() = runBlocking {
        val token = CompletableDeferred<String>()
        val options = KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = { token.await() })
        val first = start(options)
        first.identify(jwt("user-a"))
        fake.batchResponder = { _, _ -> throw java.io.IOException("offline") }
        first.track("A's")
        first.waitQueued(1)
        val identifying = launch { runCatching { first.identify() } }
        waitUntil(message = "sign-in under way") { first.identity.signInUnderWay }
        first.track("While waiting")
        first.waitWaiting("While waiting")
        // The queue never gets to the drop: cut off, as when the process ends.
        val release = CountDownLatch(1)
        Kirora.holdQueueForTesting(release)
        val signingOut = launch { first.logout() }
        waitUntil(message = "signed out") { !first.isIdentified }
        signingOut.cancel()
        first.destroy()
        release.countDown()
        signingOut.join()
        identifying.cancelAndJoin()

        val second = start(options, clearQueue = false)
        second.track("After")
        second.waitWaiting("After")
        assertEquals(listOf("After"), second.waiting())
        assertEquals("the signed-out user's own go too", 1, second.queued())
        second.identify(jwt("user-b"))
        assertEquals(listOf("After"), second.databaseForTesting!!.eventDao().oldestFor("user-b", 10).map { it.name })
    }

    /**
     * Another thread is part way through tracking "Signed Up", with its place in the queue taken, while
     * [during] runs; `finish` lets it go on.
     */
    private fun whileAnEventIsCaptured(prepare: suspend (Kirora) -> Unit = {}, during: suspend CoroutineScope.(Kirora, finish: () -> Unit) -> Unit) = runBlocking {
        val stopped = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val tracking = AtomicReference<Thread?>()
        val clock = {
            // As its visit is read: its place in the queue is taken by then.
            if (Thread.currentThread() === tracking.get() && Throwable().stackTrace.any { "SessionManager" in it.className }) {
                stopped.countDown()
                goOn.await()
            }
            System.currentTimeMillis()
        }
        val kirora = Kirora(context, sessions, KiroraEnvironment(pushBridge = bridge, apiService = fake, clock = clock))
        kirora.awaitReady()
        fake.batchResponder = { _, _ -> throw java.io.IOException("offline") }
        prepare(kirora)
        val thread = Thread { kirora.track("Signed Up") }
        tracking.set(thread)
        thread.start()
        try {
            assertTrue("stopped part way", stopped.await(5, TimeUnit.SECONDS))
            during(kirora) {
                goOn.countDown()
                thread.join()
            }
        } finally {
            // Also after a failure: the event holds the queue every later test uses.
            goOn.countDown()
        }
    }

    private suspend fun Kirora.eventsOf(user: String) =
        databaseForTesting!!.eventDao().oldestFor(user, 10).map { it.name }.filter { it != "Session Started" }

    @Test
    fun anEventStillBeingCapturedAsTheSignInEndsBelongsToThatUser() = whileAnEventIsCaptured { kirora, finish ->
        val identifying = launch(Dispatchers.Default) { kirora.identify(jwt("user-a")) }
        waitUntil(message = "signed in") { kirora.isIdentified }
        delay(200)
        finish()
        identifying.join()
        assertEquals(listOf("Signed Up"), kirora.eventsOf("user-a"))
    }

    @Test
    fun anEventStillBeingCapturedAsTheUserSignsOutGoesAndLaterOnesStay() {
        whileAnEventIsCaptured({ kirora -> kirora.identify(jwt("user-a")) }) { kirora, finish ->
            val signingOut = launch(Dispatchers.Default) { kirora.logout() }
            waitUntil(message = "signed out") { !kirora.isIdentified }
            delay(200)
            val identifying = launch(Dispatchers.Default) { kirora.identify(jwt("user-b")) }
            waitUntil(message = "signed in") { kirora.isIdentified }
            finish()
            identifying.join()
            signingOut.join()
            kirora.track("After")
            waitUntil(message = "the later event") { "After" in kirora.eventsOf("user-b") }
            assertEquals(listOf("After"), kirora.eventsOf("user-b"))
            waitUntil(message = "dropped") { kirora.eventsOf("user-a").isEmpty() }
            assertEquals(emptyList<String>(), kirora.waiting())
        }
    }
}
