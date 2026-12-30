package com.kirora.androidsdk.inapp

import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.gson.JsonParser
import com.kirora.androidsdk.Kirora
import com.kirora.androidsdk.KiroraInternalApi
import com.kirora.androidsdk.KiroraTestBase
import com.kirora.androidsdk.inapp.ui.InAppScreens
import com.kirora.androidsdk.jwt
import com.kirora.androidsdk.net.FakeStream
import com.kirora.androidsdk.waitUntil
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A wrapper runs `beforeSend` itself: in-app triggers match the event as recorded, and only what it left is stored. */
@OptIn(KiroraInternalApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class WrapperTrackingTest : KiroraTestBase() {
    private val app = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }
    private val stream = FakeStream()

    @Before
    fun setUp() {
        Kirora.processLifecycle = { app.registry }
        app.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        fake.connectResponder = { stream.response }
    }

    /** Signed in, with a screen in front. */
    private suspend fun clientOnAScreen(): Kirora = signedIn().also { Robolectric.buildActivity(ComponentActivity::class.java).setup() }

    /** Signed in, with a message waiting for [trigger]. */
    private suspend fun clientWithMessageWaitingFor(trigger: String): Pair<Kirora, () -> Boolean> {
        val kirora = clientOnAScreen()
        app.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        stream.send("connected", """{"streamId":"33333333-3333-4333-8333-333333333333","serverTime":"2026-12-20T10:00:00.000Z","unchanged":false,"inbox":{"settings":{}},"unreadCount":0}""")
        val message = deliveryJson { add("trigger", JsonParser.parseString(trigger)) }
        stream.send("delivery", message.toString())
        val session = kirora.inApp!!.session!!
        waitUntil(message = "the message is held") { session.heldForTesting().size == 1 }
        val delivery = (DeliveryCheck.check(message.toString()) as Checked.Ok).delivery
        val screens = kirora.inApp!!.presenter as InAppScreens
        val isTriggered = { screens.readyIn(delivery) != null }
        delay(50)
        assertTrue("not yet", !isTriggered())
        return kirora to isTriggered
    }

    /** Whether a message only for the Cart screen could show. */
    private fun Kirora.isOnCart(): Boolean {
        val message = deliveryJson { add("pageRules", JsonParser.parseString("""{ "include": [ { "platform": "android", "value": "Cart" } ] }""")) }
        return (inApp!!.presenter as InAppScreens).readyIn((DeliveryCheck.check(message.toString()) as Checked.Ok).delivery) != null
    }

    private suspend fun Kirora.stored() = databaseForTesting!!.eventDao().oldestFor("user-a", 10)

    private val largeOrder = """{ "event": "Order Completed", "where": [ { "property": "total", "operator": "gte", "value": 20 } ] }"""

    @Test
    fun aChangedEventMatchesAsRecordedAndIsStoredAsChanged() = runBlocking {
        val (kirora, isTriggered) = clientWithMessageWaitingFor(largeOrder)
        kirora.track("Order Completed", mapOf("total" to 25, "email" to "ada@example.com"), mapOf("total" to 1))
        waitUntil(message = "triggered") { isTriggered() }
        kirora.waitQueued(1)
        assertEquals("""{"total":1}""", kirora.stored().single().propertiesJson)
    }

    @Test
    fun whatBeforeSendLeftIsNeverMatched() = runBlocking {
        val (kirora, isTriggered) = clientWithMessageWaitingFor(largeOrder)
        kirora.track("Order Completed", mapOf("total" to 1), mapOf("total" to 25))
        kirora.waitQueued(1)
        delay(100)
        assertTrue(!isTriggered())
    }

    @Test
    fun aDroppedEventStillMatchesAndIsNotStored() = runBlocking {
        val (kirora, isTriggered) = clientWithMessageWaitingFor(largeOrder)
        kirora.track("Order Completed", mapOf("total" to 25), null)
        waitUntil(message = "triggered") { isTriggered() }
        kirora.track("After")
        kirora.waitQueued(1)
        assertEquals("After", kirora.stored().single().name)
    }

    @Test
    fun anEmptyMapIsAnEventWithNoProperties() = runBlocking {
        val (kirora, isTriggered) = clientWithMessageWaitingFor(largeOrder)
        kirora.track("Order Completed", mapOf("total" to 25), emptyMap())
        waitUntil(message = "triggered") { isTriggered() }
        kirora.waitQueued(1)
        assertEquals("{}", kirora.stored().single().propertiesJson)
    }

    @Test
    fun withTrackingRefusedItMatchesAndStoresNothing() = runBlocking {
        val (kirora, isTriggered) = clientWithMessageWaitingFor(largeOrder)
        kirora.setTrackingConsent(false)
        kirora.track("Order Completed", mapOf("total" to 25), mapOf("total" to 25))
        waitUntil(message = "triggered") { isTriggered() }
        kirora.flush()
        assertEquals(0, kirora.queued())
        assertTrue(fake.batchRequests.isEmpty())
    }

    @Test
    fun propertiesThatAreNotJsonAreNotStoredButStillMatch() = runBlocking {
        val (kirora, isTriggered) = clientWithMessageWaitingFor(largeOrder)
        kirora.track("Order Completed", mapOf("total" to 25), mapOf("total" to Any()))
        waitUntil(message = "triggered") { isTriggered() }
        kirora.track("After")
        kirora.waitQueued(1)
        assertEquals("After", kirora.stored().single().name)
    }

    @Test
    fun aScreenViewMatchesItsNameAloneAndStoresItsOtherPropertiesToo() = runBlocking {
        val (kirora, isTriggered) = clientWithMessageWaitingFor("""{ "event": "Screen Viewed", "where": [ { "property": "name", "operator": "equals", "value": "Cart" } ] }""")
        kirora.trackScreenView("Cart", mapOf("name" to "Hidden", "items" to 3))
        waitUntil(message = "triggered") { isTriggered() }
        kirora.waitQueued(1)
        val event = kirora.stored().single()
        assertEquals("Screen Viewed", event.name)
        assertEquals(JsonParser.parseString("""{"name":"Hidden","items":3}"""), JsonParser.parseString(event.propertiesJson))
        assertTrue(kirora.isOnCart())
    }

    @Test
    fun aScreenViewThatIsDroppedStillSetsTheScreen() = runBlocking {
        val kirora = clientOnAScreen()
        assertTrue("not yet", !kirora.isOnCart())
        kirora.trackScreenView("Cart", null)
        assertTrue(kirora.isOnCart())
        assertEquals(0, kirora.queued())
        assertNull(fake.batchRequests.firstOrNull())
    }
}
