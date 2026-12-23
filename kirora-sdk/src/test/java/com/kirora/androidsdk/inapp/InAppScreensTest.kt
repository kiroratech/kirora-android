package com.kirora.androidsdk.inapp

import android.app.Activity
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.InAppScreens
import com.kirora.androidsdk.inapp.ui.InboxActions
import com.kirora.androidsdk.inapp.ui.ScreensClient
import com.kirora.androidsdk.model.KiroraInAppAction
import com.kirora.androidsdk.model.PushPermission
import com.kirora.androidsdk.ui.InAppPlacements
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock

/** When a delivery is ready on Android (format 4.4, 4.5; sdk-interface.md, "Screens"). */
@RunWith(AndroidJUnit4::class)
@org.robolectric.annotation.Config(sdk = [34])
internal class InAppScreensTest {

    private class Process : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class Client : ScreensClient {
        var changes = 0
        override var visitId: String? = null
        override var visitFile: java.io.File? = null
        override val linkSchemes = setOf("exampleapp")
        override val handleDeepLink: ((String) -> Boolean)? = null
        override val handleInAppAction: ((KiroraInAppAction) -> Unit)? = null
        override fun trackFromMessage(name: String, properties: Map<String, Any?>?) = Unit
        override fun requestPushPermission(activity: Activity, callback: (PushPermission) -> Unit) = callback(PushPermission.DENIED)
        override suspend fun setPushConsent(user: com.kirora.androidsdk.identity.SignedInUser, granted: Boolean) = Unit
        override fun changed() {
            changes++
        }
        val placements = ArrayList<String>()
        override fun placementAdded(placementId: String) {
            placements.add(placementId)
        }
    }

    private val process = Process()
    private val client = Client()
    private lateinit var screens: InAppScreens
    private lateinit var activity: ComponentActivity

    @Before
    fun setUp() {
        process.registry.currentState = Lifecycle.State.CREATED
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        screens = InAppScreens(ApplicationProvider.getApplicationContext<Application>(), client, { process.registry }, activity)
        process.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        ShadowLooper.idleMainLooper()
    }

    @After
    fun tearDown() {
        screens.destroy()
        ShadowLooper.idleMainLooper()
        // A placement that left is kept a moment, in case it comes back: over before the next test.
        org.robolectric.shadows.ShadowLooper.idleMainLooper(com.kirora.androidsdk.ui.InAppPlacements.RETURN_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private fun delivery(change: JsonObject.() -> Unit = {}): InAppDelivery =
        (DeliveryCheck.check(deliveryJson(change = change).toString()) as Checked.Ok).delivery

    private fun rules(json: String): JsonObject.() -> Unit = { add("pageRules", JsonParser.parseString(json)) }

    @Test
    fun withoutRulesItIsReadyAtOnce() {
        assertEquals(0L, screens.readyIn(delivery()))
    }

    @Test
    fun anIncludeRuleWaitsForItsScreen() {
        val delivery = delivery(rules("""{ "include": [ { "platform": "android", "value": "Checkout*" } ] }"""))
        assertNull(screens.readyIn(delivery))
        screens.screenViewed("Home")
        assertNull(screens.readyIn(delivery))
        screens.screenViewed("Checkout/Payment")
        assertEquals(0L, screens.readyIn(delivery))
    }

    @Test
    fun aRuleMatchesTheWholeNameUpperAndLowerCaseApart() {
        val delivery = delivery(rules("""{ "include": [ { "platform": "any", "value": "Home" } ] }"""))
        screens.screenViewed("home")
        assertNull(screens.readyIn(delivery))
        screens.screenViewed("Home2")
        assertNull(screens.readyIn(delivery))
        screens.screenViewed("Home")
        assertEquals(0L, screens.readyIn(delivery))
    }

    @Test
    fun anExcludeRuleWins() {
        val delivery = delivery(rules("""{ "exclude": [ { "platform": "android", "value": "Settings" } ] }"""))
        screens.screenViewed("Settings")
        assertNull(screens.readyIn(delivery))
        screens.screenViewed("Home")
        assertEquals(0L, screens.readyIn(delivery))
    }

    @Test
    fun rulesForOtherPlatformsNeverMatch() {
        val delivery = delivery(rules("""{ "include": [ { "platform": "web", "value": "*" }, { "platform": "ios", "value": "*" } ] }"""))
        screens.screenViewed("Home")
        assertNull(screens.readyIn(delivery))
    }

    @Test
    fun aRuleTooSlowToTellHoldsTheMessageBack() {
        val slow = """[ { "platform": "android", "value": "(a+)+\\1b", "match": "regex" } ]"""
        screens.screenViewed("a".repeat(26))
        assertNull("included, perhaps", screens.readyIn(delivery(rules("""{ "include": $slow }"""))))
        assertNull("excluded, perhaps", screens.readyIn(delivery(rules("""{ "exclude": $slow }"""))))
    }

    @Test
    fun aRuleThatWasTooSlowIsAskedAgainOnceItEnds() {
        // Slow enough to miss the wait, and over within seconds.
        val slow = ScreenPattern(Regex("(a+)+\\1b"))
        val name = "a".repeat(20)
        val asked = java.util.concurrent.CountDownLatch(1)
        var answer = slow.matches(name) { asked.countDown() }
        if (answer == null) {
            assertTrue(asked.await(60, java.util.concurrent.TimeUnit.SECONDS))
            answer = slow.matches(name) {}
        }
        assertEquals(false, answer)
    }

    @Test
    fun theInboxOpensOverTheScreenInFrontWhenItWasLeftOpenBehind() {
        val actions = object : InboxActions {
            override fun open(messageId: String, button: Int?, onInApp: () -> Unit) = Unit
            override fun setRead(messageId: String, read: Boolean, failed: () -> Unit) = Unit
            override fun readAll(failed: () -> Unit) = Unit
            override fun delete(messageId: String, failed: () -> Unit) = Unit
            override fun close() = Unit
            override fun retry() = Unit
            override fun loadMore(done: (loaded: Boolean) -> Unit) = Unit
        }
        screens.openInbox(actions)
        ShadowLooper.idleMainLooper()
        val first = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(first.isShowing)
        screens.onActivityPaused(activity)
        val next = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        screens.onActivityResumed(next)
        screens.openInbox(actions)
        ShadowLooper.idleMainLooper()
        assertEquals(false, first.isShowing)
        assertTrue(org.robolectric.shadows.ShadowDialog.getLatestDialog().let { it !== first && it.isShowing })
    }

    @Test
    fun anElementFurtherDownIsScrolledTo() {
        val target = android.view.View(activity)
        val scroll = android.widget.ScrollView(activity).apply {
            addView(android.widget.LinearLayout(activity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(android.view.View(activity), 200, 5_000)
                addView(target, 200, 100)
            })
        }
        activity.setContentView(scroll)
        com.kirora.androidsdk.ui.KiroraElements.setElementId(target, "below")
        com.kirora.androidsdk.ui.InAppElements.screen = java.lang.ref.WeakReference(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        assertNull(com.kirora.androidsdk.ui.InAppElements.bounds("below"))
        assertTrue(com.kirora.androidsdk.ui.InAppElements.isMarked("below"))
        com.kirora.androidsdk.ui.InAppElements.scrollTo("below")
        ShadowLooper.idleMainLooper()
        assertTrue("scrolled ${scroll.scrollY}", scroll.scrollY > 0)
        assertEquals(false, com.kirora.androidsdk.ui.InAppElements.isMarked("nowhere"))
    }

    @Test
    fun aRegexRuleSearchesTheName() {
        val delivery = delivery(rules("""{ "include": [ { "platform": "android", "value": "^Product/[0-9]+$", "match": "regex" } ] }"""))
        screens.screenViewed("Product/abc")
        assertNull(screens.readyIn(delivery))
        screens.screenViewed("Product/42")
        assertEquals(0L, screens.readyIn(delivery))
    }

    @Test
    fun aDelayCountsFromWhenTheScreenMatches() {
        val delivery = delivery { getAsJsonObject("display").add("delay", JsonParser.parseString("""{ "value": 5, "unit": "seconds" }""")) }
        val left = screens.readyIn(delivery)!!
        assertTrue("about five seconds, was $left", left in 4_000L..5_000L)
    }

    @Test
    fun aTriggerWaitsForItsEventWithMatchingProperties() {
        val delivery = delivery {
            add("trigger", JsonParser.parseString("""{ "event": "Order Completed", "where": [ { "property": "total", "operator": "gte", "value": 20 } ] }"""))
        }
        assertNull(screens.readyIn(delivery))
        screens.eventTracked("Order Completed", mapOf("total" to 10), listOf(delivery))
        assertNull("too small", screens.readyIn(delivery))
        screens.eventTracked("Something Else", mapOf("total" to 50), listOf(delivery))
        assertNull(screens.readyIn(delivery))
        screens.eventTracked("Order Completed", mapOf("total" to 25.5), listOf(delivery))
        assertEquals(0L, screens.readyIn(delivery))
        assertTrue(client.changes > 0)
    }

    @Test
    fun aTriggerStaysUntilTheVisitEnds() {
        val delivery = delivery { add("trigger", JsonParser.parseString("""{ "event": "Opened Cart" }""")) }
        screens.eventTracked("Opened Cart", null, listOf(delivery))
        assertEquals(0L, screens.readyIn(delivery))
        screens.visitEnded()
        assertNull(screens.readyIn(delivery))
    }

    /** The app ended and started again: a new presenter, reading what the last one saved. */
    private fun relaunch() {
        val file = client.visitFile!!
        // Saved off the main thread: wait for it.
        val deadline = System.currentTimeMillis() + 5_000
        while (!(file.exists() && file.readText().contains("timing")) && System.currentTimeMillis() < deadline) Thread.sleep(20)
        Thread.sleep(100)
        screens.destroy()
        ShadowLooper.idleMainLooper()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        screens = InAppScreens(ApplicationProvider.getApplicationContext<Application>(), client, { process.registry }, activity)
        ShadowLooper.idleMainLooper()
    }

    private fun savedVisit(session: String = "session-1") {
        client.visitId = session
        client.visitFile = java.io.File(ApplicationProvider.getApplicationContext<Application>().noBackupFilesDir, "visit-test.json").also { it.delete() }
        screens.destroy()
        screens = InAppScreens(ApplicationProvider.getApplicationContext<Application>(), client, { process.registry }, Robolectric.buildActivity(Activity::class.java).setup().get())
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun aTriggerOutlivesARelaunchInsideTheSession() {
        savedVisit()
        val delivery = delivery { add("trigger", JsonParser.parseString("""{ "event": "Opened Cart" }""")) }
        screens.eventTracked("Opened Cart", null, listOf(delivery))
        assertEquals(0L, screens.readyIn(delivery))
        relaunch()
        assertEquals("the same session: still triggered", 0L, screens.readyIn(delivery))
    }

    @Test
    fun aRelaunchInANewSessionStartsTheTriggersAgain() {
        savedVisit()
        val delivery = delivery { add("trigger", JsonParser.parseString("""{ "event": "Opened Cart" }""")) }
        screens.eventTracked("Opened Cart", null, listOf(delivery))
        relaunch()
        client.visitId = "session-2"
        assertNull(screens.readyIn(delivery))
    }

    @Test
    fun aDelayCountedBeforeARelaunchIsKept() {
        savedVisit()
        val delivery = delivery { getAsJsonObject("display").add("delay", JsonParser.parseString("""{ "value": 60, "unit": "seconds" }""")) }
        screens.readyIn(delivery)
        ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(20))
        // To the background: the count stops and is kept.
        process.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        ShadowLooper.idleMainLooper()
        relaunch()
        process.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        ShadowLooper.idleMainLooper()
        val left = screens.readyIn(delivery)!!
        assertTrue("about 40 seconds left, was $left", left in 39_000L..40_500L)
    }

    @Test
    fun aNewKiroraSessionIsANewVisit() {
        client.visitId = "session-1"
        val delivery = delivery { add("trigger", JsonParser.parseString("""{ "event": "Opened Cart" }""")) }
        screens.eventTracked("Opened Cart", null, listOf(delivery))
        assertEquals(0L, screens.readyIn(delivery))
        // The same session: still ready.
        assertEquals(0L, screens.readyIn(delivery))
        // After the inactivity timeout, Kirora starts another session.
        client.visitId = "session-2"
        assertNull(screens.readyIn(delivery))
    }

    @Test
    fun withoutASessionTheRunIsTheVisit() {
        val delivery = delivery { add("trigger", JsonParser.parseString("""{ "event": "Opened Cart" }""")) }
        screens.eventTracked("Opened Cart", null, listOf(delivery))
        assertEquals(0L, screens.readyIn(delivery))
        assertEquals("no session, the same visit", 0L, screens.readyIn(delivery))
        // Consent given: the session that starts carries on the run's visit.
        client.visitId = "session-1"
        assertEquals(0L, screens.readyIn(delivery))
        // Its timeout is a new visit.
        client.visitId = "session-2"
        assertNull(screens.readyIn(delivery))
    }

    @Test
    fun aMessageTheCustomerAskedForSkipsItsScreenRules() {
        val delivery = delivery(rules("""{ "include": [ { "platform": "android", "value": "Checkout" } ] }"""))
        screens.screenViewed("Home")
        assertEquals("planned: only on its screens", false, screens.fitsNow(delivery, askedByCustomer = false))
        assertEquals("asked for: wherever its rules point", true, screens.fitsNow(delivery, askedByCustomer = true))
    }

    @Test
    fun aMessageTheCustomerAskedForNeverWaitsForItsRulesTriggerOrDelay() {
        val delivery = delivery {
            rules("""{ "include": [ { "platform": "android", "value": "Checkout" } ] }""")()
            add("trigger", JsonParser.parseString("""{ "event": "Bought" }"""))
            getAsJsonObject("display").addProperty("delayMs", 5_000)
        }
        screens.screenViewed("Home")
        assertNull("planned", screens.readyIn(delivery))
        assertEquals("asked for", 0L, screens.readyIn(delivery, askedByCustomer = true))
    }

    @Test
    fun theInboxAskedForBeforeAScreenIsInFrontOpensOnTheNext() {
        val actions = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(InboxActions::class.java)) { _, _, _ -> null } as InboxActions
        val before = org.robolectric.shadows.ShadowDialog.getShownDialogs().size
        fun opened() = org.robolectric.shadows.ShadowDialog.getShownDialogs().size - before
        screens.onActivityPaused(activity)
        screens.openInbox(actions)
        assertEquals(0, opened())
        screens.onActivityResumed(activity)
        assertEquals(1, opened())
        screens.closeInbox()
    }

    @Test
    fun aReplacedClientLeavesTheNewOnesPlacementsAlone() {
        val later = Client()
        val second = InAppScreens(ApplicationProvider.getApplicationContext<Application>(), later, { process.registry }, activity)
        screens.destroy()
        InAppPlacements.attached("late")
        try {
            assertEquals(listOf("late"), later.placements)
        } finally {
            InAppPlacements.detached("late")
            second.destroy()
        }
    }

    @Test
    fun thePushTapsOwnScreenIsNeverTheOneInFront() {
        val tap = Robolectric.buildActivity(com.kirora.androidsdk.push.KiroraPushTrampolineActivity::class.java).get()
        screens.onActivityPaused(activity)
        screens.onActivityResumed(tap)
        assertNull("nothing is drawn over it", screens.readyIn(delivery()))
        screens.onActivityResumed(activity)
        assertEquals(0L, screens.readyIn(delivery()))
    }

    @Test
    fun aPlacementOnScreenBeforeTheClientIsReported() {
        InAppPlacements.attached("early")
        try {
            val later = Client()
            val second = InAppScreens(ApplicationProvider.getApplicationContext<Application>(), later, { process.registry }, activity)
            ShadowLooper.idleMainLooper()
            assertEquals(listOf("early"), later.placements)
            second.destroy()
        } finally {
            InAppPlacements.detached("early")
        }
    }

    @Test
    fun anInlineMessageWaitsForItsPlacement() {
        val delivery = (DeliveryCheck.check(deliveryJson(mode = "inline") {
            getAsJsonObject("display").addProperty("placementId", "home_top")
        }.toString()) as Checked.Ok).delivery
        assertNull(screens.readyIn(delivery))
        InAppPlacements.attached("home_top")
        try {
            assertEquals(0L, screens.readyIn(delivery))
        } finally {
            InAppPlacements.detached("home_top")
        }
        assertNull(screens.readyIn(delivery))
    }

    @Test
    fun aTooltipWaitsForItsElement() {
        val delivery = (DeliveryCheck.check(deliveryJson(mode = "tooltip") {
            getAsJsonObject("display").addProperty("elementId", "export_button")
        }.toString()) as Checked.Ok).delivery
        assertNull(screens.readyIn(delivery))
        assertEquals("tooltip:export_button", delivery.place)
    }
}
