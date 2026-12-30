package com.kirora.androidsdk

import com.kirora.androidsdk.model.BeforeSendEvent
import com.kirora.androidsdk.model.KiroraOptions
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `beforeSend` calling the SDK itself: the event it was given counts as tracked before the call. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class BeforeSendCallsTest : KiroraTestBase() {
    @Before
    fun setUp() {
        // Nothing is sent, so every event stays to be looked at.
        fake.batchResponder = { _, _ -> throw IOException("offline") }
    }

    /** Runs [call] while the event named Filtered is in `beforeSend`. */
    private fun optionsCalling(trackSessions: Boolean = false, call: (Kirora) -> Unit) = KiroraOptions(
        clientKey = "kirora_pk_test",
        trackSessions = trackSessions,
        trackAppLifecycle = false,
        beforeSend = { event: BeforeSendEvent ->
            if (event.name == "Filtered") call(Kirora.active!!)
            event
        }
    )

    private suspend fun Kirora.eventsOf(user: String) = databaseForTesting!!.eventDao().oldestFor(user, 10).map { it.name }

    @Test
    fun logoutDropsASignedInUsersEvent() = runBlocking {
        val kirora = signedIn(optionsCalling { it.logoutAsync() })
        kirora.track("Filtered")
        waitUntil(message = "signed out") { !kirora.isIdentified }
        kirora.identify(jwt("user-b"))
        kirora.waitQueued(0)
    }

    @Test
    fun logoutDropsAWaitingEventOfASignedInUsersVisit() = runBlocking {
        var signedOut = false
        val kirora = relaunchedAfterAVisit(optionsCalling(trackSessions = true) { client -> client.logoutAsync { signedOut = true } })
        kirora.track("Filtered")
        waitUntil(message = "signed out") { signedOut }
        kirora.identify(jwt("user-b"))
        assertEquals(emptyList<String>(), kirora.eventsOf("user-b").filter { it == "Filtered" })
        assertEquals(emptyList<String>(), kirora.waiting())
    }

    @Test
    fun identifyGivesAWaitingEventToTheUserItSignsIn() = runBlocking {
        val kirora = start(optionsCalling { it.identifyAsync(jwt("user-a")) })
        kirora.track("Filtered")
        waitUntil(message = "adopted") { kirora.eventsOf("user-a") == listOf("Filtered") }
        kirora.identify(jwt("user-b"))
        assertEquals(emptyList<String>(), kirora.eventsOf("user-b"))
    }

    @Test
    fun aNewClientsIdentifyGetsAWaitingEventToo() = runBlocking {
        val first = start(optionsCalling {
            Kirora(context, KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false), KiroraEnvironment(pushBridge = bridge, apiService = fake))
                .identifyAsync(jwt("user-a"))
        })
        first.track("Filtered")
        waitUntil(message = "replaced") { Kirora.active !== first }
        val second = Kirora.active!!
        waitUntil(message = "adopted") { second.eventsOf("user-a") == listOf("Filtered") }
    }

    @Test
    fun aRefusalLeavesNothingEvenWhenAllowedAgainAtOnce() = runBlocking {
        val allowedAgain = CountDownLatch(1)
        val kirora = signedIn(optionsCalling {
            it.setTrackingConsent(false)
            it.setTrackingConsent(true)
            allowedAgain.countDown()
        })
        kirora.track("Filtered")
        assertTrue("allowed again", allowedAgain.await(5, TimeUnit.SECONDS))
        kirora.track("After")
        waitUntil(message = "the later event alone") { kirora.eventsOf("user-a") == listOf("After") }
    }
}
