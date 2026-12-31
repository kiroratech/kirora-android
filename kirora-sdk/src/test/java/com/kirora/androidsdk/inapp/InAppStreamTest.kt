package com.kirora.androidsdk.inapp

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.gson.JsonObject
import com.kirora.androidsdk.Kirora
import com.kirora.androidsdk.KiroraEnvironment
import com.kirora.androidsdk.KiroraTestBase
import com.kirora.androidsdk.jwt
import com.kirora.androidsdk.model.KiroraInAppOptions
import com.kirora.androidsdk.model.KiroraOptions
import com.kirora.androidsdk.net.FakeKiroraApiService
import com.kirora.androidsdk.net.FakeStream
import com.kirora.androidsdk.waitUntil
import com.kirora.androidsdk.waitUntilOnMain
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The in-app stream and what it holds (in-app-messaging.md, "Transport and the client API"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class InAppStreamTest : KiroraTestBase() {

    /** The app's screens, as ProcessLifecycleOwner reports them (Robolectric doesn't drive it). */
    private val screens = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /** Each Connect gets the next stream; one without a stream waiting gets a fresh one. */
    private val streams = LinkedBlockingQueue<FakeStream>()
    private val opened = CopyOnWriteArrayList<FakeStream>()

    private val timing = InAppDependencies.Timing(
        quietMs = 1_500L,
        reconnectMs = 50L,
        maxRetryMs = 200L,
        confirmTimeoutMs = 1_000L,
        confirmRetryMs = 50L
    )

    @Before
    fun setUp() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        Kirora.processLifecycle = { screens.registry }
        screens.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        fake.connectResponder = {
            val stream = streams.poll() ?: FakeStream()
            opened.add(stream)
            stream.response
        }
    }

    private fun client(options: KiroraOptions = KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false)): Kirora {
        val kirora = Kirora(context, options, KiroraEnvironment(pushBridge = bridge, apiService = fake, inAppTiming = timing))
        com.kirora.androidsdk.utils.KiroraLogger.logLevel = com.kirora.androidsdk.model.LogLevel.DEBUG
        runBlocking { kirora.awaitReady() }
        return kirora
    }

    private fun foreground() = screens.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    private fun background() = screens.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)

    private val Kirora.session: InAppSession get() = inApp!!.session!!

    /** The [n]th stream opened, once it is. */
    private suspend fun stream(n: Int): FakeStream {
        waitUntil(message = "connect $n") { opened.size >= n }
        return opened[n - 1]
    }

    private fun FakeStream.connected(unchanged: Boolean = false, streamId: String = "33333333-3333-4333-8333-333333333333") =
        send("connected", """{"streamId":"$streamId","serverTime":"2026-12-20T10:00:00.000Z","unchanged":$unchanged,"inbox":{"settings":{}},"unreadCount":0}""")

    /** The version is held, and saved for the next start. */
    private suspend fun versionSaved(kirora: Kirora) = waitUntil(message = "version kept") {
        kirora.session.stateVersion == 7L && context.dataDir.walk().any { it.name == "state.json" && it.readText().contains("\"stateVersion\":7") }
    }

    private fun FakeStream.delivery(json: JsonObject) = send("delivery", json.toString())

    @Test
    fun connectsInTheForegroundWithTheSdkDetailsAndNoVersionAtFirst() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).connected()
        val body = fake.inAppConnects.first()
        val sdk = body.getAsJsonObject("sdk")
        assertEquals("android", sdk.get("platform").asString)
        assertTrue(Regex("^\\d+\\.\\d+\\.\\d+$").matches(sdk.get("sdkVersion").asString))
        assertEquals("1.0", sdk.get("format").asString)
        assertEquals(0, sdk.getAsJsonArray("placements").size())
        assertFalse(body.has("stateVersion"))
    }

    private fun appVersion(version: String?) {
        org.robolectric.Shadows.shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).versionName = version
    }

    /** Under a wrapper too, whose own name is the details' platform. */
    @Test
    fun theAppsVersionGoesWithTheSdkDetails() = runBlocking {
        appVersion("2.4.0")
        Kirora.setWrapperSdk("kirora-react-native", "1.2.0")
        try {
            val kirora = client()
            kirora.identify(jwt("user-a"))
            foreground()
            stream(1).connected()
            assertEquals("""{"platform":"android","version":"2.4.0"}""", fake.inAppConnects.first().getAsJsonObject("sdk").get("app").toString())
            waitUntil(message = "connected") { kirora.session.streamId != null }
            kirora.inApp!!.placementAdded("home_top")
            waitUntil(message = "details") { fake.inAppSdkDetails.size == 1 }
            assertEquals("""{"platform":"android","version":"2.4.0"}""", fake.inAppSdkDetails.single().get("app").toString())
        } finally {
            com.kirora.androidsdk.utils.SdkInfo.resetForTesting()
        }
    }

    @Test
    fun anAppWithNoVersionSendsNone() = runBlocking {
        for (version in listOf(null, " ")) {
            fake.inAppConnects.clear()
            appVersion(version)
            val kirora = client()
            kirora.identify(jwt("user-a"))
            foreground()
            waitUntil(message = "connect") { fake.inAppConnects.isNotEmpty() }
            assertFalse(fake.inAppConnects.first().getAsJsonObject("sdk").has("app"))
            kirora.logout()
        }
    }

    @Test
    fun noStreamWhileTheAppIsInTheBackground() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        delay(200)
        assertTrue(fake.inAppConnects.isEmpty())
        foreground()
        stream(1)
        Unit
    }

    @Test
    fun theVersionIsKeptOnlyOnceReadyArrivesAndSentAtTheNextConnect() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(deliveryJson())
        waitUntil(message = "held") { kirora.session.heldForTesting().size == 1 }
        assertNull(kirora.session.stateVersion)
        first.send("ready", """{"stateVersion":7}""")
        versionSaved(kirora)
        first.end()
        stream(2)
        assertEquals(7L, fake.inAppConnects[1].get("stateVersion").asLong)
    }

    @Test
    fun aStreamCutOffBeforeReadyLeavesNoVersion() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(deliveryJson())
        first.end()
        stream(2)
        assertFalse(fake.inAppConnects[1].has("stateVersion"))
    }

    @Test
    fun aRestartKeepsASnoozeAndThatAMessageWasShown() = runBlocking {
        val first = client()
        val presenter = FakePresenter()
        first.inApp!!.presenter = presenter
        first.identify(jwt("user-a"))
        foreground()
        stream(1).apply {
            connected()
            delivery(deliveryJson())
            send("ready", """{"stateVersion":7}""")
        }
        waitUntil(message = "shown") { presenter.drawn.isNotEmpty() }
        fun state() = context.dataDir.walk().first { it.name == "state.json" }.readText()
        val message = presenter.drawn[0]
        first.session.let { it.report(it.newReport(message.messageId, message.revision, "displayed"), about = message) }
        waitUntil(message = "saved as shown while still on screen") { "\"displayed\":true" in state() }
        presenter.gone.complete(InAppPresenter.Shown(closed = false, snoozedForMs = 3 * 24 * 3_600_000L))
        waitUntil(message = "snooze saved") { "notBefore" in state() }
        first.destroy()

        val again = FakePresenter()
        val second = client()
        second.inApp!!.presenter = again
        second.identify(jwt("user-a"))
        stream(2).connected(unchanged = true)
        waitUntil(message = "held") { second.session.heldForTesting().size == 1 }
        delay(300)
        assertTrue("still snoozed", again.drawn.isEmpty())
        assertEquals("not asked about either", 1, fake.inAppConfirms.size)
    }

    @Test
    fun signingInAgainConnectsAtOnceHoweverLongTheWaitHadGrown() = runBlocking {
        fake.connectResponder = { FakeKiroraApiService.error(503) }
        val kirora = Kirora(context, KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false), KiroraEnvironment(
            pushBridge = bridge, apiService = fake, inAppTiming = InAppDependencies.Timing(reconnectMs = 60_000L, maxRetryMs = 60_000L)
        ))
        kirora.awaitReady()
        kirora.identify(jwt("user-a"))
        foreground()
        waitUntil(message = "failed once") { fake.inAppConnects.size == 1 }
        delay(200)
        assertEquals(1, fake.inAppConnects.size)
        kirora.identify(jwt("user-a", nonce = "fresh"))
        waitUntil(message = "tried again") { fake.inAppConnects.size == 2 }
    }

    @Test
    fun aPageThatArrivesBeforeReadyStaysInTheNewList() {
        val inbox = InAppInbox({ null }, {})
        inbox.connected(json("""{"unreadCount":0,"inboxNextCursor":"c1"}"""))
        inbox.receive(inboxEntry(id(1)))
        val page = inbox.startPage()!!
        inbox.addPage(page, items(inboxEntry(id(2))), "c2")
        inbox.ready()
        assertEquals(setOf(id(1), id(2)), inbox.list().map { it.messageId }.toSet())
        assertEquals("c2", inbox.nextCursor)
    }

    @Test
    fun aRestartSendsTheSavedVersionAndHoldsTheSavedMessages() = runBlocking {
        val first = client()
        first.identify(jwt("user-a"))
        foreground()
        stream(1).apply {
            connected()
            delivery(deliveryJson())
            send("ready", """{"stateVersion":7}""")
        }
        versionSaved(first)
        first.destroy()

        val second = client()
        second.identify(jwt("user-a"))
        stream(2).connected(unchanged = true)
        assertEquals(7L, fake.inAppConnects[1].get("stateVersion").asLong)
        assertEquals(1, second.session.heldForTesting().size)
    }

    @Test
    fun anotherUserGetsNeitherTheVersionNorTheMessages() = runBlocking {
        val first = client()
        first.identify(jwt("user-a"))
        foreground()
        stream(1).apply {
            connected()
            delivery(deliveryJson())
            send("ready", """{"stateVersion":7}""")
        }
        versionSaved(first)
        first.identify(jwt("user-b"))
        stream(2)
        assertFalse(fake.inAppConnects[1].has("stateVersion"))
        assertTrue(first.session.heldForTesting().isEmpty())
    }

    @Test
    fun loggingOutAsAnotherUserSignsInForgetsTheFirstOnesToo() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).apply {
            connected()
            delivery(deliveryJson())
            send("ready", """{"stateVersion":7}""")
        }
        versionSaved(kirora)
        // User B is known, but in-app messages haven't been told yet, when the logout comes.
        val manager = kirora.inApp!!
        val old = kirora.session
        val identity = com.kirora.androidsdk.identity.Identity(null)
        identity.signIn(jwt("user-b")) { _, _ -> }
        kirora.identity.end()
        manager.signedOut(identity.user!!)
        assertTrue(old.ended)
        assertNull(manager.session)
        waitUntil(message = "deleted") { context.dataDir.walk().none { it.name == "state.json" && it.length() > 0 } }
    }

    @Test
    fun signingOutAfterARelaunchForgetsTheVisitToo() = runBlocking {
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.logout()
        assertEquals(1, presenter.visitsEnded)
    }

    @Test
    fun anAnswerThatIsntKirorasNeverStopsTheStream() = runBlocking {
        // A captive portal's page: no Kirora error code.
        fake.connectResponder = { retrofit2.Response.error(403, okhttp3.ResponseBody.create(null, "<html>Sign in to Wi-Fi</html>")) }
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        waitUntil(message = "tried again") { fake.inAppConnects.size >= 2 }
        assertFalse(kirora.session.stopped)
    }

    @Test
    fun anExpiryNamesThePlaceOnlyWhenItNeverAppeared() = runBlocking {
        val kirora = client()
        val presenter = FakePresenter(ready = false)
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        val stream = stream(1).apply { connected() }
        fun sent() = fake.inAppReports.flatMap { it.getAsJsonArray("reports").map { r -> r.asJsonObject } }.mapNotNull { it.get("reason")?.asString }
        // Kirora's clock says 10:00:00 as the stream connects.
        fun message(n: Int, display: String) = deliveryJson {
            addProperty("messageId", "11111111-1111-4111-8111-11111111111$n")
            addProperty("expiresAt", "2026-12-20T10:00:01.000Z")
            add("display", com.google.gson.JsonParser.parseString(display))
        }
        stream.delivery(message(1, """{ "mode": "inline", "placementId": "home" }"""))
        stream.delivery(message(2, """{ "mode": "tooltip", "elementId": "cart" }"""))
        waitUntil(timeoutMs = 20_000, message = "never there") { sent().size == 2 }
        assertEquals(setOf("placementMissing", "elementMissing"), sent().toSet())
        presenter.placed = true
        // A new stream, which sets Kirora's clock to 10:00:00 again.
        background()
        waitUntil(message = "closed") { kirora.session.connected.value == null }
        val before = opened.size
        foreground()
        val next = stream(before + 1).apply { connected() }
        next.delivery(message(3, """{ "mode": "inline", "placementId": "home" }"""))
        waitUntil(timeoutMs = 20_000, message = "there, but never shown") { sent().size == 3 }
        assertEquals("expired", sent().last())
    }

    @Test
    fun whatIsSavedOutlivesEventsAndARefusalBeforeSignIn() = runBlocking {
        val first = client()
        first.identify(jwt("user-a"))
        foreground()
        stream(1).apply {
            connected()
            delivery(deliveryJson())
            send("ready", """{"stateVersion":7}""")
        }
        versionSaved(first)
        first.destroy()
        val second = client()
        second.track("App Opened")
        second.setTrackingConsent(false)
        delay(500)
        second.identify(jwt("user-a"))
        stream(2).connected(unchanged = true)
        assertEquals(7L, fake.inAppConnects[1].get("stateVersion").asLong)
        assertEquals(1, second.session.heldForTesting().size)
    }

    @Test
    fun confirmWaitsForASlowNewToken() = runBlocking {
        val kirora = client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = {
            // Longer than Confirm may take.
            delay(timing.confirmTimeoutMs + 500)
            jwt("user-a", nonce = "new")
        }))
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        val asked = java.util.concurrent.atomic.AtomicInteger()
        fake.confirmResponder = { _, _ -> if (asked.incrementAndGet() == 1) FakeKiroraApiService.error(401) else FakeKiroraApiService.confirmAnswer("show") }
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).apply { connected(); delivery(deliveryJson()) }
        waitUntil(timeoutMs = 15_000, message = "drawn") { presenter.drawn.size == 1 }
        assertEquals("one refusal, then the new token", 2, asked.get())
    }

    @Test
    fun askingForTheInboxAgainTriesAStreamThatHadStopped() = runBlocking {
        fake.connectResponder = { FakeKiroraApiService.error(400, "SDK_NOT_SUPPORTED") }
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        waitUntil(message = "stopped") { kirora.session.stopped }
        val before = fake.inAppConnects.size
        delay(300)
        assertEquals("not on its own", before, fake.inAppConnects.size)
        kirora.inApp!!.retryInbox()
        waitUntil(message = "tried again") { fake.inAppConnects.size > before }
    }

    @Test
    fun logoutClosesTheStreamAndForgetsWhatWasSaved() = runBlocking {
        val first = client()
        first.identify(jwt("user-a"))
        foreground()
        val stream = stream(1).apply {
            connected()
            delivery(deliveryJson())
            send("ready", """{"stateVersion":7}""")
        }
        versionSaved(first)
        first.logout()
        waitUntil(message = "stream closed") { stream.closedByClient }
        assertNull(first.inApp!!.session)
        first.destroy()

        val second = client()
        second.identify(jwt("user-a"))
        stream(2)
        assertFalse(fake.inAppConnects[1].has("stateVersion"))
        assertTrue(second.session.heldForTesting().isEmpty())
    }

    @Test
    fun aQuietStreamIsDroppedAndOpenedAgain() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        // No ping: after the quiet time the SDK closes it and connects again.
        waitUntil(timeoutMs = 5_000, message = "reconnect") { opened.size >= 2 }
        assertTrue(first.closedByClient)
    }

    @Test
    fun pingsKeepTheStreamOpen() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        repeat(8) {
            delay(400)
            first.ping()
        }
        assertEquals(1, opened.size)
        assertFalse(first.closedByClient)
    }

    @Test
    fun goingToTheBackgroundClosesTheStreamAndComingBackOpensItAtOnce() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        background()
        waitUntil(message = "closed") { first.closedByClient }
        delay(300)
        assertEquals(1, opened.size)
        foreground()
        stream(2)
        Unit
    }

    @Test
    fun aStreamAnsweredAsTheAppGoesToTheBackgroundIsClosed() = runBlocking {
        val answered = FakeStream()
        fake.connectResponder = {
            background()
            // Not cancelled itself, as an answer already on its way: only what follows is.
            Thread.sleep(200)
            answered.response
        }
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        waitUntil(message = "closed") { answered.closedByClient }
    }

    @Test
    fun reconnectWaitsTheDelayKiroraAsksFor() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        val endedAt = System.currentTimeMillis()
        first.send("reconnect", """{"delayMs":500}""")
        first.end()
        stream(2)
        assertTrue(System.currentTimeMillis() - endedAt >= 450)
    }

    @Test
    fun inAppOffForTheWorkspaceStopsAskingUntilTheAppStartsAgain() = runBlocking {
        fake.connectResponder = null
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        waitUntil(message = "connect") { fake.inAppConnects.size == 1 }
        // Once Kirora's answer is handled, not only sent.
        waitUntil(message = "off") { kirora.inApp!!.disabled }
        background()
        kirora.identify(jwt("user-a"))
        foreground()
        delay(300)
        assertEquals(1, fake.inAppConnects.size)
        assertTrue(kirora.inApp!!.disabled)
        // Off for the workspace: the inbox draws nothing, as with nobody signed in.
        assertTrue(kirora.inApp!!.inbox === InboxView.EMPTY)
    }

    @Test
    fun inAppOffInTheAppNeverConnects() = runBlocking {
        val kirora = client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, inApp = KiroraInAppOptions(enabled = false)))
        kirora.identify(jwt("user-a"))
        foreground()
        delay(200)
        assertNull(kirora.inApp)
        assertTrue(fake.inAppConnects.isEmpty())
    }

    @Test
    fun aRecalledMessageClosesAndItsCopyIsNotHeldAgain() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(deliveryJson())
        waitUntil(message = "held") { kirora.session.heldForTesting().size == 1 }
        first.send("recall", """{"dispatchId":"22222222-2222-4222-8222-222222222222"}""")
        waitUntil(message = "recalled") { kirora.session.heldForTesting().isEmpty() }
        first.delivery(deliveryJson(revision = 2))
        delay(150)
        assertTrue(kirora.session.heldForTesting().isEmpty())
    }

    @Test
    fun aMessageAskedForIsNotShownWhenItsSendingWasRecalledWhileKiroraAnswered() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        waitUntil(message = "connected") { kirora.session.streamId != null }
        first.send("recall", """{"dispatchId":"22222222-2222-4222-8222-222222222222"}""")
        delay(150)
        kirora.session.showNow { _, _, _ ->
            retrofit2.Response.success<com.google.gson.JsonElement>(com.google.gson.JsonParser.parseString(
                """{"data":{"decision":"show","delivery":${deliveryJson()}}}"""
            ))
        }
        delay(150)
        assertTrue(kirora.session.heldForTesting().isEmpty())
    }

    @Test
    fun restoringKeepsTheSavedVersionAndWhatTheCustomerAskedFor() = runBlocking {
        inAppFolder.mkdirs()
        val state = java.io.File(inAppFolder, "state.json")
        state.writeText(com.google.gson.JsonObject().apply {
            addProperty("subject", "u1")
            addProperty("stateVersion", 7)
            add("deliveries", com.google.gson.JsonArray().apply { add(deliveryJson().toString()) })
            add("inbox", com.google.gson.JsonParser.parseString("""{"entries":[],"unreadCount":0}"""))
            add("onDemand", com.google.gson.JsonArray().apply { add("11111111-1111-4111-8111-111111111111") })
        }.toString())
        val kirora = client()
        kirora.identify(jwt("u1"))
        waitUntil(message = "restored") { kirora.inApp?.session?.heldForTesting()?.size == 1 }
        delay(200)
        val saved = com.google.gson.JsonParser.parseString(state.readText()).asJsonObject
        assertEquals(7L, saved.get("stateVersion").asLong)
        assertEquals("11111111-1111-4111-8111-111111111111", saved.getAsJsonArray("onDemand")[0].asString)
    }

    @Test
    fun aCopyWithAnEqualOrLowerRevisionIsDiscarded() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(deliveryJson(revision = 2) { addProperty("language", "fr") })
        first.delivery(deliveryJson(revision = 1) { addProperty("language", "de") })
        first.delivery(deliveryJson(revision = 2) { addProperty("language", "es") })
        first.delivery(deliveryJson(revision = 3) { addProperty("language", "it") })
        waitUntil(message = "revision 3") { kirora.session.heldForTesting().singleOrNull()?.revision == 3L }
        assertEquals("it", kirora.session.heldForTesting().single().message.language)
    }

    @Test
    fun aDeliveryAndroidCannotDrawIsReportedUnsupported() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(cornerBanner())
        first.send("delivery", """{"messageId":"44444444-4444-4444-8444-444444444444","revision":1,"format":"1.0"}""")
        waitUntil(message = "reports") { fake.sentInAppReports.size == 2 }
        val (unsupported, failed) = fake.sentInAppReports
        assertEquals("unsupported", unsupported.get("type").asString)
        assertEquals("cornerBanner", unsupported.get("feature").asString)
        assertEquals("failed", failed.get("type").asString)
        assertEquals("invalid", failed.get("reason").asString)
        assertFalse(failed.has("displayId"))
        assertTrue(kirora.session.heldForTesting().isEmpty())
    }

    @Test
    fun withoutTrackingConsentAFailureIsNotSent() = runBlocking {
        val kirora = client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, requireTrackingConsent = true))
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(cornerBanner())
        delay(300)
        assertTrue(fake.inAppReports.isEmpty())
        // Not kept for later either: consent arriving now sends nothing of before.
        kirora.setTrackingConsent(true)
        delay(300)
        assertTrue(fake.inAppReports.isEmpty())
    }

    @Test
    fun reportsAreSentAgainUntilKiroraAnswers() = runBlocking {
        var failures = 2
        fake.reportsResponder = { body ->
            if (failures-- > 0) FakeKiroraApiService.error(503) else FakeKiroraApiService.reportsRead(body)
        }
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(cornerBanner())
        // At least 5 seconds after each failure (format 14.4).
        waitUntil(timeoutMs = 25_000, message = "sent") { fake.inAppReports.size == 3 }
        val ids = fake.inAppReports.map { it.getAsJsonArray("reports")[0].asJsonObject.get("reportId").asString }
        assertEquals("the same report, under the same id", 1, ids.toSet().size)
        waitUntil(message = "forgotten") { kirora.inApp!!.reports.waiting().isEmpty() }
    }

    @Test
    fun theInboxAtConnectReplacesWhatWasHeld() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.send("inbox", inboxEvent("55555555-5555-4555-8555-555555555555", read = false))
        first.send("inbox", inboxEvent("66666666-6666-4666-8666-666666666666", read = true))
        first.send("ready", """{"stateVersion":2}""")
        waitUntil(message = "inbox") { kirora.session.onSessionThread { kirora.session.inbox.list().size } == 2 }
        first.send("inboxState", """{"messageIds":["55555555-5555-4555-8555-555555555555"],"read":true,"deleted":false,"unreadCount":0}""")
        waitUntil(message = "read") { kirora.session.onSessionThread { kirora.session.inbox.list().all { it.read } } }
        first.end()
        val second = stream(2)
        second.send("connected", """{"streamId":"33333333-3333-4333-8333-333333333333","serverTime":"2026-12-20T10:00:00.000Z","unchanged":false,"inbox":{},"unreadCount":1}""")
        second.send("inbox", inboxEvent("77777777-7777-4777-8777-777777777777", read = false))
        second.send("ready", """{"stateVersion":3}""")
        waitUntil(message = "replaced") {
            kirora.session.onSessionThread { kirora.session.inbox.list().map { it.messageId } } == listOf("77777777-7777-4777-8777-777777777777")
        }
        assertEquals(1, kirora.session.onSessionThread { kirora.session.inbox.unreadCount })
    }

    /** A client with two inbox messages, the first unread. */
    private suspend fun withInbox(kirora: Kirora = client()): Kirora {
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.send("connected", """{"streamId":"33333333-3333-4333-8333-333333333333","serverTime":"2026-12-20T10:00:00.000Z","unchanged":false,"inbox":{"settings":{}},"unreadCount":1}""")
        first.send("inbox", inboxEvent(UNREAD, read = false, actionUrl = "https://example.com/orders"))
        first.send("inbox", inboxEvent(READ, read = true))
        first.send("ready", """{"stateVersion":2}""")
        waitUntil(message = "inbox") { kirora.getInboxMessages().size == 2 }
        return kirora
    }

    @Test
    fun anotherWorkspacesClientTakesTheLastUsersInboxOffTheScreen() = runBlocking {
        withInbox()
        val shown = com.kirora.androidsdk.ui.InAppInboxUi.view
        waitUntilOnMain(message = "drawn") { shown.value.state.messages.size == 2 }
        client(KiroraOptions(clientKey = "kirora_pk_other", trackSessions = false))
        waitUntilOnMain(message = "gone") { shown.value === InboxView.EMPTY }
    }

    @Test
    fun aClientReplacedForTheSameWorkspaceKeepsTheInboxOnScreen() = runBlocking {
        withInbox()
        val shown = com.kirora.androidsdk.ui.InAppInboxUi.view
        waitUntilOnMain(message = "drawn") { shown.value.state.messages.size == 2 }
        val next = client()
        waitUntilOnMain(message = "held again") { next.getInboxMessages().size == 2 }
        delay(100)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(2, shown.value.state.messages.size)
    }

    @Test
    fun anInboxListenerRemovedBeforeItsFirstCallHearsNothing() = runBlocking {
        val kirora = withInbox()
        val heard = CopyOnWriteArrayList<com.kirora.androidsdk.model.KiroraInboxState>()
        val listener: (com.kirora.androidsdk.model.KiroraInboxState) -> Unit = { heard.add(it) }
        // Off the main thread, as nothing on it can run before the removal then.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kirora.addInboxListener(listener)
            kirora.removeInboxListener(listener)
        }
        delay(100)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(heard.isEmpty())
    }

    @Test
    fun inboxCallbacksComeOnTheMainThread() = runBlocking {
        val kirora = withInbox()
        val threads = CopyOnWriteArrayList<android.os.Looper?>()
        kirora.markInboxMessageReadAsync(UNREAD, true) { threads.add(android.os.Looper.myLooper()) }
        kirora.showMessageAsync("44444444-4444-4444-8444-444444444444") { threads.add(android.os.Looper.myLooper()) }
        waitUntilOnMain(message = "answered") { threads.size == 2 }
        assertTrue(threads.all { it === android.os.Looper.getMainLooper() })
    }

    @Test
    fun aBuildThatAcceptsOtherMessagesAsksForThemAllAgain() = runBlocking {
        val first = client()
        first.identify(jwt("user-a"))
        foreground()
        stream(1).apply { connected(); send("ready", """{"stateVersion":7}""") }
        versionSaved(first)
        first.destroy()
        val state = context.dataDir.walk().first { it.name == "state.json" && it.readText().contains("\"build\"") }
        state.writeText(state.readText().replace(Regex("\"build\":\"[^\"]*\""), "\"build\":\"0.1.0\""))

        client().identify(jwt("user-a"))
        stream(2)
        assertFalse(fake.inAppConnects[1].has("stateVersion"))
    }

    @Test
    fun theInboxListenerHearsEveryChangeOnTheMainThread() = runBlocking {
        val kirora = withInbox()
        val heard = CopyOnWriteArrayList<com.kirora.androidsdk.model.KiroraInboxState>()
        kirora.addInboxListener {
            assertEquals(android.os.Looper.getMainLooper(), android.os.Looper.myLooper())
            heard.add(it)
        }
        waitUntil(message = "told at once") { org.robolectric.shadows.ShadowLooper.idleMainLooper(); heard.isNotEmpty() }
        assertEquals(1, heard.last().unreadCount)
        fake.inboxUnreadCount = 0
        kirora.markInboxMessageRead(UNREAD, true)
        waitUntil(message = "told of the read") { org.robolectric.shadows.ShadowLooper.idleMainLooper(); heard.last().unreadCount == 0 }
        assertEquals(listOf("read $UNREAD true"), fake.inboxCalls)
        assertTrue(kirora.getInboxMessages().all { it.read })
    }

    @Test
    fun theFirstReadCountsAsTheMessagesDisplay() = runBlocking {
        val kirora = withInbox()
        kirora.markInboxMessageRead(UNREAD, true)
        waitUntil(message = "displayed") { fake.sentInAppReports.any { it.get("type").asString == "displayed" } }
        val displayed = fake.sentInAppReports.single { it.get("type").asString == "displayed" }
        assertEquals(UNREAD, displayed.get("deliveryId")?.asString ?: displayed.get("messageId").asString)
        assertFalse("an inbox entry is never one display (correction 18)", displayed.has("displayId"))
        // Marking it unread and read again counts nothing more.
        kirora.markInboxMessageRead(UNREAD, false)
        kirora.markInboxMessageRead(UNREAD, true)
        delay(300)
        assertEquals(1, fake.sentInAppReports.count { it.get("type").asString == "displayed" })
    }

    @Test
    fun changesMadeDuringASignInKeepTheirOrder() = runBlocking {
        val gates = List(5) { CompletableDeferred<String?>() }
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val kirora = withInbox(client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false,
            fetchUserToken = { gates[asked.getAndIncrement()].await() })))
        // The same user again, whose inbox is there. A few times, as calls that all go on together may keep their order by luck.
        for ((round, gate) in gates.withIndex()) {
            fake.inboxCalls.clear()
            val signIn = launch(Dispatchers.Default) { kirora.identify() }
            waitUntil(message = "signing in") { asked.get() == round + 1 }
            val answered = java.util.concurrent.atomic.AtomicInteger()
            for (step in 1..6) kirora.markInboxMessageReadAsync(UNREAD, step % 2 == 1) { answered.incrementAndGet() }
            kirora.deleteInboxMessageAsync("gone") { answered.incrementAndGet() }
            assertTrue("they wait for it", fake.inboxCalls.isEmpty())
            gate.complete(jwt("user-a", nonce = "$round"))
            waitUntilOnMain(message = "answered") { answered.get() == 7 }
            assertEquals((1..6).map { "read $UNREAD ${it % 2 == 1}" } + "delete gone", fake.inboxCalls.toList())
            signIn.join()
        }
    }

    @Test
    fun deletingAndOpeningTakeTheirTurnAndAFailureDoesntStopTheNext() = runBlocking {
        val kirora = withInbox()
        fake.inboxResponder = { call ->
            if (fake.inboxCalls.size == 1) Thread.sleep(200)
            if (call.startsWith("delete")) FakeKiroraApiService.error<Any>(503) else null
        }
        val answered = java.util.concurrent.atomic.AtomicInteger()
        kirora.openInboxMessage(UNREAD)
        kirora.markInboxMessageReadAsync(UNREAD, false) { answered.incrementAndGet() }
        kirora.deleteInboxMessageAsync(READ) { answered.incrementAndGet() }
        kirora.markInboxMessageReadAsync(UNREAD, true) { answered.incrementAndGet() }
        waitUntilOnMain(message = "answered") { answered.get() == 3 }
        assertEquals(listOf("read $UNREAD true", "read $UNREAD false", "delete $READ", "read $UNREAD true"), fake.inboxCalls.toList())
        assertEquals("the refused delete is undone", 2, kirora.getInboxMessages().size)
    }

    @Test
    fun signingOutLetsInboxChangesMadeBeforeItBeSentAsThatUser() = runBlocking {
        val kirora = withInbox()
        val auths = java.util.Collections.synchronizedList(mutableListOf<String?>())
        fake.inboxAuths = auths
        fake.inboxResponder = { Thread.sleep(150); null }
        kirora.openInboxMessage(UNREAD)
        kirora.deleteInboxMessageAsync(READ)
        kirora.markAllInboxMessagesReadAsync()
        kirora.logout()
        assertEquals(listOf("read $UNREAD true", "delete $READ", "read-all"), fake.inboxCalls.toList())
        assertEquals(setOf("Bearer ${jwt("user-a")}"), auths.toSet())
        assertTrue(kirora.getInboxMessages().isEmpty())
    }

    /** Side by side, a slow first request would arrive last and win. */
    @Test
    fun quickReadChangesReachKiroraOneAtATimeInTheirOrder() = runBlocking {
        val kirora = withInbox()
        val finished = CopyOnWriteArrayList<String>()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        fake.inboxResponder = { call ->
            // The earlier the call, the slower Kirora answers it.
            Thread.sleep(maxOf(0L, 200L - 50L * calls.getAndIncrement()))
            finished.add(call)
            null
        }
        val answered = java.util.concurrent.atomic.AtomicInteger()
        for (read in listOf(true, false, true)) kirora.markInboxMessageReadAsync(UNREAD, read) { answered.incrementAndGet() }
        kirora.markAllInboxMessagesReadAsync { answered.incrementAndGet() }
        kirora.markInboxMessageReadAsync(UNREAD, false) { answered.incrementAndGet() }
        waitUntil(message = "here at once") { !kirora.getInboxMessages().single { it.messageId == UNREAD }.read && finished.size < 5 }
        waitUntilOnMain(message = "answered") { answered.get() == 5 }
        assertEquals(listOf("read $UNREAD true", "read $UNREAD false", "read $UNREAD true", "read-all", "read $UNREAD false"), finished.toList())
        assertFalse(kirora.getInboxMessages().single { it.messageId == UNREAD }.read)
    }

    @Test
    fun aReadThatFailsIsUndone() = runBlocking {
        val kirora = withInbox()
        fake.inboxResponder = { FakeKiroraApiService.error<Any>(503) }
        val error = runCatching { kirora.markInboxMessageRead(UNREAD, true) }.exceptionOrNull()
        assertTrue("was $error", error is com.kirora.androidsdk.model.KiroraError)
        assertFalse(kirora.getInboxMessages().single { it.messageId == UNREAD }.read)
        assertEquals(1, kirora.inApp!!.inbox.state.unreadCount)
    }

    @Test
    fun readingEverythingClearsTheCount() = runBlocking {
        val kirora = withInbox()
        kirora.markAllInboxMessagesRead()
        assertEquals(listOf("read-all"), fake.inboxCalls)
        assertEquals(0, kirora.inApp!!.inbox.state.unreadCount)
        assertTrue(kirora.getInboxMessages().all { it.read })
    }

    @Test
    fun deletingAMessageKiroraNoLongerHasLeavesItGone() = runBlocking {
        val kirora = withInbox()
        fake.inboxResponder = { call -> if (call.startsWith("delete")) FakeKiroraApiService.error<Any>(404) else null }
        kirora.deleteInboxMessage(READ)
        assertEquals(listOf(UNREAD), kirora.getInboxMessages().map { it.messageId })
    }

    @Test
    fun aRefusedDeletePutsTheMessageBack() = runBlocking {
        val kirora = withInbox()
        fake.inboxResponder = { call -> if (call.startsWith("delete")) FakeKiroraApiService.error<Any>(403) else null }
        val error = runCatching { kirora.deleteInboxMessage(READ) }.exceptionOrNull()
        assertTrue("was $error", error is com.kirora.androidsdk.model.KiroraError)
        assertEquals(listOf(UNREAD, READ), kirora.getInboxMessages().map { it.messageId })
        fake.inboxResponder = null
        kirora.deleteInboxMessage(READ)
        assertEquals(listOf(UNREAD), kirora.getInboxMessages().map { it.messageId })
    }

    @Test
    fun openingAMessageReportsTheClickAndReadsIt() = runBlocking {
        val kirora = withInbox()
        kirora.openInboxMessage(UNREAD)
        waitUntil(message = "clicked") { fake.sentInAppReports.any { it.get("type").asString == "clicked" } }
        val clicked = fake.sentInAppReports.single { it.get("type").asString == "clicked" }
        assertFalse("the entry itself, not a button", clicked.has("componentId"))
        assertFalse(clicked.has("displayId"))
        waitUntil(message = "read") { kirora.getInboxMessages().single { it.messageId == UNREAD }.read }
    }

    @Test
    fun signingOutEmptiesTheInbox() = runBlocking {
        val kirora = withInbox()
        kirora.logout()
        waitUntil(message = "emptied") { kirora.getInboxMessages().isEmpty() }
        val error = runCatching { kirora.markAllInboxMessagesRead() }.exceptionOrNull()
        assertTrue("was $error", error is com.kirora.androidsdk.model.KiroraError)
    }

    private fun inboxEvent(
        messageId: String,
        read: Boolean,
        actionUrl: String? = null,
        expiresAt: String = "2099-01-01T00:00:00.000Z",
        dispatchId: String = "88888888-8888-4888-8888-888888888888"
    ) = """
        {"delivery":{"format":"1.0","messageId":"$messageId","dispatchId":"$dispatchId","revision":1,
        "priority":0,"expiresAt":"$expiresAt","language":"en","direction":"ltr",
        "display":{"mode":"inbox","title":"Hello","sentAt":"2026-12-20T09:00:00.000Z"${actionUrl?.let { ",\"actionUrl\":\"$it\"" } ?: ""}}},"read":$read,"deletable":true}
    """.trimIndent().replace("\n", "")

    // ---- Confirm -------------------------------------------------------------------------------

    /** Draws nothing, and says when it was asked to. */
    private class FakePresenter(val ready: Boolean = true) : InAppPresenter {
        val drawn = CopyOnWriteArrayList<InAppDelivery>()
        val gone = CompletableDeferred<InAppPresenter.Shown>()
        /** Whether the screen still suits the message when Confirm answers. */
        @Volatile var fits = ready
        @Volatile var visitsEnded = 0
        override fun visitEnded() {
            visitsEnded++
        }
        override fun readyIn(delivery: InAppDelivery, askedByCustomer: Boolean): Long? = if (ready) 0L else null
        override fun fitsNow(delivery: InAppDelivery, askedByCustomer: Boolean) = fits || askedByCustomer
        @Volatile var placed = false
        override fun placed(delivery: InAppDelivery) = placed
        val takenDown = CopyOnWriteArrayList<String>()
        override suspend fun show(delivery: InAppDelivery, session: InAppSession): InAppPresenter.Shown {
            drawn.add(delivery)
            return gone.await()
        }
        override fun takeDown(messageId: String) {
            takenDown.add(messageId)
            gone.complete(InAppPresenter.Shown(closed = true))
        }
    }

    /** A corner banner: a delivery Android can't draw (format 5.2). */
    private fun cornerBanner() = deliveryJson(mode = "banner") { getAsJsonObject("display").addProperty("position", "topEnd") }

    @Test
    fun nothingIsConfirmedUntilSomethingCanDrawIt() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(deliveryJson())
        delay(300)
        assertTrue(fake.inAppConfirms.isEmpty())
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        val (messageId, body) = fake.inAppConfirms.single()
        assertEquals("11111111-1111-4111-8111-111111111111", messageId)
        assertEquals(1L, body.get("revision").asLong)
        assertEquals("33333333-3333-4333-8333-333333333333", body.get("streamId").asString)
    }

    @Test
    fun aMessageShownOnDemandTwiceIsDrawnOnce() = runBlocking {
        // Asked again (a second tap, or a retry after a lost answer), Kirora answers with the same message.
        fake.showResponder = { FakeKiroraApiService.confirmAnswer("show", delivery = deliveryJson()) }
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).connected()
        delay(200)
        kirora.showMessage("44444444-4444-4444-8444-444444444444")
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        kirora.showMessage("44444444-4444-4444-8444-444444444444")
        delay(300)
        assertEquals("already on screen: not drawn again", 1, presenter.drawn.size)
    }

    @Test
    fun theFirstSignInAfterALaunchKeepsTheSavedVisit() = runBlocking {
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).connected()
        assertEquals("nobody was replaced: the visit restored at launch stays", 0, presenter.visitsEnded)
        kirora.identify(jwt("user-b"))
        waitUntil(message = "visit ended") { presenter.visitsEnded == 1 }
    }

    @Test
    fun anInboxMessageArrivingLiveLeavesWhenItExpires() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        val stream = stream(1)
        stream.connected()
        stream.send("ready", """{"stateVersion":7}""")
        // Kirora's clock reads 10:00:00 (from connected): this one expires a second later, live.
        stream.send("inbox", inboxEvent(UNREAD, read = false, expiresAt = "2026-12-20T10:00:01.000Z"))
        // What the app shows (the inbox screen, the unread badge) is told when it goes.
        waitUntil(message = "shown") { kirora.inApp!!.inbox.state.messages.size == 1 }
        waitUntil(message = "gone", timeoutMs = 5_000) { kirora.inApp!!.inbox.state.messages.isEmpty() }
    }

    @Test
    fun aWaitingMessageAskedForGoesAhead() = runBlocking {
        val kirora = client()
        val presenter = FakePresenter()
        // On a screen it doesn't suit: it waits.
        presenter.fits = false
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        val stream = stream(1)
        stream.connected()
        stream.delivery(deliveryJson())
        delay(400)
        assertEquals(0, presenter.drawn.size)
        // Asked for: the same revision goes ahead of the screen rules.
        fake.showResponder = { FakeKiroraApiService.confirmAnswer("show", delivery = deliveryJson()) }
        kirora.showMessage("44444444-4444-4444-8444-444444444444")
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
    }

    @Test
    fun messagesAskedForGoFirstTheLatestBeforeTheOthers() = runBlocking {
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        val stream = stream(1)
        stream.connected()
        fun message(n: Int, priority: Int) = deliveryJson {
            addProperty("messageId", "11111111-1111-4111-8111-11111111111$n")
            addProperty("priority", priority)
        }
        stream.delivery(message(1, 0))
        waitUntil(message = "the first is up") { presenter.drawn.size == 1 }
        stream.delivery(message(2, 0))
        // Asked for while another is up: the later one has the worse priority.
        for ((n, priority) in listOf(3 to 1, 4 to 9)) {
            fake.showResponder = { FakeKiroraApiService.confirmAnswer("show", delivery = message(n, priority)) }
            kirora.showMessage("44444444-4444-4444-8444-444444444444")
        }
        waitUntil(message = "held") { kirora.session.heldForTesting().size == 4 }
        presenter.gone.complete(InAppPresenter.Shown(closed = true))
        waitUntil(message = "all drawn") { presenter.drawn.size == 4 }
        assertEquals(listOf("1", "4", "3", "2"), presenter.drawn.map { it.messageId.takeLast(1) })
    }

    @Test
    fun aMessageAskedForBeforeTheStreamConnectsIsAskedForOnceItDoes() = runBlocking {
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        val asked = java.util.concurrent.atomic.AtomicInteger()
        fake.showResponder = {
            asked.incrementAndGet()
            FakeKiroraApiService.confirmAnswer("show", delivery = deliveryJson())
        }
        kirora.identify(jwt("user-a"))
        foreground()
        // Just signed in: the stream is still connecting.
        kirora.showMessageAsync("44444444-4444-4444-8444-444444444444")
        delay(200)
        assertEquals(0, asked.get())
        stream(1).connected()
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        assertEquals(1, asked.get())
    }

    @Test
    fun aMessageAskedForAfterAnotherSignInIsAskedForAsThatUserOnItsStream() = runBlocking {
        val kirora = client()
        kirora.inApp!!.presenter = FakePresenter()
        kirora.identify(jwt("u1"))
        foreground()
        stream(1).connected(streamId = "11111111-1111-4111-8111-111111111111")
        val tokenB = jwt("u2")
        kirora.identify(tokenB)
        kirora.showMessageAsync("44444444-4444-4444-8444-444444444444")
        stream(2).connected(streamId = "22222222-2222-4222-8222-222222222222")
        waitUntil(message = "asked") { fake.showRequests.isNotEmpty() }
        delay(200)
        val (body, authorization) = fake.showRequests.single()
        assertEquals("Bearer $tokenB", authorization)
        assertEquals("22222222-2222-4222-8222-222222222222", body.get("streamId").asString)
    }

    @Test
    fun aWaitEndsWhenAnotherUserSignsInAskingNothing() = runBlocking {
        val kirora = client()
        kirora.inApp!!.presenter = FakePresenter()
        kirora.identify(jwt("u1"))
        // In the background: no stream connects.
        val waiting = async(kotlinx.coroutines.Dispatchers.Default) { kirora.showMessage("44444444-4444-4444-8444-444444444444") }
        delay(200)
        kirora.identify(jwt("u2"))
        // Over at once, without waiting out the 10 seconds, and without an error.
        withTimeout(2_000) { waiting.await() }
        foreground()
        stream(1).connected()
        delay(200)
        assertTrue(fake.showRequests.isEmpty())
    }

    @Test
    fun theSameUserSigningInAgainKeepsAMessageAskedForWaiting() = runBlocking {
        val kirora = client()
        kirora.inApp!!.presenter = FakePresenter()
        kirora.identify(jwt("u1"))
        kirora.showMessageAsync("44444444-4444-4444-8444-444444444444")
        delay(200)
        kirora.logout()
        kirora.identify(jwt("u1"))
        foreground()
        stream(1).connected(streamId = "11111111-1111-4111-8111-111111111111")
        waitUntil(message = "asked") { fake.showRequests.isNotEmpty() }
        assertEquals("11111111-1111-4111-8111-111111111111", fake.showRequests.single().first.get("streamId").asString)
    }

    @Test
    fun withNobodySignedInAMessageAskedForIsForWhoeverSignsInNext() = runBlocking {
        val kirora = client()
        kirora.inApp!!.presenter = FakePresenter()
        foreground()
        kirora.showMessageAsync("44444444-4444-4444-8444-444444444444")
        delay(200)
        val token = jwt("u1")
        kirora.identify(token)
        stream(1).connected(streamId = "11111111-1111-4111-8111-111111111111")
        waitUntil(message = "asked") { fake.showRequests.isNotEmpty() }
        delay(200)
        val (body, authorization) = fake.showRequests.single()
        assertEquals("Bearer $token", authorization)
        assertEquals("11111111-1111-4111-8111-111111111111", body.get("streamId").asString)
    }

    @Test
    fun afterASignOutAMessageAskedForIsForWhoeverSignsInNext() = runBlocking {
        val kirora = client()
        kirora.inApp!!.presenter = FakePresenter()
        kirora.identify(jwt("u1"))
        foreground()
        stream(1).connected(streamId = "11111111-1111-4111-8111-111111111111")
        kirora.logout()
        kirora.showMessageAsync("44444444-4444-4444-8444-444444444444")
        delay(200)
        assertTrue("not as the user signed out", fake.showRequests.isEmpty())
        val token = jwt("u2")
        kirora.identify(token)
        stream(2).connected(streamId = "22222222-2222-4222-8222-222222222222")
        waitUntil(message = "asked") { fake.showRequests.isNotEmpty() }
        assertEquals("Bearer $token", fake.showRequests.single().second)
    }

    // ---- Older pages of the inbox ----------------------------------------------------------------

    private fun inboxEntry(messageId: String, read: Boolean = false): JsonObject =
        com.google.gson.JsonParser.parseString(inboxEvent(messageId, read)).asJsonObject

    private fun page(next: String?, vararg entries: JsonObject) = retrofit2.Response.success<com.google.gson.JsonElement>(
        com.google.gson.JsonParser.parseString(
            """{"data":[${entries.joinToString(",")}],"meta":{"pagination":{"limit":100,"nextCursor":${next?.let { "\"$it\"" }}}}}"""
        )
    )

    private fun FakeStream.inbox(cursor: String?, unread: Int, vararg ids: String) {
        send("connected", """{"streamId":"33333333-3333-4333-8333-333333333333","serverTime":"2026-12-20T10:00:00.000Z","unchanged":false,"inbox":{"settings":{}},"unreadCount":$unread,"inboxNextCursor":${cursor?.let { "\"$it\"" }}}""")
        ids.forEach { send("inbox", inboxEvent(it, read = false)) }
        send("ready", """{"stateVersion":"v1"}""")
    }

    @Test
    fun olderPagesJoinTheInboxAndTheCountStaysKiroras() = runBlocking {
        val first = "10000000-0000-4000-8000-000000000001"
        val second = "10000000-0000-4000-8000-000000000002"
        val third = "10000000-0000-4000-8000-000000000003"
        fake.inboxPageResponder = { cursor -> if (cursor == "c1") page("c2", inboxEntry(first), inboxEntry(second)) else page(null, inboxEntry(third)) }
        val kirora = client()
        val inbox = kirora.inApp!!
        kirora.identify(jwt("u1"))
        foreground()
        stream(1).inbox("c1", 150, first)
        waitUntil(message = "held") { inbox.inbox.state.messages.size == 1 }
        assertTrue(inbox.inbox.state.hasMore)

        kirora.fetchNextInboxPage()
        waitUntil(message = "second page") { inbox.inbox.state.messages.size == 2 }
        assertTrue(inbox.inbox.state.hasMore)
        kirora.fetchNextInboxPage()
        waitUntil(message = "last page") { !inbox.inbox.state.hasMore }
        assertEquals(setOf(first, second, third), inbox.inbox.state.messages.map { it.messageId }.toSet())
        assertEquals("the count is for the whole inbox", 150, inbox.inbox.state.unreadCount)
        kirora.fetchNextInboxPage()
        assertEquals("none asked for past the end", listOf("page c1 100", "page c2 100"), fake.inboxCalls.filter { it.startsWith("page") })
    }

    @Test
    fun aPageThatFailsThrowsAndCanBeAskedForAgain() = runBlocking {
        val older = "10000000-0000-4000-8000-000000000002"
        fake.inboxPageResponder = { throw java.io.IOException("offline") }
        val kirora = client()
        val inbox = kirora.inApp!!
        kirora.identify(jwt("u1"))
        foreground()
        stream(1).inbox("c1", 2, "10000000-0000-4000-8000-000000000001")
        waitUntil(message = "held") { inbox.inbox.state.hasMore }
        val error = runCatching { kirora.fetchNextInboxPage() }.exceptionOrNull()
        assertTrue("$error", error is com.kirora.androidsdk.model.KiroraError)
        assertTrue(inbox.inbox.state.hasMore)
        fake.inboxPageResponder = { page(null, inboxEntry(older)) }
        kirora.fetchNextInboxPage()
        waitUntil(message = "loaded") { inbox.inbox.state.messages.size == 2 }
    }

    @Test
    fun twoListsAtTheirEndLoadOnePage() = runBlocking {
        val answer = java.util.concurrent.CountDownLatch(1)
        fake.inboxPageResponder = { cursor -> answer.await(); page("$cursor+", inboxEntry("10000000-0000-4000-8000-000000000002")) }
        val kirora = client()
        kirora.identify(jwt("u1"))
        foreground()
        stream(1).inbox("c1", 2, "10000000-0000-4000-8000-000000000001")
        waitUntil(message = "held") { kirora.inApp!!.inbox.state.hasMore }
        val done = java.util.concurrent.atomic.AtomicInteger()
        repeat(2) { kirora.fetchNextInboxPageAsync { done.incrementAndGet() } }
        waitUntil(message = "asked") { fake.inboxCalls.size == 1 }
        delay(200)
        answer.countDown()
        waitUntilOnMain(message = "both done") { done.get() == 2 }
        assertEquals(listOf("page c1 100"), fake.inboxCalls.toList())
    }

    /** An inbox holding one unread entry, with a page of three older ones being fetched and not yet answered. */
    private fun InAppInbox.loadingPage(unread: Int): InAppInbox.Page {
        connected(com.google.gson.JsonParser.parseString("""{"unreadCount":$unread,"inboxNextCursor":"c1"}""").asJsonObject)
        receive(inboxEntry(id(1)))
        ready()
        return startPage()!!
    }

    private fun id(n: Int) = "10000000-0000-4000-8000-00000000000$n"

    private fun items(vararg entries: JsonObject) = com.google.gson.JsonArray().apply { entries.forEach(::add) }

    private fun json(text: String) = com.google.gson.JsonParser.parseString(text).asJsonObject

    @Test
    fun aRefusedReadAllPutsTheWholeCountBack() = runBlocking {
        fake.inboxResponder = { throw java.io.IOException("offline") }
        val kirora = client()
        val inbox = kirora.inApp!!
        kirora.identify(jwt("u1"))
        foreground()
        stream(1).inbox("c1", 5, id(1))
        waitUntil(message = "held") { inbox.inbox.state.messages.size == 1 }
        assertTrue(runCatching { kirora.markAllInboxMessagesRead() }.isFailure)
        waitUntil(message = "all 5 again, with 1 held") { inbox.inbox.state.unreadCount == 5 }
        assertFalse(inbox.inbox.state.messages.single().read)
    }

    @Test
    fun whatChangesAsAPageLoadsWinsOverItsCopies() {
        val inbox = InAppInbox({ null }, {})
        val page = inbox.loadingPage(4)
        inbox.state(json("""{"messageIds":["${id(2)}"],"read":true,"deleted":false,"unreadCount":3}"""))
        inbox.state(json("""{"messageIds":["${id(3)}"],"deleted":true,"unreadCount":2}"""))
        inbox.addPage(page, items(inboxEntry(id(2)), inboxEntry(id(3)), inboxEntry(id(4))), null)
        assertEquals(setOf(id(1), id(2), id(4)), inbox.list().map { it.messageId }.toSet())
        assertTrue(inbox.entry(id(2))!!.read)
        assertFalse(inbox.entry(id(4))!!.read)
        assertEquals(2, inbox.unreadCount)
    }

    @Test
    fun aRefusedDeleteComesBackAsAnotherDeviceLeftIt() {
        val inbox = InAppInbox({ null }, {})
        inbox.loadingPage(5)
        val mine = inbox.remove(id(1))
        assertEquals(4, inbox.unreadCount)
        inbox.state(json("""{"messageIds":["${id(1)}"],"read":true,"deleted":false,"unreadCount":4}"""))
        inbox.putBack(id(1), mine)
        assertTrue(inbox.entry(id(1))!!.read)
        assertEquals("Kirora's", 4, inbox.unreadCount)

        val again = inbox.remove(id(1))
        inbox.state(json("""{"messageIds":["${id(1)}"],"deleted":true,"unreadCount":4}"""))
        inbox.putBack(id(1), again)
        assertTrue("deleted elsewhere", inbox.list().isEmpty())
    }

    @Test
    fun aReadAndADeleteBothRefusedLeaveItUnread() {
        for (deleteFirst in listOf(true, false)) for (all in listOf(true, false)) {
            val inbox = InAppInbox({ null }, {})
            inbox.loadingPage(5)
            val undoRead: () -> Unit = if (all) {
                val change = inbox.setAllRead();
                { inbox.undoAllRead(change) }
            } else {
                val change = inbox.setRead(id(1), true)!!;
                { inbox.readFailed(change) }
            }
            val mine = inbox.remove(id(1))
            val case = "delete refused first: $deleteFirst, all read: $all"
            if (deleteFirst) inbox.putBack(id(1), mine)
            undoRead()
            if (!deleteFirst) {
                assertEquals("$case, still being deleted", 4, inbox.unreadCount)
                inbox.putBack(id(1), mine)
            }
            assertFalse(case, inbox.entry(id(1))!!.read)
            assertEquals(case, 5, inbox.unreadCount)
        }
    }

    @Test
    fun changesToOneMessageThatAllFailLeaveItAsItWas() {
        // Every order of failing, for read, unread, "read all" and unread again.
        fun orders(left: List<Int>): List<List<Int>> = if (left.isEmpty()) listOf(emptyList()) else left.flatMap { n -> orders(left - n).map { listOf(n) + it } }
        for (order in orders(listOf(0, 1, 2, 3))) {
            val inbox = InAppInbox({ null }, {})
            inbox.loadingPage(5)
            val read = inbox.setRead(id(1), true)!!
            val unread = inbox.setRead(id(1), false)!!
            val all = inbox.setAllRead()
            val again = inbox.setRead(id(1), false)!!
            assertEquals(1, inbox.unreadCount)
            val fail = listOf<() -> Unit>({ inbox.readFailed(read) }, { inbox.readFailed(unread) }, { inbox.undoAllRead(all) }, { inbox.readFailed(again) })
            order.forEach { fail[it]() }
            assertFalse("$order", inbox.entry(id(1))!!.read)
            assertEquals("$order", 5, inbox.unreadCount)
        }
    }

    @Test
    fun aReadThatFailsAfterReadAllWorkedStaysRead() {
        val inbox = InAppInbox({ null }, {})
        inbox.loadingPage(5)
        val read = inbox.setRead(id(1), true)!!
        val all = inbox.setAllRead()
        inbox.allReadDone(all, 0)
        inbox.readFailed(read)
        assertTrue(inbox.entry(id(1))!!.read)
        assertEquals(0, inbox.unreadCount)
    }

    @Test
    fun readAllCoversAMessageBeingDeleted() {
        for (allWorks in listOf(true, false)) for (deleteFailsFirst in listOf(true, false)) {
            val case = "read all works: $allWorks, delete fails first: $deleteFailsFirst"
            val inbox = InAppInbox({ null }, {})
            inbox.loadingPage(5)
            val mine = inbox.remove(id(1))
            val all = inbox.setAllRead()
            if (deleteFailsFirst) inbox.putBack(id(1), mine)
            if (allWorks) inbox.allReadDone(all, 0) else { inbox.undoAllRead(all) }
            if (!deleteFailsFirst) inbox.putBack(id(1), mine)
            assertEquals(case, allWorks, inbox.entry(id(1))!!.read)
            assertEquals(case, if (allWorks) 0 else 5, inbox.unreadCount)
        }
    }

    @Test
    fun aChangeKiroraHasntAnsweredIsNeverSavedAsKirorasOwn() = runBlocking {
        val kirora = withInbox()
        suspend fun saved(version: Boolean) = waitUntil(message = "saved, with the version: $version") {
            context.dataDir.walk().firstOrNull { it.name == "state.json" }?.readText()?.let { "\"stateVersion\":2" in it == version && (version || READ !in it) } == true
        }
        saved(version = true)
        val answer = java.util.concurrent.CountDownLatch(1)
        fake.inboxResponder = { answer.await(10, TimeUnit.SECONDS); null }
        val deleting = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async { kirora.deleteInboxMessage(READ) }
        // Ended now, the next start gets the whole inbox again.
        saved(version = false)
        answer.countDown()
        deleting.await()
        saved(version = true)
    }

    @Test
    fun aMessageBeingDeletedStaysOutOfAPageAndAFullConnect() {
        val inbox = InAppInbox({ null }, {})
        inbox.loadingPage(5)
        val mine = inbox.remove(id(1))
        inbox.addPage(inbox.startPage()!!, items(inboxEntry(id(1)), inboxEntry(id(2))), "c2")
        assertEquals(listOf(id(2)), inbox.list().map { it.messageId })
        inbox.loadingPage(5)
        assertTrue("the Connect's copy", inbox.list().isEmpty())
        inbox.putBack(id(1), mine)
        assertEquals(listOf(id(1)), inbox.list().map { it.messageId })
        assertEquals("Kirora's", 5, inbox.unreadCount)
        val page = inbox.startPage()!!
        inbox.deleted(id(1), inbox.remove(id(1)))
        inbox.addPage(page, items(inboxEntry(id(1))), null)
        assertTrue("deleted", inbox.list().isEmpty())
    }

    @Test
    fun aRecallClosesOnScreenCopiesOnlyAndNeverChangesTheInbox() = runBlocking {
        val kirora = withInbox()
        val entry = json(inboxEvent(UNREAD, read = false)).getAsJsonObject("delivery")
        stream(1).send("recall", """{"dispatchId":"${entry.get("dispatchId").asString}"}""")
        // Handled in order, so the recall has been once this has.
        stream(1).send("inboxState", """{"messageIds":["$READ"],"read":false,"deleted":false,"unreadCount":2}""")
        waitUntil(message = "the event after it") { kirora.getInboxMessages().none { it.read } }
        assertEquals(setOf(UNREAD, READ), kirora.getInboxMessages().map { it.messageId }.toSet())
        assertEquals(2, kirora.inApp!!.inbox.state.unreadCount)
    }

    @Test
    fun theCountAfterADeleteOrAnExpiryIsKirorasAndNeverTakenOffTwice() {
        var now = 0L
        val inbox = InAppInbox({ now }, {})
        inbox.loadingPage(5)
        // One held and one not, recalled together: Kirora sends them as deleted, with the count.
        inbox.state(json("""{"messageIds":["${id(1)}","${id(2)}"],"deleted":true,"read":true,"unreadCount":3}"""))
        assertEquals(3, inbox.unreadCount)
        assertTrue(inbox.list().isEmpty())
        // One not held expires: only the count changes.
        inbox.state(json("""{"messageIds":["${id(3)}"],"deleted":true,"read":true,"unreadCount":2}"""))
        assertEquals(2, inbox.unreadCount)
        // One held expires here first, then Kirora says so.
        inbox.receive(json(inboxEvent(id(4), read = false, expiresAt = "2030-01-01T00:00:00.000Z", dispatchId = "99999999-9999-4999-8999-999999999999")))
        assertEquals(3, inbox.unreadCount)
        now = java.time.Instant.parse("2030-01-02T00:00:00Z").toEpochMilli()
        inbox.expire()
        assertEquals(2, inbox.unreadCount)
        inbox.state(json("""{"messageIds":["${id(4)}"],"deleted":true,"read":true,"unreadCount":2}"""))
        assertEquals(2, inbox.unreadCount)
    }

    @Test
    fun onlyTheLatestChangesAnswerSetsTheCount() {
        val inbox = InAppInbox({ null }, {})
        inbox.loadingPage(5)
        val read = inbox.setRead(id(1), true)!!
        val unread = inbox.setRead(id(1), false)!!
        // Out of order: the first change's answer comes last.
        inbox.readDone(unread, 5)
        inbox.readDone(read, 4)
        assertEquals(5, inbox.unreadCount)

        // In order, but the second then fails: its undo starts from a count that includes it.
        val again = inbox.setRead(id(1), true)!!
        val back = inbox.setRead(id(1), false)!!
        inbox.readDone(again, 4)
        inbox.readFailed(back)
        assertTrue(inbox.entry(id(1))!!.read)
        assertEquals(4, inbox.unreadCount)
    }

    @Test
    fun anAnswerSetsNoCountWhileAnotherChangeIsUnanswered() {
        fun two(): InAppInbox = InAppInbox({ null }, {}).apply {
            connected(json("""{"unreadCount":2}"""))
            receive(inboxEntry(id(1)))
            receive(inboxEntry(id(2)))
            ready()
        }
        // A answered, then B fails.
        two().run {
            val a = setRead(id(1), true)!!
            val b = setRead(id(2), true)!!
            readDone(a, 1)
            readFailed(b)
            assertEquals(1, unreadCount)
        }
        // B answered first, without A in it.
        two().run {
            val a = setRead(id(1), true)!!
            val b = setRead(id(2), true)!!
            readDone(b, 1)
            readDone(a, 0)
            assertEquals(0, unreadCount)
        }
        // B answered first, then A fails.
        two().run {
            val a = setRead(id(1), true)!!
            val b = setRead(id(2), true)!!
            readDone(b, 1)
            readFailed(a)
            assertEquals(1, unreadCount)
        }
    }

    @Test
    fun savedFilesThatCantBeReadGoWholeWhenConsentIsWithdrawnOrTheUserSignsOut() = runBlocking {
        val folder = java.io.File(context.applicationInfo.dataDir, "no_backup")
        fun file(name: String) = folder.walk().firstOrNull { it.name == name }
        for (signOut in listOf(true, false)) {
            val n = opened.size + 1
            val first = client()
            first.inApp!!.presenter = FakePresenter()
            first.identify(jwt("u1"))
            foreground()
            stream(n).apply { connected(); send("ready", """{"stateVersion":1}""") }
            waitUntil(message = "saved") { file("state.json") != null }
            delay(200)
            background()
            first.destroy()
            val state = file("state.json")!!
            unreadable(state)

            // After a relaunch, with nobody signed in here yet.
            val second = client()
            if (signOut) second.inApp!!.signedOut(com.kirora.androidsdk.identity.SignedInUser(jwt("u1"), "u1", 0L))
            else second.setTrackingConsent(false)
            waitUntil(message = "gone, signOut=$signOut") { !state.exists() }
            second.destroy()
            java.io.File(state.parentFile, "state.json.aside").delete()
        }
    }

    private val inAppFolder get() = InAppManager.directory(
        context, com.kirora.androidsdk.utils.KiroraNamespace.of(KiroraOptions(clientKey = "kirora_pk_test").apiUrl, "kirora_pk_test")
    )

    /** What in-app saved for u1 while it was on: tracking reports, answers, messages and closed ids. */
    private fun saveWhileOn(): java.io.File {
        inAppFolder.mkdirs()
        java.io.File(inAppFolder, "state.json").writeText("""{"subject":"u1"}""")
        java.io.File(inAppFolder, "closed.json").writeText("""{"subject":"u1"}""")
        fun report(reportId: Int, type: String, own: Boolean = false, reason: String = "") =
            """{"owner":"u1","own":$own,"report":{"reportId":"${id(reportId)}","type":"$type","reason":"$reason"}}"""
        return java.io.File(inAppFolder, "reports.json").apply {
            writeText("[" + listOf(report(1, "displayed"), report(2, "answered"), report(3, "clicked"), report(4, "clicked", own = true), report(5, "completed"),
                report(6, "dismissed", reason = "autoDismiss"), report(7, "dismissed", reason = "completed")).joinToString() + "]")
        }
    }

    private fun clientWithInAppOff() =
        client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, inApp = KiroraInAppOptions(enabled = false)))

    private fun savedReports(file: java.io.File) = Regex(""""reportId":"([^"]+)"""").findAll(file.readText()).map { it.groupValues[1] }.toList()

    @Test
    fun withInAppOffOnlyAnswersAreKeptAndTheyGoOnceItIsOnAgain() = runBlocking {
        val reports = saveWhileOn()
        val answers = listOf(id(2), id(4), id(5), id(7))
        val off = clientWithInAppOff()
        waitUntil(message = "only answers left") { savedReports(reports) == answers && inAppFolder.list()!!.toList() == listOf("reports.json") }
        // Withdrawing consent leaves them too, and nothing is sent while it's off.
        off.setTrackingConsent(false)
        off.identify(jwt("u1"))
        foreground()
        delay(300)
        assertEquals(answers, savedReports(reports))
        assertTrue(fake.inAppReports.isEmpty())
        off.destroy()

        client().identify(jwt("u1"))
        foreground()
        stream(1).connected()
        waitUntil(message = "sent") { fake.inAppReports.isNotEmpty() }
        assertEquals(answers, fake.inAppReports.flatMap { body -> body.getAsJsonArray("reports").map { it.asJsonObject.get("reportId").asString } })
    }

    @Test
    fun signingOutClearsEverythingSavedWithInAppOffOrNobodySignedIn() = runBlocking {
        for ((name, start) in listOf<Pair<String, suspend () -> com.kirora.androidsdk.Kirora>>(
            "off, nobody signed in" to { clientWithInAppOff() },
            "off, signed in" to { clientWithInAppOff().also { it.identify(jwt("u1")) } },
            "on, nobody signed in" to { client() }
        )) {
            saveWhileOn()
            val kirora = start()
            kirora.logout()
            waitUntil(message = "$name: cleared") { inAppFolder.list()!!.isEmpty() }
            kirora.destroy()
        }
    }

    @Test
    fun reportsThatCantBeReadWithInAppOffGoOnlyWhenConsentIsWithdrawn() = runBlocking {
        val reports = saveWhileOn()
        unreadable(reports)
        val off = clientWithInAppOff()
        waitUntil(message = "messages gone") { !java.io.File(inAppFolder, "state.json").exists() }
        delay(200)
        assertTrue("may hold answers", reports.exists())
        off.setTrackingConsent(false)
        waitUntil(message = "gone whole") { !reports.exists() }
    }

    @Test
    fun inboxCallsDuringASignInWaitForItAndActOnThatUsersInbox() = runBlocking {
        val token = kotlinx.coroutines.CompletableDeferred<String>()
        val auths = java.util.Collections.synchronizedList(ArrayList<String?>())
        val kirora = client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = { token.await() }))
        // u1 is signed in, and u2's sign-in is still fetching its token.
        kirora.identify(jwt("u1"))
        fake.inboxAuths = auths
        kirora.identifyAsync()
        val errors = java.util.Collections.synchronizedList(ArrayList<Any?>())
        kirora.markAllInboxMessagesReadAsync { errors.add(it) }
        kirora.deleteInboxMessageAsync(id(1)) { errors.add(it) }
        kirora.openInbox()
        delay(200)
        assertTrue("${fake.inboxCalls}", fake.inboxCalls.isEmpty())
        assertTrue("$errors", errors.isEmpty())
        token.complete(jwt("u2"))
        waitUntilOnMain(message = "done") { errors.size == 2 }
        assertEquals(listOf<Any?>(null, null), errors.toList())
        assertEquals(setOf<String?>("Bearer ${jwt("u2")}"), auths.toSet())
        assertEquals(2, auths.size)
    }

    @Test
    fun aSignOutEndsTheWaitOfInboxCallsDuringASignIn() = runBlocking {
        val kirora = client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = { kotlinx.coroutines.awaitCancellation() }))
        kirora.identifyAsync()
        val errors = java.util.Collections.synchronizedList(ArrayList<Any?>())
        kirora.markAllInboxMessagesReadAsync { errors.add(it) }
        delay(100)
        assertTrue(errors.isEmpty())
        kirora.logout()
        waitUntilOnMain(message = "refused") { errors.size == 1 }
        assertTrue("${errors[0]}", errors[0] is com.kirora.androidsdk.model.KiroraError)
        assertTrue(fake.inboxCalls.isEmpty())
    }

    @Test
    fun anInboxMessageInAnotherMajorFormatIsRefused() {
        fun entry(format: String) = InboxEntry.of(json(inboxEntry(id(1)).toString().replace("\"format\":\"1.0\"", "\"format\":\"$format\"")))
        assertNotNull(entry("1.0"))
        assertNotNull(entry("1.7"))
        for (format in listOf("2.0", "0.9", "10.0", "1", "1.x", "")) assertNull(format, entry(format))
    }

    @Test
    fun aFailedChangeNeverUndoesWhatAnotherDeviceSetSince() {
        val inbox = InAppInbox({ null }, {})
        inbox.loadingPage(5)
        val mine = inbox.setRead(id(1), true)!!
        inbox.state(json("""{"messageIds":["${id(1)}"],"read":true,"deleted":false,"unreadCount":4}"""))
        inbox.readFailed(mine)
        assertTrue(inbox.entry(id(1))!!.read)
        assertEquals(4, inbox.unreadCount)
    }

    @Test
    fun aStreamThatDropsAtOnceEachTimeIsTriedLessAndLessOften() = runBlocking {
        val slower = InAppDependencies.Timing(reconnectMs = 50L, maxRetryMs = 5_000L)
        val kirora = Kirora(
            context, KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false),
            KiroraEnvironment(pushBridge = bridge, apiService = fake, inAppTiming = slower)
        )
        kirora.awaitReady()
        kirora.identify(jwt("u1"))
        foreground()
        val started = System.nanoTime()
        for (n in 1..5) {
            val stream = stream(n)
            stream.connected()
            stream.end()
        }
        // 50 + 100 + 200 + 400 at least; starting over each time would take 300 at most.
        val took = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $took ms", took >= 750)
    }

    // ---- Saved files that can't be read at launch ------------------------------------------------

    /** Makes [file] unreadable, by putting a folder in its place; the result puts it back. */
    private fun unreadable(file: java.io.File): () -> Unit {
        val aside = java.io.File(file.parentFile, file.name + ".aside")
        assertTrue(file.renameTo(aside) && file.mkdir())
        return { assertTrue(file.delete() && aside.renameTo(file)) }
    }

    @Test
    fun aMessageClosedBeforeStaysClosedOnceItsFileCanBeRead() = runBlocking {
        val first = client()
        val before = FakePresenter()
        first.inApp!!.presenter = before
        val token = jwt("u1")
        first.identify(token)
        foreground()
        stream(1).apply { connected(); delivery(deliveryJson()) }
        waitUntil(message = "drawn") { before.drawn.size == 1 }
        before.gone.complete(InAppPresenter.Shown(closed = true))
        val folder = java.io.File(context.applicationInfo.dataDir, "no_backup")
        fun saved() = folder.walk().firstOrNull { it.name == "closed.json" }
        waitUntil(message = "saved") { saved() != null }
        delay(200)
        background()
        first.destroy()
        val putBack = unreadable(saved()!!)

        val second = client()
        val after = FakePresenter()
        second.inApp!!.presenter = after
        second.identify(token)
        delay(200)
        putBack()
        foreground()
        stream(2).apply { connected(); delivery(deliveryJson(revision = 2)) }
        delay(500)
        assertEquals("closed before", 0, after.drawn.size)
        assertTrue(saved()!!.readText().contains(deliveryJson().get("messageId").asString))
    }

    @Test
    fun reportsSavedBeforeAreKeptWhenTheirFileCantBeReadAtFirst() = runBlocking {
        val file = java.io.File(context.cacheDir, "reports-test.json").apply { deleteRecursively() }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        val identity = com.kirora.androidsdk.identity.Identity({ null }) { 0L }
        fun reports() = InAppReports(JsonFile(file), { null }, identity, scope, kotlinx.coroutines.Dispatchers.IO, { true }, { _, _ -> }, { 0L })
        fun saved(id: String) = """{"owner":"u1","report":{"reportId":"$id","type":"displayed"}}"""
        file.writeText("[${saved("r1")}]")
        val putBack = unreadable(file)
        val waiting = reports()
        assertTrue(waiting.waiting().isEmpty())
        putBack()
        assertEquals(listOf("r1"), waiting.waiting().map { it.get("reportId").asString })

        // Signed out while it can't be read: what it holds of theirs goes too.
        val hidden = unreadable(file)
        val other = reports()
        other.waiting()
        hidden()
        other.forget("u1")
        waitUntil(message = "forgotten") { !file.exists() }
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun aPageThatArrivesAfterAFullConnectIsLeftOut() {
        val inbox = InAppInbox({ null }, {})
        val page = inbox.loadingPage(2)
        // The same cursor again: it's still the old list's page.
        inbox.loadingPage(2)
        inbox.addPage(page, items(inboxEntry(id(2))), null)
        assertEquals(1, inbox.list().size)
        assertTrue(inbox.hasMore)
    }

    @Test
    fun aNewMessageBringsTheWholeInboxsCount() {
        val inbox = InAppInbox({ null }, {})
        inbox.loadingPage(5)
        fun new(n: Int, count: Int?) = inboxEntry(id(n)).apply { count?.let { addProperty("unreadCount", it) } }
        inbox.receive(new(3, 9))
        assertEquals("Kirora's", 9, inbox.unreadCount)
        inbox.receive(new(4, null))
        assertEquals("an older Kirora sends none", 10, inbox.unreadCount)
        // An old copy, already held: its count is still the latest.
        inbox.receive(new(4, 7))
        assertEquals(7, inbox.unreadCount)
        assertEquals(3, inbox.list().size)
    }

    @Test
    fun readAllCoversAPageStillLoadingAndItsUndoDoesToo() {
        val inbox = InAppInbox({ null }, {})
        val page = inbox.loadingPage(5)
        val all = inbox.setAllRead()
        inbox.addPage(page, items(inboxEntry(id(2))), "c2")
        assertTrue(inbox.entry(id(2))!!.read)
        assertEquals(0, inbox.unreadCount)
        inbox.undoAllRead(all)
        assertFalse(inbox.entry(id(1))!!.read)
        assertFalse(inbox.entry(id(2))!!.read)
        assertEquals(5, inbox.unreadCount)
        // Kirora's own count since then is left alone.
        val again = inbox.setAllRead()
        inbox.state(json("""{"messageIds":[],"unreadCount":3}"""))
        inbox.undoAllRead(again)
        assertEquals(3, inbox.unreadCount)
    }

    @Test
    fun aFullConnectReplacesTheOlderPages() = runBlocking {
        val newest = "10000000-0000-4000-8000-000000000001"
        fake.inboxPageResponder = { page(null, inboxEntry("10000000-0000-4000-8000-000000000002")) }
        val kirora = client()
        val inbox = kirora.inApp!!
        kirora.identify(jwt("u1"))
        foreground()
        stream(1).inbox("c1", 2, newest)
        waitUntil(message = "held") { inbox.inbox.state.hasMore }
        kirora.fetchNextInboxPage()
        waitUntil(message = "both") { inbox.inbox.state.messages.size == 2 }
        background()
        foreground()
        stream(2).inbox("c9", 2, newest)
        waitUntil(message = "the newest again") { inbox.inbox.state.messages.size == 1 && inbox.inbox.state.hasMore }
    }

    @Test
    fun nothingIsAskedForWhilePaused() = runBlocking {
        val kirora = client()
        kirora.inApp!!.presenter = FakePresenter()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        fake.showResponder = {
            asked.incrementAndGet()
            FakeKiroraApiService.confirmAnswer("show", delivery = deliveryJson())
        }
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).connected()
        delay(200)
        kirora.pauseInApp()
        kirora.showMessage("44444444-4444-4444-8444-444444444444")
        delay(200)
        assertEquals(0, asked.get())
    }

    @Test
    fun aMessagesPushConsentGoesWithTheTokenOfWhoeverTappedIt() = runBlocking {
        val kirora = client()
        val tokenA = jwt("user-a")
        kirora.identify(tokenA)
        val tapped = kirora.session.user
        // Someone else signs in while the system asks for the permission.
        kirora.identify(jwt("user-b"))
        kirora.setPushConsentFrom(tapped, true)
        assertEquals(listOf("Bearer $tokenA"), fake.pushConsentAuthorizations.toList())
    }

    @Test
    fun aMessageClosedAndAskedForAgainIsShownAgain() = runBlocking {
        // The close hasn't reached Kirora (or tracking was refused): it answers with the same message.
        fake.showResponder = { FakeKiroraApiService.confirmAnswer("show", delivery = deliveryJson()) }
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).connected()
        delay(200)
        kirora.showMessage("44444444-4444-4444-8444-444444444444")
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        presenter.gone.complete(InAppPresenter.Shown(closed = true))
        delay(200)
        kirora.showMessage("44444444-4444-4444-8444-444444444444")
        waitUntil(message = "drawn again") { presenter.drawn.size == 2 }
    }

    @Test
    fun aClosedMessageSentAgainOnTheStreamStaysClosed() = runBlocking {
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        val stream = stream(1)
        stream.connected()
        stream.delivery(deliveryJson())
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        presenter.gone.complete(InAppPresenter.Shown(closed = true))
        delay(200)
        stream.delivery(deliveryJson(revision = 2))
        delay(400)
        assertEquals("a close holds for what Kirora sends by itself", 1, presenter.drawn.size)
    }

    @Test
    fun notYetWaitsForTheTimeKiroraGivesByKirorasClock() = runBlocking {
        val answers = ArrayDeque(listOf(
            // The device's clock is behind Kirora's by an unknown amount: retryAt is read against serverTime.
            FakeKiroraApiService.confirmAnswer("notYet", retryAt = "2026-12-20T10:00:00.600Z", serverTime = "2026-12-20T10:00:00.000Z"),
            FakeKiroraApiService.confirmAnswer("show")
        ))
        fake.confirmResponder = { _, _ -> answers.removeFirst() }
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).apply {
            connected()
            delivery(deliveryJson())
        }
        waitUntil(message = "first confirm") { fake.inAppConfirms.size == 1 }
        val askedAt = System.currentTimeMillis()
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        assertTrue(System.currentTimeMillis() - askedAt >= 500)
    }

    @Test
    fun notYetWithATimeThatHasPassedIsntAskedAgainAtOnce() = runBlocking {
        fake.confirmResponder = { _, _ ->
            FakeKiroraApiService.confirmAnswer("notYet", retryAt = "2026-12-20T10:00:00.000Z", serverTime = "2026-12-20T10:00:00.000Z")
        }
        val kirora = client()
        kirora.inApp!!.presenter = FakePresenter()
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).apply {
            connected()
            delivery(deliveryJson())
        }
        waitUntil(message = "asked again") { fake.inAppConfirms.size >= 2 }
        val asked = fake.inAppConfirms.size
        Thread.sleep(500)
        // Each at least confirmRetryMs (50 ms) after the last.
        assertTrue("${fake.inAppConfirms.size - asked}", fake.inAppConfirms.size - asked <= 11)
    }

    @Test
    fun aScreenThatNoLongerFitsWhenConfirmAnswersIsNotDrawnOnAndIsConfirmedAgainLater() = runBlocking {
        val presenter = FakePresenter()
        fake.confirmResponder = { _, _ ->
            // The customer moves to a screen the message's rules exclude while Confirm is out.
            if (fake.inAppConfirms.size == 1) presenter.fits = false
            FakeKiroraApiService.confirmAnswer("show")
        }
        val kirora = client()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).apply {
            connected()
            delivery(deliveryJson())
        }
        waitUntil(message = "first confirm") { fake.inAppConfirms.size >= 1 }
        delay(200)
        assertTrue(presenter.drawn.isEmpty())
        // Back on a screen that suits it: confirmed again, then drawn.
        presenter.fits = true
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        assertTrue(fake.inAppConfirms.size >= 2)
    }

    @Test
    fun doNotShowClosesTheMessageForGood() = runBlocking {
        fake.confirmResponder = { _, _ -> FakeKiroraApiService.confirmAnswer("doNotShow") }
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(deliveryJson())
        waitUntil(message = "closed") { fake.inAppConfirms.size == 1 && kirora.session.heldForTesting().isEmpty() }
        first.delivery(deliveryJson(revision = 2))
        delay(200)
        assertEquals(1, fake.inAppConfirms.size)
        assertTrue(presenter.drawn.isEmpty())
    }

    @Test
    fun aFailedConfirmIsTriedAgainLater() = runBlocking {
        var failures = 1
        fake.confirmResponder = { _, _ ->
            if (failures-- > 0) FakeKiroraApiService.error(503) else FakeKiroraApiService.confirmAnswer("show")
        }
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).apply {
            connected()
            delivery(deliveryJson())
        }
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        assertEquals(2, fake.inAppConfirms.size)
    }

    @Test
    fun oneInterruptingMessageAtATimeLowestPriorityFirst() = runBlocking {
        val kirora = client()
        val presenter = FakePresenter()
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(deliveryJson(messageId = "aaaaaaaa-1111-4111-8111-111111111111", priority = 300))
        first.delivery(deliveryJson(messageId = "bbbbbbbb-1111-4111-8111-111111111111", priority = 100))
        waitUntil(message = "held") { kirora.session.heldForTesting().size == 2 }
        kirora.inApp!!.presenter = presenter
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        delay(200)
        assertEquals("bbbbbbbb-1111-4111-8111-111111111111", presenter.drawn.single().messageId)
        assertEquals(1, fake.inAppConfirms.size)
    }

    @Test
    fun pausedConfirmsNothing() = runBlocking {
        val kirora = client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, inApp = KiroraInAppOptions(startPaused = true)))
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).apply {
            connected()
            delivery(deliveryJson())
        }
        delay(300)
        assertTrue(fake.inAppConfirms.isEmpty())
        kirora.inApp!!.setPaused(false)
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        Unit
    }

    @Test
    fun aNewPlacementIsSentWhileConnected() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        stream(1).connected()
        waitUntil(message = "stream id") { kirora.session.streamId != null }
        kirora.inApp!!.placementAdded("home_top")
        kirora.inApp!!.placementAdded("home_top")
        waitUntil(message = "details") { fake.inAppSdkDetails.size == 1 }
        delay(100)
        assertEquals(1, fake.inAppSdkDetails.size)
        assertEquals("home_top", fake.inAppSdkDetails.single().getAsJsonArray("placements")[0].asString)
    }

    @Test
    fun aPlacementAddedWhileConnectWaitsIsSentOnceConnected() = runBlocking {
        val answer = kotlinx.coroutines.CompletableDeferred<Unit>()
        fake.connectResponder = {
            answer.await()
            FakeStream().also { opened.add(it) }.response
        }
        val kirora = client()
        kirora.identify(jwt("user-a"))
        foreground()
        waitUntil(message = "connect asked") { fake.inAppConnects.size == 1 }
        kirora.inApp!!.placementAdded("home_top")
        delay(100)
        assertTrue("not before it connects", fake.inAppSdkDetails.isEmpty())
        answer.complete(Unit)
        stream(1).connected()
        waitUntil(message = "details") { fake.inAppSdkDetails.size == 1 }
        assertEquals(0, fake.inAppConnects.single().getAsJsonObject("sdk").getAsJsonArray("placements").size())
        assertEquals("home_top", fake.inAppSdkDetails.single().getAsJsonArray("placements")[0].asString)
    }

    @Test
    fun inAppOffForTheWorkspaceKeepsOnlyAnswersStillToSend() = runBlocking {
        val reports = saveWhileOn()
        fake.connectResponder = null
        val kirora = client()
        kirora.identify(jwt("u1"))
        foreground()
        waitUntil(message = "off") { kirora.inApp!!.disabled }
        // The answers may have gone already, while in-app was still on.
        fun cleared() = inAppFolder.list()!!.all { it == "reports.json" } && (!reports.exists() || savedReports(reports).all { it in listOf(id(2), id(4), id(5)) })
        waitUntil(message = "cleared") { cleared() }
        delay(300)
        assertTrue("nothing saved again: ${inAppFolder.list()!!.toList()}", cleared())
    }

    /** A tooltip tour: its second step points at `b`, on the Checkout screen only. */
    private fun tour() = deliveryJson(mode = "tooltip") {
        getAsJsonObject("display").addProperty("elementId", "a")
        add("steps", com.google.gson.JsonParser.parseString("""[
            { "id": "step_1", "root": { "type": "button", "id": "next", "text": "Next", "actions": [ { "type": "goToStep", "stepId": "step_2" } ] } },
            { "id": "step_2", "target": { "elementId": "b" }, "pageRules": { "include": [ { "platform": "android", "value": "Checkout" } ] },
              "root": { "type": "button", "id": "later", "text": "Later", "actions": [ { "type": "snooze", "for": { "value": 1, "unit": "hours" } } ] } } ]"""))
    }

    /** Has [display]'s first frame drawn, which nothing here does, and lets the time its taps are ignored pass. */
    private fun finishOpening(display: MessageDisplay) {
        display.drawn()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(MessageDisplay.OPENING_MS))
    }

    @Test
    fun aSurveyWithScreensOfItsOwnGoesOnWithItsAnswersAfterTheAppEnds() = surveyAcrossALaunch(ownScreens = true)

    @Test
    fun anyOtherSurveySavesNothingAndStartsAgain() = surveyAcrossALaunch(ownScreens = false)

    private fun surveyAcrossALaunch(ownScreens: Boolean) = runBlocking {
        val kirora = client()
        kirora.identify(jwt("u1"))
        foreground()
        stream(1).connected()
        waitUntil(message = "session") { kirora.inApp?.session != null }
        val visit = java.io.File(context.cacheDir, "visit-${System.nanoTime()}.json")
        fun screens(activity: android.app.Activity) = com.kirora.androidsdk.inapp.ui.InAppScreens(context as android.app.Application, object : com.kirora.androidsdk.inapp.ui.ScreensClient {
            override var visitId: String? = "session-1"
            override var visitFile: java.io.File? = visit
            override val linkSchemes = emptySet<String>()
            override val handleDeepLink: ((String) -> Boolean)? = null
            override val handleInAppAction: ((com.kirora.androidsdk.model.KiroraInAppAction) -> Unit)? = null
            override fun trackFromMessage(name: String, properties: Map<String, Any?>?) = Unit
            override fun requestPushPermission(activity: android.app.Activity, callback: (com.kirora.androidsdk.model.PushPermission) -> Unit) = Unit
            override suspend fun setPushConsent(user: com.kirora.androidsdk.identity.SignedInUser, granted: Boolean) = Unit
            override fun changed() = Unit
            override val session: InAppSession get() = kirora.session
            override fun placementAdded(placementId: String) = Unit
        }, { screens.registry }, activity)
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        suspend fun pump(what: String, until: () -> Boolean) = waitUntil(message = what) {
            repeat(20) { if (!looper.isIdle) looper.runOneTask() }
            until()
        }
        val pages = if (ownScreens) """"pageRules": { "include": [ { "platform": "android", "value": "Home" } ] },""" else ""
        val delivery = (DeliveryCheck.check(deliveryJson {
            add("steps", com.google.gson.JsonParser.parseString("""[
                { "id": "one", "root": { "type": "tabs", "tabs": [
                    { "label": "A", "children": [ { "type": "text", "text": "First" } ] },
                    { "label": "B", "children": [ { "type": "textField", "questionId": "name", "label": "Name" },
                        { "type": "checkbox", "questionId": "agree", "label": "Agree" },
                        { "type": "button", "id": "next", "text": "Next", "actions": [ { "type": "goToStep", "stepId": "two" } ] } ] } ] } },
                { "id": "two", $pages "root": { "type": "column", "children": [ { "type": "textField", "questionId": "why", "label": "Why" },
                    { "type": "button", "id": "send", "text": "Send", "actions": [ { "type": "submit" } ] } ] } } ]"""))
        }.toString()) as Checked.Ok).delivery
        val activity = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        val before = screens(activity)
        before.screenViewed("Home")
        val shown = async(kotlinx.coroutines.Dispatchers.Default) { before.show(delivery, kirora.session) }
        pump("on screen") { before.displayForTesting(delivery.messageId) != null }
        val display = before.displayForTesting(delivery.messageId)!!
        pump("appearing") { display.isOpening }
        finishOpening(display)
        display.showTab(display.step.root as Component.Tabs, 1)
        display.enter("name", "Ada")
        display.enter("agree", true)
        display.activate("next", listOf(Action.GoToStep("two", emptyList())))
        assertEquals("two", display.stepId)
        if (ownScreens) waitUntil(message = "saved") { runCatching { "Ada" in visit.readText() }.getOrDefault(false) } else delay(500)
        val copy = if (visit.exists()) visit.readText() else ""
        assertEquals(ownScreens, "Ada" in copy)

        // The process ends there: the next one has only what was saved.
        shown.cancel()
        pump("gone") { before.displayForTesting(delivery.messageId) == null }
        before.destroy()
        pump("closed") { looper.isIdle }
        delay(300)
        if (copy.isEmpty()) visit.delete() else visit.writeText(copy)
        val after = screens(activity)
        after.screenViewed("Home")
        waitUntil(message = "read") { after.readyIn(delivery) == 0L }
        val again = async(kotlinx.coroutines.Dispatchers.Default) { after.show(delivery, kirora.session) }
        pump("on screen again") { after.displayForTesting(delivery.messageId) != null }
        val next = after.displayForTesting(delivery.messageId)!!
        pump("appearing again") { next.isOpening }
        finishOpening(next)
        assertEquals(if (ownScreens) "two" else "one", next.stepId)
        assertEquals("the same display", ownScreens, display.displayId == next.displayId)
        if (ownScreens) {
            next.enter("why", "Because")
            next.activate("send", listOf(Action.Submit))
            fun sent() = fake.inAppReports.flatMap { it.getAsJsonArray("reports").map { r -> r.asJsonObject } }
            waitUntil(timeoutMs = 25_000, message = "completed") { sent().any { it.get("type").asString == "completed" } }
            val answers = sent().single { it.get("type").asString == "completed" }.getAsJsonObject("answers")
            assertEquals("""{"name":"Ada","agree":true,"why":"Because"}""", answers.toString())
        } else {
            next.close()
        }
        pump("closed for good") { again.isCompleted }
        waitUntil(message = "forgotten") { "Ada" !in visit.readText() }
        after.destroy()
    }

    private val twoQuestions: JsonObject.() -> Unit = {
        add("steps", com.google.gson.JsonParser.parseString("""[
            { "id": "one", "root": { "type": "column", "children": [ { "type": "textField", "questionId": "name", "label": "Name" },
                { "type": "button", "id": "next", "text": "Next", "actions": [ { "type": "goToStep", "stepId": "two" } ] } ] } },
            { "id": "two", "root": { "type": "column", "children": [ { "type": "textField", "questionId": "why", "label": "Why" } ] } } ]"""))
    }

    private fun reportsSent(type: String) = fake.inAppReports.flatMap { it.getAsJsonArray("reports").map { r -> r.asJsonObject } }.filter { it.get("type").asString == type }

    /** Signed in with [message] sent and a screen in front; [during] asks `shown` for its display, waiting until it's on screen (true) or off it. */
    private fun withMessageOnScreen(message: JsonObject, during: suspend (Kirora, FakeStream, shown: suspend (Boolean) -> MessageDisplay?) -> Unit) = runBlocking {
        val kirora = client()
        org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup()
        kirora.identify(jwt("user-a"))
        foreground()
        val stream = stream(1)
        stream.connected()
        stream.delivery(message)
        val screens = kirora.inApp!!.presenter as com.kirora.androidsdk.inapp.ui.InAppScreens
        val id = message.get("messageId").asString
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        during(kirora, stream) { isOn ->
            waitUntil(message = if (isOn) "on screen" else "off screen") {
                repeat(20) { if (!looper.isIdle) looper.runOneTask() }
                (screens.displayForTesting(id) != null) == isOn
            }
            screens.displayForTesting(id)
        }
        kirora.destroy()
    }

    /** The app's screen with the placement goes away for good, not for a moment. */
    private fun removePlacement() {
        com.kirora.androidsdk.ui.InAppPlacements.detached("home_top")
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(com.kirora.androidsdk.ui.InAppPlacements.RETURN_MS + 100))
    }

    private fun inlineSurvey(revision: Long = 1) = deliveryJson(mode = "inline", revision = revision) {
        getAsJsonObject("display").addProperty("placementId", "home_top")
        twoQuestions()
    }

    @Test
    fun anInlineSurveyLeftPartWayGoesOnAsTheSameDisplay() = withPlacement {
        withMessageOnScreen(inlineSurvey()) { _, _, shown ->
            val first = shown(true)!!
            first.enter("name", "Ada")
            first.activate("next", listOf(Action.GoToStep("two", emptyList())))
            removePlacement()
            shown(false)
            com.kirora.androidsdk.ui.InAppPlacements.attached("home_top")
            val second = shown(true)!!
            assertEquals("two", second.stepId)
            assertEquals("Ada", second.entry("name"))
            assertEquals(first.displayId, second.displayId)
            assertEquals("no second Confirm", 1, fake.inAppConfirms.size)
            second.close()
            waitUntil(timeoutMs = 25_000, message = "reported") { reportsSent("dismissed").isNotEmpty() }
            assertEquals(1, reportsSent("displayed").size)
            assertEquals(listOf("one", "two"), reportsSent("stepViewed").map { it.get("stepId").asString })
        }
    }

    @Test
    fun anInlineSurveyNotStartedIsConfirmedAndShownAgain() = withPlacement {
        withMessageOnScreen(inlineSurvey()) { _, _, shown ->
            val first = shown(true)!!
            removePlacement()
            shown(false)
            com.kirora.androidsdk.ui.InAppPlacements.attached("home_top")
            assertNotEquals(first.displayId, shown(true)!!.displayId)
            assertEquals(2, fake.inAppConfirms.size)
        }
    }

    @Test
    fun aNewRevisionOfASurveyLeftPartWayStartsAgain() = withPlacement {
        withMessageOnScreen(inlineSurvey()) { kirora, stream, shown ->
            val first = shown(true)!!
            first.enter("name", "Ada")
            removePlacement()
            shown(false)
            stream.delivery(inlineSurvey(revision = 2))
            waitUntil(message = "revised") { kirora.session.heldForTesting().single().revision == 2L }
            com.kirora.androidsdk.ui.InAppPlacements.attached("home_top")
            val second = shown(true)!!
            assertNotEquals(first.displayId, second.displayId)
            assertNull(second.entry("name"))
            assertEquals(2, fake.inAppConfirms.size)
        }
    }

    @Test
    fun aBannerItsPageRulesHidPartWayGoesOnAsTheSameDisplay() {
        val banner = deliveryJson(mode = "banner") {
            getAsJsonObject("display").addProperty("position", "top")
            add("pageRules", com.google.gson.JsonParser.parseString("""{ "exclude": [ { "platform": "android", "value": "Checkout" } ] }"""))
            twoQuestions()
        }
        withMessageOnScreen(banner) { kirora, _, shown ->
            val first = shown(true)!!
            first.enter("name", "Ada")
            kirora.trackScreenView("Checkout")
            shown(false)
            kirora.trackScreenView("Home")
            val second = shown(true)!!
            assertEquals(first.displayId, second.displayId)
            assertEquals("Ada", second.entry("name"))
            assertEquals("no second Confirm", 1, fake.inAppConfirms.size)
        }
    }

    /** Seen, then away with nothing entered, then answered: each step still counts once this visit. */
    @Test
    fun aSurveySeenBeforeItWasStartedCountsItsFirstStepOnce() = withPlacement {
        withMessageOnScreen(inlineSurvey()) { _, _, shown ->
            shown(true)!!.inView(true)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(MessageDisplay.DISPLAYED_AFTER_MS + 100))
            removePlacement()
            shown(false)
            com.kirora.androidsdk.ui.InAppPlacements.attached("home_top")
            shown(true)!!.enter("name", "Ada")
            removePlacement()
            shown(false)
            com.kirora.androidsdk.ui.InAppPlacements.attached("home_top")
            shown(true)!!.close()
            waitUntil(timeoutMs = 25_000, message = "reported") { reportsSent("dismissed").isNotEmpty() }
            assertEquals(1, reportsSent("displayed").size)
            assertEquals(listOf("one"), reportsSent("stepViewed").map { it.get("stepId").asString })
        }
    }

    /** Its next step fits only the banner's own page rules, not this screen. */
    @Test
    fun aBannerWhoseNextStepIsForAnotherScreenGoesOnThere() {
        val banner = deliveryJson(mode = "banner") {
            getAsJsonObject("display").addProperty("position", "top")
            add("pageRules", com.google.gson.JsonParser.parseString("""{ "include": [ { "platform": "android", "value": "Home" } ] }"""))
            twoQuestions()
            getAsJsonArray("steps")[0].asJsonObject.add("pageRules", com.google.gson.JsonParser.parseString("""{ "include": [ { "platform": "android", "value": "Profile" } ] }"""))
        }
        withMessageOnScreen(banner) { kirora, _, shown ->
            kirora.trackScreenView("Profile")
            val first = shown(true)!!
            first.enter("name", "Ada")
            first.activate("next", listOf(Action.GoToStep("two", emptyList())), byCustomer = false)
            shown(false)
            kirora.trackScreenView("Home")
            val second = shown(true)!!
            assertEquals("two", second.stepId)
            assertEquals(first.displayId, second.displayId)
            assertEquals("Ada", second.entry("name"))
        }
    }

    private fun homeBanner(revision: Long, secondStepId: String = "two") = deliveryJson(mode = "banner", revision = revision) {
        getAsJsonObject("display").addProperty("position", "top")
        twoQuestions()
        getAsJsonArray("steps").forEach {
            it.asJsonObject.add("pageRules", com.google.gson.JsonParser.parseString("""{ "include": [ { "platform": "android", "value": "Home" } ] }"""))
        }
        if (secondStepId != "two") {
            add("steps", com.google.gson.JsonParser.parseString(getAsJsonArray("steps").toString().replace("\"two\"", "\"$secondStepId\"")))
        }
    }

    /** On its second step with a name entered, revised to [revised] and back on its screen: the display before and after. */
    private fun withBannerRevised(revised: JsonObject, check: (before: MessageDisplay, after: MessageDisplay) -> Unit) =
        withMessageOnScreen(homeBanner(1)) { kirora, stream, shown ->
            kirora.trackScreenView("Home")
            val first = shown(true)!!
            first.enter("name", "Ada")
            first.activate("next", listOf(Action.GoToStep("two", emptyList())), byCustomer = false)
            waitUntil(message = "second step") { first.stepId == "two" }
            stream.delivery(revised)
            waitUntil(message = "revised") { kirora.session.heldForTesting().single().revision == 2L }
            kirora.trackScreenView("Profile")
            shown(false)
            kirora.trackScreenView("Home")
            check(first, shown(true)!!)
            assertEquals("its own Confirm", 2, fake.inAppConfirms.size)
        }

    @Test
    fun aRevisedMessageWithItsOwnScreensGoesOnWithItsAnswers() = withBannerRevised(homeBanner(2)) { before, after ->
        assertEquals("two", after.stepId)
        assertEquals("Ada", after.entry("name"))
        assertEquals(before.displayId, after.displayId)
        assertEquals(2L, after.delivery.revision)
    }

    @Test
    fun aRevisionWithoutAStepTakenStartsAgain() = withBannerRevised(homeBanner(2, secondStepId = "other")) { before, after ->
        assertEquals("one", after.stepId)
        assertNull(after.entry("name"))
        assertNotEquals(before.displayId, after.displayId)
    }

    private fun withPlacement(test: () -> Unit) {
        com.kirora.androidsdk.ui.InAppPlacements.attached("home_top")
        try {
            test()
        } finally {
            removePlacement()
        }
    }

    @Test
    fun aTourGoesOnAtTheStepOnItsOwnScreenAndEndsForTheVisitWhenItsElementNeverComes() = runBlocking {
        val kirora = client()
        kirora.identify(jwt("u1"))
        foreground()
        stream(1).connected()
        waitUntil(message = "session") { kirora.inApp?.session != null }
        val session = kirora.session
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val askedToScroll = java.util.concurrent.CopyOnWriteArrayList<String>()
        var scroll: () -> Boolean = { false }
        val visit = java.io.File(context.filesDir, "ended-tour.json").apply { delete() }
        val presenter = com.kirora.androidsdk.inapp.ui.InAppScreens(context as android.app.Application, object : com.kirora.androidsdk.inapp.ui.ScreensClient {
            override val wrapperElementScroller: suspend (String) -> Boolean = { askedToScroll.add(it); scroll() }
            override var visitId: String? = "visit"
            override var visitFile: java.io.File? = visit
            override val linkSchemes = emptySet<String>()
            override val handleDeepLink: ((String) -> Boolean)? = null
            override val handleInAppAction: ((com.kirora.androidsdk.model.KiroraInAppAction) -> Unit)? = null
            override fun trackFromMessage(name: String, properties: Map<String, Any?>?) = Unit
            override fun requestPushPermission(activity: android.app.Activity, callback: (com.kirora.androidsdk.model.PushPermission) -> Unit) = Unit
            override suspend fun setPushConsent(user: com.kirora.androidsdk.identity.SignedInUser, granted: Boolean) = Unit
            override fun changed() = Unit
            override val session: InAppSession get() = kirora.session
            override fun placementAdded(placementId: String) = Unit
        }, { screens.registry }, activity)
        val a = android.view.View(activity)
        val b = android.view.View(activity)
        activity.setContentView(android.widget.FrameLayout(activity).apply {
            addView(a, android.view.ViewGroup.LayoutParams(200, 100))
        })
        com.kirora.androidsdk.ui.KiroraElements.setElementId(a, "a")
        com.kirora.androidsdk.ui.KiroraElements.setElementId(b, "b")
        // A bounded number of tasks: a tooltip's animation asks for frames without end.
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        suspend fun pump(until: () -> Boolean) = waitUntil(message = "on screen") {
            repeat(20) { if (!looper.isIdle) looper.runOneTask() }
            com.kirora.androidsdk.ui.InAppElements.refresh()
            until()
        }
        pump { true }
        val delivery = (DeliveryCheck.check(tour().toString()) as Checked.Ok).delivery
        val id = delivery.messageId
        suspend fun show(): Pair<MessageDisplay, kotlinx.coroutines.Deferred<InAppPresenter.Shown>> {
            val shown = async(kotlinx.coroutines.Dispatchers.Default) { presenter.show(delivery, session) }
            pump {
                if (shown.isCompleted) throw AssertionError("not shown: " + (shown.getCompletionExceptionOrNull() ?: shown.getCompleted().let { "closed=${it.closed} keep=${it.keepForVisit}" }))
                presenter.displayForTesting(id) != null
            }
            val display = presenter.displayForTesting(id)!!
            pump { display.isOpening }
            finishOpening(display)
            return display to shown
        }
        fun MessageDisplay.press() = activate(stepId, ((step.root as Component.Button).actions))

        presenter.screenViewed("Home")
        assertEquals(0L, presenter.readyIn(delivery))
        val (first, firstShown) = show()
        first.press()
        pump { firstShown.isCompleted }
        assertTrue("kept for the visit", firstShown.await().keepForVisit)
        assertNull("not on its screen", presenter.readyIn(delivery))
        presenter.screenViewed("Checkout")
        assertTrue("waits for its element", presenter.readyIn(delivery)!! in 1L..5_000L)
        (a.parent as android.view.ViewGroup).addView(b, android.view.ViewGroup.LayoutParams(200, 100))
        pump { com.kirora.androidsdk.ui.InAppElements.bounds("b") != null }
        assertEquals(0L, presenter.readyIn(delivery))
        val (second, secondShown) = show()
        assertEquals("goes on at its step", "step_2", second.stepId)
        assertEquals("the same display", first.displayId, second.displayId)

        // Snoozed on a step with a screen of its own: it comes back on that step.
        second.press()
        pump { secondShown.isCompleted }
        assertEquals(3_600_000L, secondShown.await().snoozedForMs)
        val (third, thirdShown) = show()
        assertEquals("step_2", third.stepId)
        third.press()
        pump { thirdShown.isCompleted }

        // Scrolled away in Flutter, which hides its marker: the plugin is asked to scroll back to it.
        assertTrue("never asked while it's in view or not there: $askedToScroll", askedToScroll.isEmpty())
        b.visibility = android.view.View.INVISIBLE
        pump { com.kirora.androidsdk.ui.InAppElements.bounds("b") == null }
        scroll = { b.visibility = android.view.View.VISIBLE; true }
        assertTrue(presenter.readyIn(delivery)!! in 1L..5_000L)
        pump { com.kirora.androidsdk.ui.InAppElements.bounds("b") != null }
        assertEquals(listOf("b"), askedToScroll.toList())
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(6))
        assertEquals(0L, presenter.readyIn(delivery))

        // Its element gone: it waits 5 seconds from now, then ends for the visit.
        (b.parent as android.view.ViewGroup).removeView(b)
        pump { com.kirora.androidsdk.ui.InAppElements.bounds("b") == null }
        assertTrue(presenter.readyIn(delivery)!! in 1L..5_000L)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(6))
        assertNull(presenter.readyIn(delivery))
        waitUntil(message = "saved as ended, so a restart doesn't bring it back") {
            visit.exists() && "\"ended\":true" in visit.readText() && "step_2" !in visit.readText()
        }
        fun sent() = fake.inAppReports.flatMap { it.getAsJsonArray("reports").map { r -> r.asJsonObject } }
        waitUntil(timeoutMs = 25_000, message = "reported") { sent().any { it.get("reason")?.asString == "elementMissing" } }
        val failed = sent().single { it.get("reason")?.asString == "elementMissing" }.toString()
        assertEquals("one display", 1, sent().count { it.get("type").asString == "displayed" })
        assertTrue(failed, failed.contains(first.displayId) && failed.contains("step_2"))
        assertNull("not this visit", presenter.readyIn(delivery))
        presenter.askedAgain(id)
        assertEquals("asked for: from its first step", 0L, presenter.readyIn(delivery, askedByCustomer = true))
        presenter.visitEnded()
        assertEquals("the next visit, from its first step", 0L, presenter.readyIn(delivery))
        presenter.destroy()
    }

    @Test
    fun aNewTokenGivenWhileTheOldOnesConnectIsPendingOpensTheStream() = runBlocking {
        for (fetch in listOf<(suspend () -> String?)?>(null, { null }, { jwt("user-a", nonce = "fetched") })) {
            fake.inAppConnects.clear()
            val answer = CompletableDeferred<Unit>()
            val stream = FakeStream()
            fake.connectResponder = {
                when {
                    fake.inAppConnects.size == 1 -> { answer.await(); FakeKiroraApiService.error(401, "INVALID_USER_TOKEN") }
                    else -> stream.response
                }
            }
            val kirora = client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = fetch))
            kirora.identify(jwt("user-a"))
            foreground()
            waitUntil(message = "the old token's Connect") { fake.inAppConnects.size == 1 }
            kirora.identify(jwt("user-a", nonce = "new"))
            answer.complete(Unit)
            waitUntil(message = "the new token's Connect") { fake.inAppConnects.size == 2 }
            assertFalse(kirora.session.stopped)
            kirora.logout()
        }
    }

    @Test
    fun aFailedTokenFetchIsTriedAgainWithoutASignIn() = runBlocking {
        val fetches = java.util.concurrent.atomic.AtomicInteger()
        val stream = FakeStream()
        fake.connectResponder = { if (fetches.get() < 2) FakeKiroraApiService.error(401, "INVALID_USER_TOKEN") else stream.response }
        val kirora = client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, fetchUserToken = {
            if (fetches.incrementAndGet() == 1) throw java.io.IOException("down") else jwt("user-a", nonce = "fresh")
        }))
        kirora.identify(jwt("user-a"))
        foreground()
        waitUntil(message = "connected with the fetched token") { fetches.get() == 2 && fake.inAppConnects.size == 3 }
        assertFalse(kirora.session.stopped)
    }

    @Test
    fun aRefusedTokenStopsTheStreamAndTellsTheApp() = runBlocking {
        val failures = CopyOnWriteArrayList<String>()
        fake.connectResponder = { FakeKiroraApiService.error(401, "INVALID_USER_TOKEN") }
        val kirora = client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, onAuthenticationFailed = { failures.add(it.name) }))
        kirora.identify(jwt("user-a"))
        foreground()
        waitUntil(message = "refused") { kirora.session.stopped }
        delay(200)
        assertEquals(1, fake.inAppConnects.size)
        com.kirora.androidsdk.waitUntilOnMain(message = "told") { failures.isNotEmpty() }
        assertEquals(listOf("REFUSED"), failures)
    }

    private fun <T> LinkedBlockingQueue<T>.poll(): T? = poll(0, TimeUnit.MILLISECONDS)

    private companion object {
        const val UNREAD = "55555555-5555-4555-8555-555555555555"
        const val READ = "66666666-6666-4666-8666-666666666666"
    }

    /** Custom HTML the app hasn't allowed is never held or shown, and Kirora is told. */
    @Test
    fun customHtmlIsReportedUnsupportedUnlessTheAppAllowsIt() = runBlocking {
        val withHtml = deliveryJson {
            add("steps", com.google.gson.JsonParser.parseString("""[ { "id": "s", "root": { "type": "column", "children": [
                { "type": "html", "id": "h", "title": "Promo", "html": "<p>Hello</p>" } ] } } ]"""))
        }
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(withHtml)
        waitUntil(message = "reported") { fake.sentInAppReports.isNotEmpty() }
        val report = fake.sentInAppReports.single()
        assertEquals("unsupported", report.get("type").asString)
        assertEquals("html", report.get("feature").asString)
        assertTrue(kirora.session.heldForTesting().isEmpty())
        assertTrue(presenter.drawn.isEmpty() && fake.inAppConfirms.isEmpty())
    }

    @Test
    fun customHtmlIsShownWhenTheAppAllowsIt() = runBlocking {
        val kirora = client(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, allowCustomHtml = true))
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(deliveryJson {
            add("steps", com.google.gson.JsonParser.parseString("""[ { "id": "s", "root": { "type": "column", "children": [
                { "type": "html", "id": "h", "title": "Promo", "html": "<p>Hello</p>" } ] } } ]"""))
        })
        waitUntil(message = "held") { kirora.session.heldForTesting().size == 1 }
        assertTrue(fake.inAppReports.isEmpty())
    }

    /** A button that opens another message while the stream reconnects waits for the new stream's id. */
    @Test
    fun aFollowOnMessageWaitsForTheStreamToReconnect() = runBlocking {
        val kirora = client()
        val presenter = FakePresenter()
        kirora.inApp!!.presenter = presenter
        kirora.identify(jwt("user-a"))
        foreground()
        val first = stream(1)
        first.connected()
        first.delivery(deliveryJson())
        waitUntil(message = "drawn") { presenter.drawn.size == 1 }
        first.end()
        waitUntil(message = "disconnected") { kirora.session.streamId == null }
        presenter.gone.complete(InAppPresenter.Shown(closed = true, followOn = "more"))
        delay(150)
        assertTrue("no stream to name yet", fake.followOnRequests.isEmpty())
        stream(2).connected(streamId = "55555555-5555-4555-8555-555555555555")
        waitUntil(message = "asked") { fake.followOnRequests.size == 1 }
        val (from, body) = fake.followOnRequests.single()
        assertEquals("11111111-1111-4111-8111-111111111111", from)
        assertEquals("more", body.get("componentId").asString)
        assertEquals("55555555-5555-4555-8555-555555555555", body.get("streamId").asString)
    }
}
