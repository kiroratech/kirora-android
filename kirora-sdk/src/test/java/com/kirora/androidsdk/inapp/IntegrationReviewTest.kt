package com.kirora.androidsdk.inapp

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.InAppScreens
import com.kirora.androidsdk.inapp.ui.MessageFrame
import com.kirora.androidsdk.inapp.ui.ScreensClient
import com.kirora.androidsdk.model.KiroraInAppAction
import com.kirora.androidsdk.model.KiroraOptions
import com.kirora.androidsdk.model.PushPermission
import com.kirora.androidsdk.ui.InAppElements
import com.kirora.androidsdk.ui.InAppInboxUi
import com.kirora.androidsdk.ui.InAppPlacements
import com.kirora.androidsdk.ui.KiroraElements
import com.kirora.androidsdk.ui.KiroraInboxButtonView
import com.kirora.androidsdk.ui.KiroraInboxView
import com.kirora.androidsdk.ui.KiroraPlacementView
import com.kirora.androidsdk.ui.interceptBack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import com.kirora.androidsdk.ui.kiroraElement
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

/** What the integration review found, each fixed: one test per finding. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class IntegrationReviewTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() {
        scope.cancel()
        InAppElements.screen = null
        InAppPlacements.onInView = null
        // Past the time a removed placement is kept for, as the registry is shared by every test.
        ShadowLooper.idleMainLooper(InAppPlacements.RETURN_MS, TimeUnit.MILLISECONDS)
        InAppPlacements.shown.clear()
    }

    private object Hooks : DisplayHooks {
        override fun newReport(type: String) = JsonObject().apply { addProperty("type", type) }
        override fun report(report: JsonObject, own: Boolean) = Unit
        override fun openLink(url: String) = true
        override fun track(name: String, properties: JsonObject?) = Unit
        override fun copyText(text: String) = Unit
        override fun requestReview() = Unit
        override suspend fun requestPush(marketingConsent: Boolean) = Unit
        override fun runAction(action: KiroraInAppAction) = true
        override fun fits(stepId: String) = true
        override fun elementPresent(stepId: String) = true
        override val displayedBefore = false
        override fun noteDisplayed() = Unit
        override fun kiroraNow() = System.currentTimeMillis()
        override fun announce(text: String) = Unit
        override fun gone(outcome: InAppPresenter.Shown) = Unit
    }

    private fun inline(placementId: String = "home_top", text: String = "Free delivery this week", times: Int = 1): MessageDisplay {
        val json = deliveryJson(mode = "inline") {
            getAsJsonObject("display").addProperty("placementId", placementId)
            add(
                "steps",
                JsonParser.parseString(
                    """[ { "id": "main", "root": { "type": "column", "children": [
                         ${List(times) { """{ "type": "text", "text": "$text" }""" }.joinToString()} ] } } ]"""
                )
            )
        }
        val delivery = (DeliveryCheck.check(json.toString()) as Checked.Ok).delivery
        return MessageDisplay(delivery, Hooks, scope) { android.os.SystemClock.elapsedRealtime() }
    }

    // ---- 2: inline messages in scrolling screens --------------------------------------------

    @Test
    fun anInlineMessageInAScrollingColumnIsAsTallAsItsContent() {
        val message = inline()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContentView(
            ComposeView(activity).apply {
                setContent { Column(Modifier.verticalScroll(rememberScrollState())) { MessageFrame(message) } }
            }
        )
        rule.waitForIdle()
        val words = rule.onNodeWithText("Free delivery this week", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the words are drawn: $words", words.height > 0f && words.width > 0f)
    }

    @Test
    fun theSystemBarsShowWhatIsBehindThem() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        fun darkIconsOver(color: androidx.compose.ui.graphics.Color, lightApp: Boolean): Boolean {
            val controller = androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            controller.isAppearanceLightStatusBars = lightApp
            val dialog = com.kirora.androidsdk.inapp.ui.inAppWindow(activity, "test", {}, {}) { com.kirora.androidsdk.inapp.ui.BarIconsOver(color) }
            dialog.show()
            settle()
            val window = dialog.window!!
            assertTrue("draws behind them", window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS != 0)
            return androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars.also { dialog.dismiss() }
        }
        val dim = androidx.compose.ui.graphics.Color(0x80000000)
        assertEquals("a white message", true, darkIconsOver(androidx.compose.ui.graphics.Color.White, lightApp = false))
        assertEquals("a dark one", false, darkIconsOver(androidx.compose.ui.graphics.Color.Black, lightApp = true))
        assertEquals("a dimmed light app", false, darkIconsOver(dim, lightApp = true))
        assertEquals("a light app, not dimmed", true, darkIconsOver(androidx.compose.ui.graphics.Color.Transparent, lightApp = true))
        assertEquals("a dark app, not dimmed", false, darkIconsOver(androidx.compose.ui.graphics.Color.Transparent, lightApp = false))
    }

    /** Far enough for the next frames, which draw what changed. */
    private fun settle() = repeat(3) {
        rule.waitForIdle()
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
    }

    @Test
    fun theSdksViewsCanBeMeasuredBeforeTheyAreOnScreen() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        InAppPlacements.shown["early_measure"] = inline("early_measure")
        // Someone signed in, as the button draws nothing otherwise.
        InAppInboxUi.view.value = InboxView(InboxView.EMPTY.state, null)
        val views = listOf(
            KiroraPlacementView(activity).apply { placementId = "early_measure" },
            KiroraInboxButtonView(activity),
            KiroraInboxView(activity)
        )
        val box = android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val width = View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST)
        views.forEach {
            it.measure(width, height)
            it.layout(0, 0, it.measuredWidth, it.measuredHeight)
            assertEquals(300 to 0, it.width to it.height)
            box.addView(it, ViewGroup.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        activity.setContentView(box)
        try {
            settle()
            views.forEach { assertTrue("${it.javaClass.simpleName} has its size once on screen", it.height > 0) }
        } finally {
            InAppInboxUi.view.value = InboxView.EMPTY
            box.removeAllViews()
        }
    }

    /** As React Native and Flutter lay out: children get exact sizes, and are never asked for theirs. */
    private class FixedLayout(activity: Activity) : ViewGroup(activity) {
        override fun requestLayout() = Unit
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
        fun place(child: View, width: Int, height: Int) {
            child.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            child.layout(0, 0, width, height)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Wraps text as a device does.
    fun aWrapperIsToldTheHeightAMessageNeeds() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val box = FixedLayout(activity)
        activity.setContentView(box)
        ShadowLooper.idleMainLooper()
        val heights = ArrayList<Int>()
        val seen = ArrayList<Boolean>()
        InAppPlacements.onInView = { _, inView -> seen.add(inView) }
        val placement = KiroraPlacementView(activity).apply {
            placementId = "wrapped"
            onHeightChange = { heights.add(it) }
        }
        box.addView(placement)
        try {
            box.place(placement, 300, 0)
            settle()
            assertEquals("no message", listOf(0), heights)

            InAppPlacements.shown["wrapped"] = inline("wrapped", "Free delivery this week on every order", times = 3)
            settle()
            val wide = heights.last()
            assertTrue("$heights", wide > 0 && heights.size == 2)
            assertEquals("its own size is the wrapper's to set", 0, placement.height)
            assertTrue("no room, so not in view: $seen", true !in seen)

            box.place(placement, 60, 0)
            settle()
            assertTrue("narrower, so taller: $heights", heights.last() > wide)

            box.place(placement, 300, wide)
            settle()
            assertEquals(wide, heights.last())
            assertEquals("in view once it has room", true, seen.lastOrNull())

            // Set while a message is there: told at once.
            val again = ArrayList<Int>()
            placement.onHeightChange = { again.add(it) }
            settle()
            assertEquals(listOf(wide), again)

            InAppPlacements.shown.remove("wrapped")
            settle()
            assertEquals("gone", listOf(wide, 0), again)
        } finally {
            box.removeAllViews()
        }
    }

    // ---- 3: the SDK's views on a screen without Compose's owners -----------------------------

    @Test
    fun theSdksViewsWorkOnAPlainActivity() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val box = FrameLayout(activity)
        box.addView(KiroraPlacementView(activity).apply { placementId = "plain_screen" })
        box.addView(KiroraInboxButtonView(activity))
        activity.setContentView(box)
        ShadowLooper.idleMainLooper()
        // Taken off and put back, as a list recycles its rows.
        val placement = box.getChildAt(0)
        box.removeView(placement)
        ShadowLooper.idleMainLooper()
        box.addView(placement)
        ShadowLooper.idleMainLooper()
        assertTrue(placement.isAttachedToWindow)
        // The registry is shared by every test.
        box.removeAllViews()
        ShadowLooper.idleMainLooper()
        assertTrue("plain_screen" !in InAppPlacements.present)
    }

    // ---- 4: code compiled against 0.1.0 -------------------------------------------------------

    @Test
    fun the010ConstructorWithDefaultsIsStillThere() {
        // What Kotlin code compiled against 0.1.0 calls for `KiroraOptions(clientKey = …)`.
        val synthetic = KiroraOptions::class.java.declaredConstructors.filter { it.isSynthetic && it.parameterCount == 13 }
        assertEquals("one hidden constructor with 0.1.0's 11 options", 1, synthetic.size)
        val options = synthetic.single().newInstance(
            "kirora_pk_test", null, null, false, false, false, null, null, null, null, null, 0b111_1111_1110, null
        ) as KiroraOptions
        assertEquals("kirora_pk_test", options.clientKey)
        assertEquals("https://api.kirora.io", options.apiUrl)
        assertTrue(options.trackSessions)
        assertTrue(options.inApp.enabled)
    }

    // ---- 5: tooltips point only at the screen in front ---------------------------------------

    @Test
    fun anElementOnAScreenFurtherBackIsNotOnScreen() {
        val back = Robolectric.buildActivity(Activity::class.java).setup().get()
        val front = Robolectric.buildActivity(Activity::class.java).setup().get()
        val button = View(back)
        back.setContentView(FrameLayout(back).apply { addView(button, ViewGroup.LayoutParams(200, 100)) })
        KiroraElements.setElementId(button, "export_button")
        ShadowLooper.idleMainLooper()

        InAppElements.screen = WeakReference(back.window.decorView)
        assertNotNull("seen on its own screen", InAppElements.bounds("export_button"))
        InAppElements.screen = WeakReference(front.window.decorView)
        assertNull("not on the screen in front", InAppElements.bounds("export_button"))
        InAppElements.screen = null
        assertNull("between screens", InAppElements.bounds("export_button"))
    }

    // ---- 6: links open only browsable screens -------------------------------------------------

    private class Process : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class Client : ScreensClient {
        override var visitId: String? = null
        override var visitFile: java.io.File? = null
        override val linkSchemes = setOf("exampleapp")
        override val handleDeepLink: ((String) -> Boolean)? = null
        override val handleInAppAction: ((KiroraInAppAction) -> Unit)? = null
        override fun trackFromMessage(name: String, properties: Map<String, Any?>?) = Unit
        override fun requestPushPermission(activity: Activity, callback: (PushPermission) -> Unit) = callback(PushPermission.DENIED)
        override suspend fun setPushConsent(user: com.kirora.androidsdk.identity.SignedInUser, granted: Boolean) = Unit
        override fun changed() = Unit
        override fun placementAdded(placementId: String) = Unit
    }

    @Test
    fun aMessageLinkAsksForABrowsableScreen() {
        val process = Process().apply { registry.currentState = Lifecycle.State.STARTED }
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val screens = InAppScreens(ApplicationProvider.getApplicationContext<Application>(), Client(), { process.registry }, activity)
        try {
            assertTrue(screens.openLink("exampleapp://orders/42") {})
            val started = shadowOf(activity).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, started.action)
            assertTrue("browsable: ${started.categories}", started.hasCategory(Intent.CATEGORY_BROWSABLE))
        } finally {
            screens.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun aPlacementInARecyclerViewIsDrawnAgainAsItsRowReturns() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val row = android.widget.FrameLayout(activity)
        // As RecyclerView marks itself: Compose then keeps its content while a row is away.
        Class.forName("androidx.customview.poolingcontainer.PoolingContainer").getMethod("setPoolingContainer", android.view.View::class.java, Boolean::class.java).invoke(null, row, true)
        val placement = KiroraPlacementView(activity).apply { placementId = "row" }
        activity.setContentView(row)
        val view = placement.getChildAt(0) as androidx.compose.ui.platform.AbstractComposeView
        repeat(2) {
            row.addView(placement)
            ShadowLooper.idleMainLooper()
            assertTrue("drawn", view.hasComposition)
            assertTrue("row" in com.kirora.androidsdk.ui.InAppPlacements.present)
            row.removeView(placement)
            ShadowLooper.idleMainLooper()
            assertEquals("nothing dead is kept", false, view.hasComposition)
        }
    }

    // ---- Correction 20: custom HTML tracks at most 10 events per display --------------------

    @Test
    fun customHtmlTracksAtMostTenEventsPerDisplay() {
        val tracked = mutableListOf<String>()
        val hooks = object : DisplayHooks by Hooks {
            override fun track(name: String, properties: JsonObject?) {
                tracked += name
            }
        }
        var clock = 0L
        val delivery = (DeliveryCheck.check(deliveryJson().toString()) as Checked.Ok).delivery
        val message = MessageDisplay(delivery, hooks, scope) { clock }.also { it.opened() }
        clock = 60_000L
        repeat(12) { i ->
            message.htmlAction("page", JsonParser.parseString("""{ "type": "track", "name": "Step $i" }"""), tapped = false)
        }
        ShadowLooper.idleMainLooper()
        assertEquals((0 until 10).map { "Step $it" }, tracked)
    }

    // ---- An inline message is in view by the rule tooltip targets follow ---------------------

    @Test
    fun anInlineMessageScrolledAwayOrInATransparentParentIsNotInView() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val seen = ArrayList<Boolean>()
        InAppPlacements.onInView = { _, inView -> seen.add(inView) }
        val placement = KiroraPlacementView(activity).apply { placementId = "below_fold" }
        val column = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            // Far taller than the screen: the message starts scrolled out of view.
            addView(android.view.View(activity), android.widget.LinearLayout.LayoutParams(1, 20_000))
            addView(placement)
        }
        // Before the screen is built, so its first composition draws it.
        InAppPlacements.shown["below_fold"] = inline("below_fold")
        val scroll = android.widget.ScrollView(activity).apply { addView(column) }
        activity.setContentView(scroll)
        rule.waitForIdle()
        ShadowLooper.idleMainLooper()
        assertTrue("drawn", seen.isNotEmpty())
        assertEquals("scrolled away: not in view", false, seen.last())

        scroll.scrollTo(0, 20_000)
        // On a device, drawing after the scroll tells Compose it moved; Robolectric doesn't draw.
        placement.requestLayout()
        rule.waitForIdle()
        ShadowLooper.idleMainLooper()
        assertEquals("scrolled to: in view", true, seen.last())

        column.alpha = 0f
        // Nothing moved: only the next frame tells. Robolectric doesn't draw, so it's sent here.
        scroll.viewTreeObserver.dispatchOnDraw()
        rule.waitForIdle()
        ShadowLooper.idleMainLooper()
        assertEquals("inside a transparent parent: not in view", false, seen.last())

        InAppPlacements.onInView = null
        scroll.removeAllViews()
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun aMessageTallerThanTwoScreensIsInViewOnceItFillsHalfTheScreen() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val seen = ArrayList<Boolean>()
        InAppPlacements.onInView = { _, inView -> seen.add(inView) }
        val screen = activity.resources.displayMetrics.heightPixels
        val placement = KiroraPlacementView(activity).apply { placementId = "tall" }
        val column = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(android.view.View(activity), android.widget.LinearLayout.LayoutParams(1, screen))
            addView(placement)
        }
        InAppPlacements.shown["tall"] = inline("tall", "Free delivery this week. ".repeat(30), times = 30)
        val scroll = android.widget.ScrollView(activity).apply { addView(column) }
        activity.setContentView(scroll)
        fun scrolledTo(y: Int): Boolean {
            scroll.scrollTo(0, y)
            placement.requestLayout()
            rule.waitForIdle()
            ShadowLooper.idleMainLooper()
            return seen.last()
        }
        rule.waitForIdle()
        ShadowLooper.idleMainLooper()
        assertTrue("taller than two screens: ${placement.height}", placement.height > screen * 2)
        assertFalse("a quarter of the screen", scrolledTo(screen / 4))
        assertTrue("three quarters of the screen", scrolledTo(screen * 3 / 4))

        InAppPlacements.onInView = null
        scroll.removeAllViews()
        ShadowLooper.idleMainLooper()
    }

    // ---- 7: an inline message carries on through a rotation ----------------------------------

    @Test
    fun aPlacementRemovedAndAddedBackSoonKeepsItsMessage() {
        val message = inline("home_top")
        InAppPlacements.attached("home_top")
        InAppPlacements.shown["home_top"] = message
        InAppPlacements.detached("home_top")
        assertSame("kept while it may come back", message, InAppPlacements.shown["home_top"])
        assertTrue("home_top" in InAppPlacements.present)

        InAppPlacements.attached("home_top")
        ShadowLooper.idleMainLooper(InAppPlacements.RETURN_MS * 2, TimeUnit.MILLISECONDS)
        assertSame("the same message, not a new one", message, InAppPlacements.shown["home_top"])

        InAppPlacements.detached("home_top")
        ShadowLooper.idleMainLooper(InAppPlacements.RETURN_MS + 100, TimeUnit.MILLISECONDS)
        assertNull("gone once it stayed away", InAppPlacements.shown["home_top"])
        assertTrue("home_top" !in InAppPlacements.present)
    }

    @Test
    fun aPlacementsMessageWaitsForARecreatedScreenToLoad() {
        val message = inline("home_top")
        InAppPlacements.attached("home_top")
        InAppPlacements.shown["home_top"] = message
        InAppPlacements.detached("home_top", recreating = true)
        ShadowLooper.idleMainLooper(InAppPlacements.RETURN_MS * 5, TimeUnit.MILLISECONDS)
        InAppPlacements.attached("home_top")
        assertSame("with its step and answers", message, InAppPlacements.shown["home_top"])

        InAppPlacements.detached("home_top", recreating = true)
        ShadowLooper.idleMainLooper(InAppPlacements.RECREATED_MS + 100, TimeUnit.MILLISECONDS)
        assertNull("not for ever", InAppPlacements.shown["home_top"])
    }

    @Test
    fun aMessageStaysInViewWhileOneOfTwoScreensStillShowsIt() {
        val display = inline("shared")
        val seen = ArrayList<Boolean>()
        InAppPlacements.onInView = { _, inView -> seen.add(inView) }
        val oldScreen = Any()
        val newScreen = Any()
        InAppPlacements.inView(display, oldScreen, true)
        InAppPlacements.inView(display, newScreen, true)
        InAppPlacements.inView(display, oldScreen, false)
        assertEquals("the new screen still shows it", true, seen.last())
        InAppPlacements.inView(display, newScreen, false)
        assertEquals(false, seen.last())
    }

    /** A composable further down is scrolled to, as a view is. */
    @Test
    fun aComposableElementFurtherDownIsScrolledTo() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val scroll = androidx.compose.foundation.ScrollState(0)
        activity.setContentView(androidx.compose.ui.platform.ComposeView(activity).apply {
            setContent {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(scroll)) {
                    androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(5_000.dp))
                    androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(50.dp).fillMaxWidth().kiroraElement("composed_below"))
                }
            }
        })
        InAppElements.screen = WeakReference(activity.window.decorView)
        rule.waitForIdle()
        assertNull(InAppElements.bounds("composed_below"))
        assertTrue(InAppElements.isMarked("composed_below"))
        InAppElements.scrollTo("composed_below")
        rule.waitForIdle()
        assertTrue("scrolled ${scroll.value}", scroll.value > 0)
        assertNotNull(InAppElements.bounds("composed_below"))
    }

    /** As a fragment's view, which goes on screen before its lifecycle starts. */
    private class Screen(activity: Activity) : FrameLayout(activity), LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        init { setViewTreeLifecycleOwner(this) }
    }

    @Test
    fun theSdksViewsDrawAgainWhenReusedOnAnotherScreen() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        InAppPlacements.shown["home_top"] = inline()
        InAppInboxUi.view.value = InboxView(InboxView.EMPTY.state, null)
        val views = listOf(KiroraPlacementView(activity).apply { placementId = "home_top" }, KiroraInboxButtonView(activity), KiroraInboxView(activity))
        try {
            for (view in views) for (visit in 1..3) {
                val screen = Screen(activity)
                screen.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                activity.setContentView(screen)
                screen.registry.currentState = Lifecycle.State.RESUMED
                settle()
                assertTrue("${view.javaClass.simpleName}, visit $visit", ((view.getChildAt(0) as ViewGroup).getChildAt(0)?.height ?: 0) > 0)
                activity.setContentView(View(activity))
                screen.registry.currentState = Lifecycle.State.DESTROYED
                screen.removeView(view)
                settle()
            }
        } finally {
            InAppInboxUi.view.value = InboxView.EMPTY
        }
    }

    /** With no AndroidX dispatcher, as FlutterActivity. */
    class PlainActivity : Activity() {
        var backs = 0
        @Deprecated("The system's")
        override fun onBackPressed() { backs++ }
    }

    @Test
    fun backIsTakenOnAPlainActivityOnlyWhileItsWanted() {
        val activity = Robolectric.buildActivity(PlainActivity::class.java).setup().get()
        val view = View(activity)
        activity.setContentView(view)
        val own = activity.window.callback
        fun back() = listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP).forEach { action ->
            activity.window.decorView.dispatchKeyEvent(android.view.KeyEvent(action, android.view.KeyEvent.KEYCODE_BACK))
        }
        var taken = 0
        // As a tooltip hidden with its element.
        val interceptor = interceptBack(view, enabled = false) { taken++ }
        back()
        assertEquals("the app's", listOf(0, 1), listOf(taken, activity.backs))
        interceptor.enabled = true
        back()
        assertEquals("the message's", listOf(1, 1), listOf(taken, activity.backs))
        interceptor.remove()
        assertSame(own, activity.window.callback)
        back()
        assertEquals("the app's again", listOf(1, 2), listOf(taken, activity.backs))
    }
}
