package com.kirora.androidsdk

import com.kirora.androidsdk.model.KiroraApiError
import com.kirora.androidsdk.model.KiroraOptions
import com.kirora.androidsdk.model.KiroraPushOptions
import com.kirora.androidsdk.model.UserTokenError
import com.kirora.androidsdk.net.FakeKiroraApiService
import com.kirora.androidsdk.utils.GlobalPreferences
import com.kirora.androidsdk.utils.JwtClaims
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Sign-in, ownership of queued events, and sign-out ("Identity transitions and queued ownership"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class IdentityConformanceTest : KiroraTestBase() {
    private val tokenA = jwt("user-a")
    private val tokenB = jwt("user-b")

    @Test
    fun eventsTrackedBeforeSignInWaitAndGoAsTheFirstUserToSignIn() = runBlocking {
        val kirora = start()
        kirora.track("Before")
        kirora.waitQueued(1)
        kirora.flush()
        assertTrue("nothing is sent anonymously", fake.batchRequests.isEmpty())

        kirora.identify(tokenA)
        waitUntil(message = "the adopted event is sent") { fake.sentEventNames == listOf("Before") }
        assertEquals("Bearer $tokenA", fake.batchAuthorizations.single())
        kirora.waitQueued(0)
    }

    @Test
    fun aDirectSwitchNeverSendsTheFirstUsersEventsAsTheSecond() = runBlocking {
        val kirora = start()
        kirora.identifyAndFlush(tokenA)
        fake.batchResponder = { _, _ -> FakeKiroraApiService.error(503) }
        kirora.track("A's")
        kirora.waitQueued(1)
        kirora.flush()

        fake.batchResponder = null
        kirora.identify(tokenB)
        kirora.track("B's")
        kirora.waitQueued(2)
        kirora.flush() // past the SDK's own backoff from A's failure
        waitUntil(message = "B's event is sent") { "B's" in fake.sentEventNames }
        fake.batchRequests.zip(fake.batchAuthorizations).forEach { (request, auth) ->
            if (auth == "Bearer $tokenB") assertFalse(request.events.any { it.name == "A's" })
        }
        // A's event waits, still A's, for A to sign in again.
        kirora.waitQueued(1)
        kirora.identify(tokenA)
        kirora.flush()
        kirora.waitQueued(0)
        assertEquals("Bearer $tokenA", fake.batchAuthorizations.last())
    }

    @Test
    fun aRestartRestoresOwnedEventsWithoutSendingThemAsAnotherUser() = runBlocking {
        val first = start()
        first.identifyAndFlush(tokenA)
        fake.batchResponder = { _, _ -> FakeKiroraApiService.error(503) }
        first.track("A's")
        first.waitQueued(1)
        first.destroy()

        fake.batchResponder = null
        val second = start(clearQueue = false)
        second.identify(tokenB)
        second.flush()
        assertFalse("A's" in fake.sentEventNames)
        second.waitQueued(1)
    }

    @Test
    fun aRefusedSignInGivesBackTheEventsItAdopted() = runBlocking {
        val kirora = start()
        kirora.track("Before")
        kirora.waitQueued(1)
        fake.batchResponder = { _, _ -> FakeKiroraApiService.error(401, "UNAUTHORIZED") }
        kirora.identify(tokenA)
        waitUntil(message = "the refused batch") { fake.batchRequests.isNotEmpty() }
        delay(200)

        fake.batchResponder = null
        kirora.identify(tokenB)
        kirora.flush()
        waitUntil(message = "B sends the released event") { fake.batchAuthorizations.lastOrNull() == "Bearer $tokenB" }
        assertTrue("Before" in fake.batchRequests.last().events.map { it.name })
    }

    @Test
    fun logoutSendsAndDetachesWithTheOutgoingTokenThenDropsWhatIsLeft() = runBlocking {
        GlobalPreferences(context).setPushToken("fcm-1")
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, push = KiroraPushOptions()))
        kirora.identifyAndFlush(tokenA)
        assertEquals(1, fake.deviceRegistrations.size)
        kirora.track("Sent at logout")
        kirora.waitQueued(1)

        kirora.logout()

        assertTrue("Sent at logout" in fake.sentEventNames)
        assertEquals(kirora.deviceId to "Bearer $tokenA", fake.deviceDeletions.single())
        assertFalse(kirora.isIdentified)
        kirora.waitQueued(0)
        kirora.logout() // safe twice
        assertEquals(1, fake.deviceDeletions.size)
    }

    @Test
    fun logoutStaysWithinItsDeadlineWhenTheFlushHangs() = runBlocking {
        val kirora = start()
        kirora.identifyAndFlush(tokenA)
        fake.batchResponder = { request, _ ->
            delay(60_000)
            FakeKiroraApiService.accepted(request)
        }
        kirora.track("Hangs")
        kirora.waitQueued(1)

        val started = System.currentTimeMillis()
        kirora.logout()
        assertTrue(System.currentTimeMillis() - started < 6_000)
        assertFalse(kirora.isIdentified)
        kirora.waitQueued(0)
    }

    @Test
    fun logoutStaysWithinItsDeadlineWhenTheTokenFetchHangs() = runBlocking {
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = { delay(60_000); tokenA }))
        kirora.identifyAsync()
        val started = System.currentTimeMillis()
        kirora.logout()
        assertTrue(System.currentTimeMillis() - started < 6_000)
        assertFalse(kirora.isIdentified)
    }

    @Test
    fun anOfflineDetachKeepsRetryingWhateverRegistersNext() = runBlocking {
        GlobalPreferences(context).setPushToken("fcm-1")
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, push = KiroraPushOptions()))
        kirora.identify(tokenA)
        fake.deleteResponder = { FakeKiroraApiService.error(503) }
        kirora.logout()
        assertEquals(1, kirora.pushManager!!.pendingCleanups)

        // Another user's registration doesn't end it: the server scopes it to A, and its lastSeenAt
        // means it can't undo a newer registration.
        kirora.identify(tokenB)
        assertEquals(2, fake.deviceRegistrations.size)
        assertEquals(1, kirora.pushManager!!.pendingCleanups)
    }

    @Test
    fun everyDetachNamesTheLastRegistrationAndA409EndsIt() = runBlocking {
        GlobalPreferences(context).setPushToken("fcm-1")
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, push = KiroraPushOptions()))
        kirora.identify(tokenA)
        // A signs out, but the device was registered again since (another process): Kirora keeps it.
        fake.deleteResponder = { FakeKiroraApiService.error(409, "CONFLICT") }
        kirora.logout()
        assertEquals("2026-11-16T10:00:00.000Z", fake.deletionLastSeenAt.single())
        assertEquals(0, kirora.pushManager!!.pendingCleanups)

        // setPushEnabled(false) sends it too.
        fake.deleteResponder = null
        kirora.identify(tokenA)
        kirora.setPushEnabled(false)
        assertEquals(listOf("2026-11-16T10:00:00.000Z", "2026-11-16T10:00:00.000Z"), fake.deletionLastSeenAt.toList())
    }

    @Test
    fun aRefusedDetachIsNotRetried() = runBlocking {
        GlobalPreferences(context).setPushToken("fcm-1")
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, push = KiroraPushOptions()))
        kirora.identify(tokenA)
        fake.deleteResponder = { FakeKiroraApiService.error(401, "UNAUTHORIZED") }
        kirora.logout()
        assertEquals(0, kirora.pushManager!!.pendingCleanups)
    }

    @Test
    fun identifyThrowsOnlyForTheToken() = runBlocking {
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = { throw IllegalStateException("down") }))
        try {
            kirora.identify()
            fail("expected UserTokenError")
        } catch (_: UserTokenError) {
        }
        assertFalse(kirora.isIdentified)

        // A push registration that fails for another reason is only logged.
        GlobalPreferences(context).setPushToken("fcm-1")
        val withPush = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, push = KiroraPushOptions()))
        fake.deviceResponder = { FakeKiroraApiService.error(500) }
        withPush.identify(tokenA)
        assertTrue(withPush.isIdentified)

        fake.deviceResponder = { FakeKiroraApiService.error(401, "UNAUTHORIZED") }
        try {
            withPush.identify(jwt("user-c"))
            fail("expected KiroraApiError")
        } catch (e: KiroraApiError) {
            assertEquals(401, e.status)
        }
    }

    @Test
    fun aTokenFetchedForAnEarlierSignInIsDiscarded() = runBlocking {
        var calls = 0
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = {
            calls++
            if (calls == 1) {
                delay(500)
                tokenA
            } else {
                tokenB
            }
        }))
        kirora.identifyAsync()
        delay(50)
        kirora.identify()
        delay(700)
        kirora.track("After")
        kirora.waitQueued(1)
        kirora.flush()
        waitUntil(message = "sent") { fake.batchAuthorizations.isNotEmpty() }
        assertTrue(fake.batchAuthorizations.all { it == "Bearer $tokenB" })
    }

    /** user-a signed in, and an identify() waiting for [token]; what [during] tracks belongs to whoever it signs in. */
    private suspend fun whileAnotherSignInWaits(token: CompletableDeferred<String>, during: suspend (Kirora, identifying: Job) -> Unit) = coroutineScope {
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = { token.await() }))
        kirora.identify(tokenA)
        // Nothing is sent, so every event stays to be looked at.
        fake.batchResponder = { _, _ -> throw java.io.IOException("offline") }
        kirora.track("Before")
        kirora.waitQueued(1)
        val identifying = launch { runCatching { kirora.identify() } }
        waitUntil(message = "sign-in under way") { kirora.identity.signInUnderWay }
        during(kirora, identifying)
        identifying.join()
    }

    private suspend fun Kirora.eventsOf(token: String): List<String> =
        databaseForTesting!!.eventDao().oldestFor(JwtClaims.subject(token)!!, 10).map { it.name }

    @Test
    fun eventsTrackedWhileATokenIsFetchedBelongToWhoeverItSignsIn() = runBlocking {
        val token = CompletableDeferred<String>()
        whileAnotherSignInWaits(token) { kirora, identifying ->
            kirora.track("While waiting")
            kirora.waitWaiting("While waiting")
            token.complete(tokenB)
            identifying.join()
            kirora.track("After")
            waitUntil(message = "stored") { kirora.eventsOf(tokenB).size == 2 }
            assertEquals(listOf("Before"), kirora.eventsOf(tokenA))
            assertEquals(listOf("While waiting", "After"), kirora.eventsOf(tokenB))
        }
    }

    @Test
    fun eventsTrackedWhileAFetchFailsWaitForTheNextSignInAndLaterOnesAreTheSignedInUsers() = runBlocking {
        val token = CompletableDeferred<String>()
        whileAnotherSignInWaits(token) { kirora, identifying ->
            kirora.track("While waiting")
            kirora.waitWaiting("While waiting")
            token.completeExceptionally(IllegalStateException("no network"))
            identifying.join()
            kirora.track("After the failure")
            waitUntil(message = "stored") { kirora.eventsOf(tokenA).size == 2 }
            assertEquals(listOf("Before", "After the failure"), kirora.eventsOf(tokenA))
            assertEquals(listOf("While waiting"), kirora.waiting())
            kirora.identify(tokenB)
            assertEquals(listOf("While waiting"), kirora.eventsOf(tokenB))
        }
    }

    @Test
    fun identifyWithATokenEndsTheWaitOfAnEarlierFetch() = runBlocking {
        val token = CompletableDeferred<String>()
        whileAnotherSignInWaits(token) { kirora, _ ->
            kirora.track("While waiting")
            kirora.waitWaiting("While waiting")
            kirora.identify(tokenB)
            kirora.track("After")
            waitUntil(message = "stored") { kirora.eventsOf(tokenB).size == 2 }
            token.complete(tokenA)
        }
    }

    @Test
    fun logoutDropsEventsTrackedWhileATokenIsFetched() = runBlocking {
        val token = CompletableDeferred<String>()
        whileAnotherSignInWaits(token) { kirora, _ ->
            kirora.track("While waiting")
            kirora.waitWaiting("While waiting")
            kirora.logout()
            kirora.waitQueued(0)
            token.complete(tokenB)
        }
    }

    @Test
    fun anEarlierSignInDoesNotAdoptWhatWaitsForALaterOne() = runBlocking {
        val token = CompletableDeferred<String>()
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = { token.await() }))
        fake.batchResponder = { _, _ -> throw java.io.IOException("offline") }
        // user-a is signed in, but their adoption hasn't run yet.
        val release = java.util.concurrent.CountDownLatch(1)
        Kirora.holdQueueForTesting(release)
        kirora.track("Before")
        val first = launch { kirora.identify(tokenA) }
        waitUntil(message = "signed in") { kirora.isIdentified }
        val second = launch { kirora.identify() }
        waitUntil(message = "the later one under way") { kirora.identity.eventOwner == null }
        kirora.track("While waiting")
        release.countDown()
        first.join()
        kirora.waitWaiting("While waiting")
        assertEquals(listOf("Before"), kirora.eventsOf(tokenA))
        token.complete(tokenB)
        second.join()
        assertEquals(listOf("While waiting"), kirora.eventsOf(tokenB))
    }

    @Test
    fun aVisitBegunWhileATokenIsFetchedIsTheSignedInUsers() = runBlocking {
        val token = CompletableDeferred<String>()
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = true, trackAppLifecycle = false, fetchUserToken = { token.await() }))
        fake.batchResponder = { _, _ -> throw java.io.IOException("offline") }
        kirora.identify(tokenA)
        kirora.sessionManager!!.reset() // over, as after 30 minutes away
        val identifying = launch { runCatching { kirora.identify() } }
        waitUntil(message = "sign-in under way") { kirora.identity.signInUnderWay }
        kirora.track("While waiting")
        kirora.waitWaiting("While waiting")
        val waiting = kirora.databaseForTesting!!.eventDao().unowned().single { it.name == "While waiting" }
        assertEquals(JwtClaims.subject(tokenA), waiting.visitOwner)
        assertEquals(JwtClaims.subject(tokenA), kirora.sessionManager!!.currentOwner)
        token.completeExceptionally(IllegalStateException("no network"))
        identifying.join()
    }

    @Test
    fun anIdentifyALaterOneReplacedNeverFails() = runBlocking {
        val tokens = listOf(CompletableDeferred<String>(), CompletableDeferred())
        val fetches = AtomicInteger()
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = { tokens[fetches.getAndIncrement()].await() }))
        val first = async { runCatching { kirora.identify() } }
        waitUntil(message = "the first fetch") { fetches.get() == 1 }
        val second = async { runCatching { kirora.identify() } }
        waitUntil(message = "the second fetch") { fetches.get() == 2 }
        tokens[0].completeExceptionally(IllegalStateException("no network"))
        assertTrue("replaced", first.await().isSuccess)
        assertFalse(kirora.isIdentified)
        tokens[1].completeExceptionally(IllegalStateException("no network"))
        assertTrue("the latest still throws", second.await().exceptionOrNull() is UserTokenError)
    }

    @Test
    fun aReplacementInstanceKeepsTheSignedInUser() = runBlocking {
        val first = start()
        first.identify(tokenA)
        val second = start(clearQueue = false)
        assertTrue(second.isIdentified)
        assertFalse(first.isInitialized)
    }

    @Test
    fun identifyingTheSameUserAgainMidSendPostsEachEventOnce() = runBlocking {
        val kirora = start()
        kirora.identifyAndFlush(tokenA)
        val release = CompletableDeferred<Unit>()
        fake.batchResponder = { request, _ ->
            if (fake.batchRequests.size == 1) release.await()
            FakeKiroraApiService.accepted(request)
        }
        kirora.track("First")
        kirora.waitQueued(1)
        val firstFlush = launch(Dispatchers.Default) { kirora.flush() }
        waitUntil(message = "the first batch on its way") { fake.batchRequests.size == 1 }

        // Same user, new token, while that batch waits for its answer.
        kirora.identify(jwt("user-a", nonce = "refreshed"))
        kirora.track("Second")
        kirora.waitQueued(2)
        val secondFlush = launch(Dispatchers.Default) { kirora.flush() }
        delay(200)
        release.complete(Unit)
        firstFlush.join()
        secondFlush.join()
        kirora.waitQueued(0)

        assertEquals(2, fake.batchRequests.size)
        assertEquals(listOf("First", "Second"), fake.sentEventNames)
    }
}
