package com.kirora.androidsdk

import com.kirora.androidsdk.model.KiroraOptions
import com.kirora.androidsdk.model.KiroraPushOptions
import com.kirora.androidsdk.model.PushStatus
import com.kirora.androidsdk.net.FakeKiroraApiService
import com.kirora.androidsdk.net.models.DataEnvelope
import com.kirora.androidsdk.net.models.DeviceAnswer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/** "Device cleanup after sign-out" with no user token held: the registration's device secret (22 Nov). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class DeviceSecretTest : KiroraTestBase() {
    private val token = jwt("user-a")
    private val push = KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, push = KiroraPushOptions())
    /** The secret the installation sent with its first registration. */
    private val secret: String
        get() = fake.deviceRegistrations.first().second.deviceSecret!!

    private val unavailable: suspend () -> Response<Unit> = { FakeKiroraApiService.error(503, "UNAVAILABLE") }

    /** A client with user-a registered, then a relaunch: nobody signed in yet. */
    private fun relaunchedAfterRegistering(clock: () -> Long = System::currentTimeMillis): Kirora = runBlocking {
        val first = start(push)
        first.identify(token)
        assertEquals(1, fake.deviceRegistrations.size)
        first.destroy()
        start(push, clearQueue = false, clock = clock)
    }

    @Test
    fun aSignOutBeforeIdentifyAfterARelaunchStillDetachesByTheSecret() = runBlocking {
        val kirora = relaunchedAfterRegistering()
        kirora.logout()
        assertEquals(kirora.deviceId to "Device $secret", fake.deviceDeletions.single())
        assertEquals("2026-11-16T10:00:00.000Z", fake.deletionLastSeenAt.single())
        // Dropped once answered: a second sign-out has nothing to detach.
        kirora.logout()
        assertEquals(1, fake.deviceDeletions.size)
    }

    @Test
    fun aDetachTheProcessDidntFinishIsRetriedAfterARestartWithTheSecret() = runBlocking {
        val first = start(push)
        first.identify(token)
        fake.deleteResponder = unavailable
        first.logout()
        assertEquals("first with the user's token", "Bearer $token", fake.deviceDeletions.single().second)
        first.destroy()

        fake.deleteResponder = null
        val restarted = start(push, clearQueue = false)
        waitUntil(message = "the retry after the restart") { fake.deviceDeletions.size == 2 }
        assertEquals(restarted.deviceId to "Device $secret", fake.deviceDeletions.last())
        restarted.destroy()

        // Done: a further restart doesn't send it again.
        start(push, clearQueue = false)
        kotlinx.coroutines.delay(300)
        assertEquals(2, fake.deviceDeletions.size)
    }

    /** The process ends with the user signed out and their registration still waiting for its answer. */
    private suspend fun endedDuringARegistration() {
        val first = start(push)
        fake.deviceResponder = { kotlinx.coroutines.awaitCancellation() }
        first.identifyAsync(token)
        waitUntil(message = "the registration sent") { fake.deviceRegistrations.size == 1 }
        first.logoutAsync()
        first.destroy()
        assertEquals(0, fake.deviceDeletions.size)
        fake.deviceResponder = null
    }

    @Test
    fun aRegistrationUnansweredAtTheSignOutIsDetachedAtTheNextStart() = runBlocking {
        endedDuringARegistration()
        val restarted = start(push, clearQueue = false)
        waitUntil(message = "the detachment") { fake.deviceDeletions.size == 1 }
        assertEquals(restarted.deviceId to "Device $secret", fake.deviceDeletions.single())
        assertEquals(listOf(null), fake.deletionLastSeenAt.toList())
    }

    @Test
    fun aDetachmentThatNamesNoRegistrationEndsOnceANewOneStarts() = runBlocking {
        endedDuringARegistration()
        fake.deleteResponder = unavailable
        val restarted = start(push, clearQueue = false)
        waitUntil(message = "the first attempt") { fake.deviceDeletions.size == 1 }
        assertEquals(1, restarted.pushManager!!.pendingCleanups)
        restarted.identify(token)
        waitUntil(message = "registered again") { fake.deviceRegistrations.size == 2 }
        waitUntil(message = "dropped") { restarted.pushManager!!.pendingCleanups == 0 }
    }

    @Test
    fun aRegistrationThatNeverGotAnAnswerIsDetachedBySignOutToo() = runBlocking {
        val kirora = start(push)
        val lost = kotlinx.coroutines.CompletableDeferred<Unit>()
        fake.deviceResponder = {
            lost.await()
            throw java.io.IOException("connection lost")
        }
        kirora.identifyAsync(token)
        waitUntil(message = "the registration sent") { fake.deviceRegistrations.size == 1 }
        kirora.logoutAsync()
        lost.complete(Unit)
        waitUntil(message = "the detachment") { fake.deviceDeletions.size == 1 }
        assertEquals("Device $secret", fake.deviceDeletions.single().second)
        waitUntil(message = "done") { kirora.pushManager!!.pendingCleanups == 0 }
    }

    @Test
    fun aRefusalThatIsNotKirorasIsRetried() = runBlocking {
        val first = start(push)
        first.identify(token)
        // A Wi-Fi sign-in page answers in Kirora's place.
        fake.deleteResponder = { FakeKiroraApiService.errorWithBody(403, "<html>Sign in to the Wi-Fi</html>") }
        first.logout()
        assertEquals(1, fake.deviceDeletions.size)
        first.destroy()

        fake.deleteResponder = null
        start(push, clearQueue = false)
        waitUntil(message = "the retry") { fake.deviceDeletions.size == 2 }
        assertEquals("Device $secret", fake.deviceDeletions.last().second)
    }

    @Test
    fun onlyKirorasOwn204EndsTheRemoval() = runBlocking {
        val first = start(push)
        first.identify(token)
        // A proxy's page, sent as a success.
        fake.deleteResponder = { Response.success(200, Unit) }
        first.logout()
        assertEquals(1, fake.deviceDeletions.size)
        first.destroy()

        fake.deleteResponder = null
        start(push, clearQueue = false)
        waitUntil(message = "the retry") { fake.deviceDeletions.size == 2 }
    }

    @Test
    fun aPendingDetachIsDroppedAfter24HoursFromTheSignOut() = runBlocking {
        val first = start(push)
        first.identify(token)
        fake.deleteResponder = unavailable
        first.logout()
        first.destroy()

        fake.deleteResponder = null
        val dayLater = System.currentTimeMillis() + 24 * 60 * 60 * 1000L + 1
        start(push, clearQueue = false, clock = { dayLater })
        kotlinx.coroutines.delay(300)
        assertEquals("not retried past 24 hours", 1, fake.deviceDeletions.size)
    }

    @Test
    fun a409AlsoEndsThePendingDetach() = runBlocking {
        val first = start(push)
        first.identify(token)
        fake.deleteResponder = unavailable
        first.logout()
        first.destroy()

        fake.deleteResponder = { FakeKiroraApiService.error(409, "CONFLICT") }
        val second = start(push, clearQueue = false)
        waitUntil(message = "the retry") { fake.deviceDeletions.size == 2 }
        second.destroy()
        fake.deleteResponder = null
        start(push, clearQueue = false)
        kotlinx.coroutines.delay(300)
        assertEquals(2, fake.deviceDeletions.size)
    }

    @Test
    fun everyRegistrationSendsTheInstallationsOneSecretTheDeniedFormToo() = runBlocking {
        val first = start(push)
        first.identify(token)
        org.robolectric.Shadows.shadowOf(context.getSystemService(android.app.NotificationManager::class.java)).setNotificationsEnabled(false)
        first.identify(jwt("user-b"))
        assertEquals("denied", fake.deviceRegistrations.last().second.permission)
        val secrets = fake.deviceRegistrations.map { it.second.deviceSecret }
        assertEquals(2, secrets.size)
        assertEquals("one per installation, never rotated", 1, secrets.toSet().size)
        assertTrue("32 bytes, base64url: $secret", Regex("^[A-Za-z0-9_-]{43}$").matches(secret))
        // Kept after a detach is answered.
        first.logout()
        first.identify(token)
        assertEquals(secret, fake.deviceRegistrations.last().second.deviceSecret)
    }

    // ---- a 401 to the user's token ----------------------------------------------------------------

    @Test
    fun aRefusedUserTokenGoesOnAtOnceWithTheSecret() = runBlocking {
        val kirora = start(push)
        kirora.identify(token)
        // The token refused (expired, say); the secret accepted.
        fake.deleteResponder = {
            if (fake.deviceDeletions.last().second!!.startsWith("Bearer ")) FakeKiroraApiService.error(401, "UNAUTHORIZED")
            else Response.success(204, Unit)
        }
        kirora.logout()
        assertEquals(listOf("Bearer $token", "Device $secret"), fake.deviceDeletions.map { it.second })
    }

    @Test
    fun aRefusedSecretIsTheEnd() = runBlocking {
        val kirora = start(push)
        kirora.identify(token)
        fake.deleteResponder = { FakeKiroraApiService.error(401, "UNAUTHORIZED") }
        kirora.logout()
        kirora.destroy()
        assertEquals(2, fake.deviceDeletions.size)
        // Not resumed at the next launch either.
        fake.deleteResponder = null
        start(push, clearQueue = false)
        kotlinx.coroutines.delay(300)
        assertEquals(2, fake.deviceDeletions.size)
    }

    @Test
    fun turningPushOffWithNobodySignedInDetachesByTheSecret() = runBlocking {
        val kirora = relaunchedAfterRegistering()
        kirora.setPushEnabled(false)
        assertEquals(kirora.deviceId to "Device $secret", fake.deviceDeletions.single())
    }

    @Test
    fun aSignOutWithNobodySignedInLeavesAloneWhoeverSignsInMeanwhile() = runBlocking {
        val kirora = relaunchedAfterRegistering()
        // identify() during the sign-out's wait: by the time the detach captures the registration, C has it.
        kirora.identify(jwt("user-c"))
        kirora.pushManager!!.detachLastRegistration(deadline = null)
        assertTrue("C's registration is kept", fake.deviceDeletions.isEmpty())
    }

    @Test
    fun aSignOutWithNobodySignedInStillDetachesAnEarlierUsersRegistration() = runBlocking {
        val kirora = relaunchedAfterRegistering()
        // C signs in meanwhile, but their own registration hasn't happened: the record is still A's.
        fake.deviceResponder = { FakeKiroraApiService.error(503, "UNAVAILABLE") }
        kirora.identify(jwt("user-c"))
        kirora.pushManager!!.detachLastRegistration(deadline = null)
        assertEquals("A's registration goes", kirora.deviceId to "Device $secret", fake.deviceDeletions.single())
    }

    // ---- the device's own choice, made while something else is under way ---------------------------

    /** Runs [act] while a new sign-in waits for its registration, which [release] lets go on. */
    private suspend fun whileRegistering(kirora: Kirora, act: suspend (release: () -> Unit) -> Unit) {
        val release = CompletableDeferred<Unit>()
        fake.deviceResponder = {
            release.await()
            Response.success(DataEnvelope(DeviceAnswer(lastSeenAt = "2026-11-16T10:00:00.000Z")))
        }
        val before = fake.deviceRegistrations.size
        val signIn = CoroutineScope(Dispatchers.IO).launch { runCatching { kirora.identify(token) } }
        waitUntil(message = "registering") { fake.deviceRegistrations.size == before + 1 }
        act { release.complete(Unit) }
        release.complete(Unit)
        signIn.join()
    }

    @Test
    fun turningPushOffDuringASlowSignInIsKeptThroughARestart() = runBlocking {
        val kirora = relaunchedAfterRegistering()
        fake.deviceDeletions.clear()
        val asked = CompletableDeferred<Unit>()
        // Another user's sign-in, which never ends before the app does.
        fake.pushAppResponder = { asked.complete(Unit); awaitCancellation() }
        val app = CoroutineScope(Dispatchers.IO)
        app.launch { runCatching { kirora.identify(jwt("user-b")) } }
        asked.await()
        kirora.setPushEnabledAsync(false)
        kirora.destroy()
        assertTrue("not detached yet", fake.deviceDeletions.isEmpty())

        fake.pushAppResponder = null
        val next = start(push, clearQueue = false)
        waitUntil(message = "detached at the next start") { fake.deviceDeletions.isNotEmpty() }
        assertEquals(next.deviceId to "Device $secret", fake.deviceDeletions.single())
        val registered = fake.deviceRegistrations.size
        next.identify(token)
        assertEquals("still off", registered, fake.deviceRegistrations.size)
    }

    @Test
    fun theLastOfTwoQuickChoicesWins() = runBlocking {
        for (last in listOf(true, false)) {
            val kirora = start(push)
            kirora.setPushEnabled(true)
            whileRegistering(kirora) { release ->
                val done = java.util.concurrent.atomic.AtomicInteger()
                kirora.setPushEnabledAsync(!last) { done.incrementAndGet() }
                kirora.setPushEnabledAsync(last) { done.incrementAndGet() }
                release()
                waitUntilOnMain(message = "both done") { done.get() == 2 }
            }
            assertEquals("last: $last", if (last) PushStatus.ENABLED else PushStatus.DISABLED, kirora.getPushStatus())
            kirora.setPushEnabled(false)
            kirora.destroy()
        }
    }

    @Test
    fun turningPushOffWhileARegistrationRunsDetachesWhatItLeaves() = runBlocking {
        val kirora = start(push)
        whileRegistering(kirora) { release ->
            kirora.setPushEnabledAsync(false)
            release()
            waitUntil(message = "detached") { fake.deviceDeletions.isNotEmpty() }
        }
        assertEquals(kirora.deviceId to "Bearer $token", fake.deviceDeletions.single())
        assertEquals(PushStatus.DISABLED, kirora.getPushStatus())
    }

    @Test
    fun turningPushOffDetachesAnEarlierUsersRegistrationToo() = runBlocking {
        val kirora = relaunchedAfterRegistering()
        fake.deviceResponder = { FakeKiroraApiService.error(503, "UNAVAILABLE") }
        kirora.identify(jwt("user-b"))
        kirora.setPushEnabled(false)
        assertEquals("A's registration goes", kirora.deviceId to "Device $secret", fake.deviceDeletions.single())
    }
}
